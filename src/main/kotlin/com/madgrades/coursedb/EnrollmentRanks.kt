package com.madgrades.coursedb

import java.nio.file.Files
import java.nio.file.Path
import java.sql.Connection
import java.util.UUID

/**
 * DAPIR's 100 largest courses, from course-data's `dapir_rank` tables, at the grain DAPIR gives
 * them: a term for each half's list, the academic year for the combined one (docs/DATA-HISTORY.md
 * in madgrades.com). DAPIR is a series source, so every period's latest edition is current, and
 * earlier editions of a year go to `enrollment_rank_history`; `current_enrollment_rank` holds the
 * rest.
 */
object EnrollmentRanks {
  const val SOURCE = "dapir-top-100"

  private val TERM = Regex("""term:(\d{4})""")

  /**
   * Writes `current_enrollment_rank` and its history for [archive]'s editions from [tables],
   * matching each row to one of [courses] by its subject code when DAPIR prints one, else by
   * abbreviation through [matcher]'s rules, and its number, taught in the row's term or, for a
   * year, in one of its terms. A course matches only when every one of its offerings of that number
   * in those terms has all the row's subjects, so a row for one subject's listing doesn't rank a
   * course that merges other subjects' listings, such as 990 Research. Returns the report's lines.
   */
  fun write(
    db: Connection,
    tables: Path?,
    archive: Archive,
    courses: List<Course>,
    matcher: CatalogMatcher,
  ): String {
    val columns =
      "entity_kind TEXT NOT NULL, entity_id TEXT NOT NULL, period_id TEXT NOT NULL REFERENCES period, " +
        "scope TEXT NOT NULL, rank INTEGER NOT NULL, students INTEGER NOT NULL, " +
        "recorded_seq INTEGER NOT NULL REFERENCES source_edition(seq), " +
        "source_file_id INTEGER NOT NULL REFERENCES source_file"
    db.execute(
      // Courses are the only entities ranked so far; another kind needs its own foreign key.
      "CREATE TABLE current_enrollment_rank ($columns, CHECK (entity_kind = 'course'), " +
        "FOREIGN KEY (entity_id) REFERENCES courses, " +
        "PRIMARY KEY (entity_kind, entity_id, period_id)) STRICT",
      "CREATE TABLE enrollment_rank_history ($columns, " +
        "superseded_seq INTEGER NOT NULL REFERENCES source_edition(seq), " +
        "CHECK (superseded_seq > recorded_seq), " +
        "PRIMARY KEY (entity_kind, entity_id, period_id, recorded_seq)) STRICT",
    )
    if (tables == null) return ""
    val taught = HashMap<Pair<Listing, Int>, Course>()
    for (c in courses) for (o in c.offerings) for (l in o.listings) taught[l to o.termCode] = c
    val report = StringBuilder()
    for (chain in archive.chains(SOURCE).values) {
      for ((i, edition) in chain.withIndex()) {
        val file = tables.resolve("dapir_rank/${edition.key.removePrefix("ay:")}.${edition.n}.csv")
        require(Files.exists(file)) { "${edition.editionId}: no $file" }
        val fileId = Editions.fileId(db, edition, edition.path)
        val superseded = chain.getOrNull(i + 1)?.seq
        val unmatched = mutableListOf<String>()
        val seen = HashSet<Pair<UUID, String>>()
        val rows = mutableListOf<List<Any?>>()
        val read = readCsv(file)
        for (row in read) {
          require(row.getValue("edition_id") == edition.editionId) {
            "$file: rows of another edition"
          }
          val period = row.getValue("period_id")
          val number = row.getValue("course_number").toIntOrNull()
          val terms =
            TERM.matchEntire(period)?.let { listOf(it.groupValues[1].toInt()) }
              ?: Periods.termCodes(Periods.yearStart(period)!!).take(2)
          // Each of the row's subjects as the subject codes it can name: an abbreviation can name
          // several, as when a subject's code changed.
          val subjects =
            row.getValue("subject_code").takeIf { it.isNotEmpty() }?.let { listOf(setOf(it)) }
              ?: row.getValue("subject").split(";").map {
                matcher.subjectCodes(it).orEmpty().toSet()
              }
          val candidates =
            if (number == null) emptyList()
            else
              subjects
                .flatMap { it }
                .flatMap { s -> terms.mapNotNull { taught[Listing(s, number) to it] } }
                .distinct()
          // A course matches only when each of its offerings of the number in the row's terms has
          // all the row's subjects: a course that once was a cross-listing stays one course, as 990
          // Research holds CHEM 990 and GENETICS 990 taught apart, and one listing's rank isn't the
          // rest's. Lists before 2019-20 print a cross-listing under one of its subjects, so the
          // offering may have more.
          val matches = candidates.filter { c ->
            c.offerings
              .filter { it.termCode in terms && it.courseNumber == number }
              .all { o -> subjects.all { s -> s.any(o.subjectCodes::contains) } }
          }
          val id = matches.singleOrNull()?.id
          if (id == null || !seen.add(id to period)) {
            val reason =
              when {
                candidates.isEmpty() -> ""
                matches.isEmpty() -> " [course has offerings without them]"
                matches.size > 1 -> " [several courses]"
                else -> " [ranked twice]"
              }
            unmatched +=
              "${row.getValue("subject")} ${row.getValue("course_number")} ($period)$reason"
            continue
          }
          rows +=
            listOf(
              "course",
              id.toString(),
              period,
              row.getValue("scope"),
              row.getValue("rank").toInt(),
              row.getValue("enrollment").toInt(),
              edition.seq,
              fileId,
            ) + listOfNotNull(superseded)
        }
        val table = if (superseded == null) "current_enrollment_rank" else "enrollment_rank_history"
        val marks = List(rows.firstOrNull()?.size ?: 0) { "?" }.joinToString(", ")
        if (rows.isNotEmpty()) db.batch("INSERT INTO $table VALUES ($marks)", rows) { it }
        report.append("${edition.editionId}: ${rows.size} of ${read.size} ranked courses matched")
        if (unmatched.isNotEmpty()) report.append("; unmatched: ${unmatched.joinToString(", ")}")
        report.append("\n")
      }
    }
    return report.toString()
  }
}
