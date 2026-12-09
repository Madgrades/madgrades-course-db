package com.madgrades.coursedb

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.sql.Connection
import java.sql.DriverManager

/**
 * A small database for the API's and the site's end-to-end tests: course-data's database cut down
 * to a few courses, then built by [Build] as a release is. It has every table, column, index and
 * materialized view a release has, so the API opens it as one, and its courses keep their release
 * IDs, legacy IDs and codes.
 */
object Fixture {
  /**
   * Reads a selection file: one listing per line, a subject abbreviation and a number such as `COMP
   * SCI 577`. Text after `#` and blank lines are ignored.
   */
  fun readSelection(path: Path): List<String> =
    Files.readAllLines(path).map { it.substringBefore('#').trim() }.filter { it.isNotEmpty() }

  /**
   * Copies course-data's database at [input] to [output] with only the courses [listings] name,
   * each the course last listed that way, whole: every offering in every term, under all of its
   * cross-listed subjects, with their sections, meetings, teachings, grade rows and instructors.
   * Every subject is kept.
   *
   * @throws IllegalArgumentException when a listing isn't a subject abbreviation and a number, or
   *   no course was ever listed that way.
   */
  fun subset(input: Path, output: Path, listings: List<String>, splits: List<Split>) {
    Files.copy(input, output, REPLACE_EXISTING)
    open(output).use { db ->
      db.autoCommit = false
      val courses = Courses.group(Offerings.read(db), splits)
      val codes = subjectCodes(db)
      val selected = listings.mapTo(LinkedHashSet()) { find(it, courses, codes) }
      keep(db, selected)
      db.commit()
      db.autoCommit = true
      db.execute("VACUUM")
    }
  }

  /** The course last listed as [listing], such as `COMP SCI 577`. */
  private fun find(listing: String, courses: List<Course>, codes: Map<String, String>): Course {
    val abbreviation = listing.substringBeforeLast(' ').trim()
    val number = listing.substringAfterLast(' ').toIntOrNull()
    require(number != null && abbreviation.isNotEmpty() && abbreviation != listing) {
      "$listing isn't a subject abbreviation and a number, such as COMP SCI 577."
    }
    val code = requireNotNull(codes[abbreviation]) { "No subject is abbreviated $abbreviation." }
    val wanted = Listing(code, number)
    return requireNotNull(
      courses
        .flatMap { c -> c.offerings.filter { wanted in it.listings }.map { it.termCode to c } }
        .maxByOrNull { it.first }
        ?.second
    ) {
      "No course was ever listed as $listing."
    }
  }

  private fun subjectCodes(db: Connection): Map<String, String> = buildMap {
    db.query("SELECT abbreviation, subject_code FROM subjects WHERE abbreviation IS NOT NULL") {
      put(it.getString(1), it.getString(2))
    }
  }

  /** Deletes every row that isn't [courses]'. */
  private fun keep(db: Connection, courses: Collection<Course>) {
    db.execute(
      "CREATE TEMP TABLE kept (term_code INTEGER, subject_code TEXT, course_number TEXT, " +
        "offer INTEGER)",
      "CREATE INDEX temp.kept_offer ON kept (term_code, subject_code, course_number, offer)",
    )
    val offers = courses.flatMap { c ->
      c.offerings.flatMap { o -> o.offers.map { (subject, offer) -> Triple(o, subject, offer) } }
    }
    db.batch("INSERT INTO kept VALUES (?, ?, ?, ?)", offers) { (o, subject, offer) ->
      listOf(o.termCode, subject, o.courseNumber.toString(), offer)
    }
    fun listing(t: String) =
      "k.term_code = $t.term_code AND k.subject_code = $t.subject_code AND " +
        "k.course_number = $t.course_number"
    val tables = tableNames(db)
    for (t in listOf("offerings", "sections", "meetings", "teachings").filter { it in tables }) {
      db.execute(
        "DELETE FROM $t WHERE NOT EXISTS " +
          "(SELECT 1 FROM kept k WHERE ${listing(t)} AND k.offer IS $t.offer)"
      )
    }
    // Grade reports have no offer number; the build links them through their sections.
    db.execute(
      "DELETE FROM grades WHERE NOT EXISTS (SELECT 1 FROM kept k WHERE ${listing("grades")})",
      "DELETE FROM instructors WHERE instructor_id IS NULL OR instructor_id NOT IN " +
        "(SELECT instructor_id FROM teachings WHERE instructor_id IS NOT NULL)",
    )
  }

  private fun tableNames(db: Connection): Set<String> = buildSet {
    db.query("SELECT name FROM sqlite_master WHERE type = 'table'") { add(it.getString(1)) }
  }

  private fun open(path: Path): Connection = DriverManager.getConnection("jdbc:sqlite:$path")
}
