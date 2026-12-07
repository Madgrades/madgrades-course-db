package com.madgrades.coursedb

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.sql.Connection
import java.sql.DriverManager
import java.util.UUID

/**
 * Builds Madgrades' database: a copy of course-data's, plus courses, course offerings, legacy IDs
 * [Aggregates] and a [SearchIndex], and a `course_offering_id` on course-data's `offerings` and
 * `grades` rows.
 */
object Build {
  /**
   * Builds [output] from course-data's database at [input], returning a report. With [published],
   * the last published database, fails if any of its IDs would stop working: `retire` adds them to
   * the legacy IDs.
   */
  fun run(
    input: Path,
    output: Path,
    legacy: List<LegacyOffering>,
    splits: List<Split>,
    courseSynonyms: Synonyms = Synonyms(emptyList()),
    nicknames: Synonyms = Synonyms(emptyList()),
    published: Path? = null,
  ): String {
    if (published != null) {
      val missing =
        readOnly(input).use { db ->
          val courses = Courses.group(Offerings.read(db), splits)
          readOnly(published).use {
            PublishedIds.missing(it, courses, LegacyMatches.match(legacy, courses))
          }
        }
      check(missing.isEmpty()) {
        "${missing.size} published offering and course IDs would stop working, such as " +
          "${missing.first().offeringId}. Run retire to add them to the legacy IDs."
      }
    }
    Files.copy(input, output, REPLACE_EXISTING)
    return DriverManager.getConnection("jdbc:sqlite:$output").use { db ->
      db.autoCommit = false
      val courses = Courses.group(Offerings.read(db), splits)
      val match = LegacyMatches.match(legacy, courses)
      writeCourses(db, courses)
      linkOfferings(db, courses)
      val unlinked = linkGrades(db, courses)
      writeLegacyIds(db, match)
      Aggregates.write(db)
      SearchIndex.write(db, courseSynonyms, nicknames)
      db.commit()
      db.autoCommit = true
      db.execute("VACUUM")
      Report.render(courses, legacy, splits) + "Grades without a course offering: $unlinked\n"
    }
  }

  private fun writeCourses(db: Connection, courses: List<Course>) {
    db.execute(
      "CREATE TABLE courses (course_id TEXT PRIMARY KEY, course_number TEXT, title TEXT)",
      "CREATE TABLE course_offerings (course_offering_id TEXT PRIMARY KEY, course_id TEXT, " +
        "term_code INTEGER, course_number TEXT, title TEXT)",
      "CREATE INDEX course_offerings_course ON course_offerings (course_id)",
    )
    db.batch("INSERT INTO courses VALUES (?, ?, ?)", courses) { c ->
      listOf(
        c.id.toString(),
        c.number.toString(),
        c.offerings.lastOrNull { it.title.isNotEmpty() }?.title ?: "",
      )
    }
    db.batch(
      "INSERT INTO course_offerings VALUES (?, ?, ?, ?, ?)",
      courses.flatMap { c -> c.offerings.map { c to it } },
    ) { (c, o) ->
      listOf(o.id.toString(), c.id.toString(), o.termCode, o.courseNumber.toString(), o.title)
    }
  }

  private fun linkOfferings(db: Connection, courses: List<Course>) {
    db.execute(
      "ALTER TABLE offerings ADD COLUMN course_offering_id TEXT",
      "CREATE INDEX offerings_course_offering ON offerings (course_offering_id)",
    )
    val rows = courses.flatMap { c -> c.offerings.flatMap { o -> o.offers.map { o to it } } }
    db.batch(
      "UPDATE offerings SET course_offering_id = ? " +
        "WHERE term_code = ? AND subject_code = ? AND course_number = ? AND offer IS ?",
      rows,
    ) { (o, offer) ->
      listOf(o.id.toString(), o.termCode, offer.first, o.courseNumber.toString(), offer.second)
    }
  }

  /**
   * Links each grade row to the course offering of its subject and number in its term. When a
   * subject and number is in several offerings, the grade's section decides through the section's
   * offer number; grades it can't decide stay unlinked. Returns how many.
   */
  private fun linkGrades(db: Connection, courses: List<Course>): Int {
    val byListing = HashMap<Triple<Int, String, Int>, MutableSet<UUID>>()
    val byOffer = HashMap<Pair<Triple<Int, String, Int>, Int?>, UUID>()
    for (o in courses.flatMap { it.offerings }) {
      for ((subject, offer) in o.offers) {
        val listing = Triple(o.termCode, subject, o.courseNumber)
        byListing.getOrPut(listing) { mutableSetOf() }.add(o.id)
        byOffer[listing to offer] = o.id
      }
    }
    val sectionOffers = HashMap<Pair<Triple<Int, String, Int>, String>, MutableSet<Int?>>()
    db.query(
      "SELECT DISTINCT term_code, subject_code, course_number, section, offer FROM sections"
    ) { r ->
      val listing = Triple(r.getInt(1), r.getString(2), r.getString(3).toInt())
      sectionOffers
        .getOrPut(listing to r.getString(4)) { mutableSetOf() }
        .add(r.getObject(5)?.let { (it as Number).toInt() })
    }

    db.execute(
      "ALTER TABLE grades ADD COLUMN course_offering_id TEXT",
      "CREATE INDEX grades_course_offering ON grades (course_offering_id)",
    )
    val links = mutableListOf<Pair<Long, UUID>>()
    var unlinked = 0
    db.query("SELECT rowid, term_code, subject_code, course_number, section FROM grades") { r ->
      val listing = Triple(r.getInt(2), r.getString(3), r.getString(4).toInt())
      val candidates = byListing[listing].orEmpty()
      val id =
        candidates.singleOrNull()
          ?: sectionOffers[listing to r.getString(5)]
            .orEmpty()
            .mapNotNull { byOffer[listing to it] }
            .toSet()
            .singleOrNull()
      if (id == null) unlinked++ else links.add(r.getLong(1) to id)
    }
    db.batch("UPDATE grades SET course_offering_id = ? WHERE rowid = ?", links) { (rowid, id) ->
      listOf(id.toString(), rowid)
    }
    return unlinked
  }

  private fun writeLegacyIds(db: Connection, match: LegacyMatch) {
    db.execute("CREATE TABLE legacy_ids (legacy_id TEXT PRIMARY KEY, kind TEXT, id TEXT)")
    val rows =
      match.courses.map { (old, new) -> listOf(old.toString(), "course", new.toString()) } +
        match.offerings.map { (old, new) ->
          listOf(old.toString(), "course_offering", new.toString())
        }
    db.batch("INSERT INTO legacy_ids VALUES (?, ?, ?)", rows.sortedBy { it[0] }) { it }
  }
}

/** Opens the SQLite database at [path] read-only. */
internal fun readOnly(path: Path): Connection =
  DriverManager.getConnection("jdbc:sqlite:file:$path?mode=ro")
