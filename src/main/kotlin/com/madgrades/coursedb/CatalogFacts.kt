package com.madgrades.coursedb

import java.nio.file.Files
import java.nio.file.Path
import java.sql.Connection
import java.util.UUID

/** A course as one Guide edition prints it, from course-data's `clean/guide-catalog/` tables. */
data class CatalogCourse(
  val code: String,
  val title: String,
  val description: String,
  val learningOutcomes: String,
  val requisites: String,
  val requisiteStatus: String,
  val tree: String?,
  val exclusions: String?,
)

/** An edition on its key's chain and the courses it prints, with their listings. */
data class CatalogEdition(
  val edition: Edition,
  val courses: List<CatalogCourse>,
  val entries: List<CatalogEntry>,
) {
  val year: Int
    get() = Periods.yearStart(edition.key)!!

  /** The share of requisites read in full, of those that aren't only exclusions. */
  val requisiteCoverage: Double
    get() {
      val read = courses.filter { it.requisiteStatus in setOf("full", "partial", "unparsed") }
      return if (read.isEmpty()) 100.0
      else 100.0 * read.count { it.requisiteStatus == "full" } / read.size
    }
}

/**
 * The Guide catalog's facts: each course's description and learning outcomes, and its requisites,
 * at the academic year of the edition that printed them (docs/DATA-HISTORY.md in madgrades.com).
 * The catalog is a latest-policy source, so the current tables hold the newest year's latest
 * edition, and every other version goes to the `_history` tables, which the release keeps out of
 * the served file.
 */
object CatalogFacts {
  const val SOURCE = "guide-catalog"

  /** How far requisite coverage may fall from one edition to the next, in points. */
  const val MAX_COVERAGE_DROP = 2.0

  /** An edition's file name in course-data's tables: `2025-26.1` for `ay:2025-26`, edition 1. */
  fun fileName(edition: Edition) = "${edition.key.removePrefix("ay:")}.${edition.n}"

  /**
   * The editions on [archive]'s chains, oldest key first, from course-data's `tables/`
   * (`catalog_course`, `catalog_listing` and `catalog_requisite`, a file per edition).
   */
  fun read(tables: Path, archive: Archive): List<CatalogEdition> =
    archive.chains(SOURCE).values.flatten().map { edition ->
      fun table(name: String): List<Map<String, String>> {
        val file = tables.resolve(name).resolve("${fileName(edition)}.csv")
        require(Files.exists(file)) { "${edition.editionId}: no $file" }
        return readCsv(file).onEach {
          require(it.getValue("edition_id") == edition.editionId) {
            "$file: a row of ${it.getValue("edition_id")}, not ${edition.editionId}"
          }
        }
      }
      val listings =
        table("catalog_listing")
          .groupBy(
            { it.getValue("code") },
            { GuideListing(it.getValue("subject"), it.getValue("number").toInt()) },
          )
      val requisites = table("catalog_requisite").associateBy { it.getValue("code") }
      val courses =
        table("catalog_course").map {
          val code = it.getValue("code")
          val requisite = requisites[code]
          CatalogCourse(
            code,
            it.getValue("title"),
            it.getValue("description"),
            it.getValue("learning_outcomes"),
            it.getValue("requisites"),
            it.getValue("requisite_status"),
            requisite?.getValue("tree")?.ifEmpty { null },
            requisite?.getValue("exclusions")?.ifEmpty { null },
          )
        }
      CatalogEdition(
        edition,
        courses,
        courses.map { CatalogEntry(it.code, listings[it.code].orEmpty()) },
      )
    }

  /** One problem per edition whose requisite coverage fell more than [MAX_COVERAGE_DROP]. */
  fun coverageDrops(editions: List<CatalogEdition>): List<String> =
    editions.zipWithNext().mapNotNull { (before, after) ->
      if (before.requisiteCoverage - after.requisiteCoverage <= MAX_COVERAGE_DROP) null
      else
        "${after.edition.editionId} reads ${"%.1f".format(after.requisiteCoverage)}% of " +
          "requisites in full, down from ${"%.1f".format(before.requisiteCoverage)}% in " +
          before.edition.editionId
    }

  /** A version of one course's fact for one academic year, from one edition until another. */
  private data class Version(
    val courseId: UUID,
    val periodId: String,
    val value: List<String?>,
    val recordedSeq: Int,
    val fileId: Long,
    var supersededSeq: Int? = null,
  )

  /**
   * Writes the current and `_history` tables of the catalog's facts for [editions], each course
   * matched by [matcher]. Returns the report's lines; [unmatched], when given, gets every unmatched
   * code of every edition.
   */
  fun write(
    db: Connection,
    editions: List<CatalogEdition>,
    matcher: CatalogMatcher,
    unmatched: Path?,
  ): String {
    val drops = coverageDrops(editions)
    check(drops.isEmpty()) { "Requisite coverage fell:\n" + drops.joinToString("\n") }
    val report = StringBuilder()
    val misses = mutableListOf<String>()
    val descriptions = mutableListOf<Pair<CatalogEdition, Map<UUID, List<String?>>>>()
    val requisites = mutableListOf<Pair<CatalogEdition, Map<UUID, List<String?>>>>()
    for (edition in editions) {
      val matches = matcher.matchAll(edition.entries, edition.year)
      val matched = edition.courses.mapNotNull { c -> matches[c.code]?.courseId?.let { it to c } }
      for ((code, match) in matches) {
        if (match.courseId == null)
          misses.add(csvLine(edition.edition.editionId, code, match.reason))
      }
      val id = edition.edition.editionId
      report.append(
        "$id: ${matched.size} of ${edition.courses.size} courses matched " +
          "(${"%.1f".format(100.0 * matched.size / edition.courses.size.coerceAtLeast(1))}%); " +
          "$id: requisites read in full for ${"%.1f".format(edition.requisiteCoverage)}%\n"
      )
      descriptions.add(
        edition to
          matched.associate { (courseId, c) ->
            courseId to
              listOf(
                c.code,
                c.title,
                c.description.ifEmpty { null },
                c.learningOutcomes.ifEmpty { null },
              )
          }
      )
      requisites.add(
        edition to
          matched
            .filter { it.second.requisites.isNotEmpty() }
            .associate { (courseId, c) ->
              courseId to listOf(c.requisites, c.tree, c.requisiteStatus, c.exclusions)
            }
      )
    }
    if (unmatched != null) Files.write(unmatched, listOf("edition_id,code,reason") + misses)
    if (matcher.aliases.isNotEmpty()) {
      report.append(
        "Subject abbreviations learned from cross-listings: " +
          matcher.aliases.entries.joinToString(", ") { "${it.key} = ${it.value}" } +
          "\n"
      )
    }

    val keys = "course_id TEXT NOT NULL, period_id TEXT NOT NULL REFERENCES period"
    val provenance =
      "recorded_seq INTEGER NOT NULL REFERENCES source_edition(seq), " +
        "source_file_id INTEGER NOT NULL REFERENCES source_file"
    val description =
      "catalog_code TEXT NOT NULL, title TEXT NOT NULL, text TEXT, learning_outcomes TEXT"
    val requisite =
      "text TEXT NOT NULL, tree TEXT CHECK (tree IS NULL OR json_valid(tree)), " +
        "status TEXT NOT NULL, exclusions TEXT CHECK (exclusions IS NULL OR json_valid(exclusions))"
    writeFact(db, "course_description", "$keys, $description, $provenance", 4, descriptions)
    writeFact(db, "course_requisite", "$keys, $requisite, $provenance", 4, requisites)
    return report.toString()
  }

  private fun writeFact(
    db: Connection,
    name: String,
    columns: String,
    width: Int,
    editions: List<Pair<CatalogEdition, Map<UUID, List<String?>>>>,
  ) {
    db.execute(
      "CREATE TABLE current_$name ($columns, PRIMARY KEY (course_id)) STRICT",
      "CREATE TABLE ${name}_history ($columns, " +
        "superseded_seq INTEGER NOT NULL REFERENCES source_edition(seq), " +
        "CHECK (superseded_seq > recorded_seq), " +
        "PRIMARY KEY (course_id, period_id, recorded_seq)) STRICT",
    )
    val versions = versions(db, editions)
    val marks = List(width + 4) { "?" }.joinToString(", ")
    fun values(v: Version) =
      listOf(v.courseId.toString(), v.periodId) + v.value + listOf(v.recordedSeq, v.fileId)
    db.batch(
      "INSERT INTO current_$name VALUES ($marks)",
      versions.filter { it.supersededSeq == null },
    ) {
      values(it)
    }
    db.batch(
      "INSERT INTO ${name}_history VALUES ($marks, ?)",
      versions.filter { it.supersededSeq != null },
    ) {
      values(it) + it.supersededSeq
    }
  }

  /**
   * Walks each key's editions in order, opening a version when a course's fact first appears or
   * changes, and closing the one before with the edition's seq. As the catalog is a latest source,
   * the open versions of every key but the newest are closed by the next key's first edition after
   * them.
   */
  private fun versions(
    db: Connection,
    editions: List<Pair<CatalogEdition, Map<UUID, List<String?>>>>,
  ): List<Version> {
    val all = mutableListOf<Version>()
    val byKey = editions.groupBy { it.first.edition.key }.toSortedMap()
    val keyOrder = byKey.keys.toList()
    for ((k, key) in keyOrder.withIndex()) {
      val open = HashMap<UUID, Version>()
      for ((edition, facts) in byKey.getValue(key)) {
        val seq = edition.edition.seq
        val file by lazy {
          Editions.fileId(db, edition.edition, edition.edition.path + "courses.pdf")
        }
        for ((id, version) in open.entries.toList()) {
          if (facts[id] != version.value) {
            version.supersededSeq = seq
            open.remove(id)
          }
        }
        for ((id, value) in facts) {
          if (id in open) continue
          Version(id, key, value, seq, file).also {
            open[id] = it
            all.add(it)
          }
        }
      }
      if (k < keyOrder.size - 1) {
        val later = keyOrder.drop(k + 1).flatMap { byKey.getValue(it) }.map { it.first.edition.seq }
        for (version in open.values) {
          version.supersededSeq =
            later.filter { it > version.recordedSeq }.minOrNull()
              ?: error("$key: no later edition supersedes seq ${version.recordedSeq}")
        }
      }
    }
    return all
  }

  private fun csvLine(vararg fields: String) =
    fields.joinToString(",") {
      if (it.any { c -> c == ',' || c == '"' || c == '\n' }) "\"" + it.replace("\"", "\"\"") + "\""
      else it
    }
}
