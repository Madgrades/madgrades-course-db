package com.madgrades.coursedb

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.sql.Connection
import java.sql.DriverManager
import java.util.UUID

/**
 * Builds Madgrades' database: a copy of course-data's, plus courses, course offerings, legacy IDs
 * [Aggregates], [MaterializedViews] and a [SearchIndex], a `course_offering_id` on course-data's
 * `offerings` and `grades` rows, and a `display_name` on its `subjects` rows.
 */
object Build {
  /**
   * Builds [output] from course-data's database at [input], returning a report. With [published],
   * the last published database, fails if any of its IDs would stop working: `retire` adds them to
   * the legacy IDs. [catalog] gives courses their full titles and subjects their display names.
   */
  fun run(
    input: Path,
    output: Path,
    legacy: List<LegacyOffering>,
    splits: List<Split>,
    courseSynonyms: Synonyms = Synonyms(emptyList()),
    nicknames: Synonyms = Synonyms(emptyList()),
    published: Path? = null,
    catalog: Catalog = Catalog(),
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
      val abbreviations = mutableMapOf<String, String>()
      db.query("SELECT subject_code, abbreviation FROM subjects WHERE abbreviation IS NOT NULL") {
        abbreviations[it.getString(1)] = it.getString(2)
      }
      val fullTitles = Titles.fullTitles(courses, catalog, abbreviations)
      writeCourses(db, courses, fullTitles)
      val displayNames = writeDisplayNames(db, catalog)
      linkOfferings(db, courses)
      val unlinked = linkGrades(db, courses)
      writeLegacyIds(db, match)
      writeLookupIndexes(db)
      Aggregates.write(db)
      MaterializedViews.write(db)
      MaterializedViews.check(db)
      SearchIndex.write(db, courseSynonyms, nicknames)
      db.commit()
      db.autoCommit = true
      db.execute("VACUUM")
      Report.render(courses, legacy, splits) +
        "Grades without a course offering: $unlinked\n" +
        "Courses with a full title: ${fullTitles.size} of ${courses.size}\n" +
        "Subjects with a display name: ${displayNames.first} of ${displayNames.second}\n"
    }
  }

  /**
   * Writes the courses, with the report's title and, when the catalog has it, the full title, and
   * their offerings.
   */
  private fun writeCourses(db: Connection, courses: List<Course>, fullTitles: Map<UUID, String>) {
    db.execute(
      "CREATE TABLE courses (course_id TEXT PRIMARY KEY, course_number TEXT, title TEXT, " +
        "full_title TEXT)",
      "CREATE TABLE course_offerings (course_offering_id TEXT PRIMARY KEY, course_id TEXT, " +
        "term_code INTEGER, course_number TEXT, title TEXT)",
      "CREATE INDEX course_offerings_course ON course_offerings (course_id)",
    )
    db.batch("INSERT INTO courses VALUES (?, ?, ?, ?)", courses) { c ->
      listOf(c.id.toString(), c.number.toString(), c.title, fullTitles[c.id])
    }
    db.batch(
      "INSERT INTO course_offerings VALUES (?, ?, ?, ?, ?)",
      courses.flatMap { c -> c.offerings.map { c to it } },
    ) { (c, o) ->
      listOf(o.id.toString(), c.id.toString(), o.termCode, o.courseNumber.toString(), o.title)
    }
  }

  /**
   * Adds a `display_name` to course-data's subjects, the catalog's proper-case name, or NULL when
   * it has none. Returns how many subjects have one, and how many there are.
   */
  private fun writeDisplayNames(db: Connection, catalog: Catalog): Pair<Int, Int> {
    db.execute("ALTER TABLE subjects ADD COLUMN display_name TEXT")
    val names = mutableListOf<Pair<String, String?>>()
    db.query("SELECT subject_code, abbreviation, name FROM subjects") { r ->
      val code = r.getString(1)
      names.add(code to Titles.displayName(code, r.getString(2), r.getString(3), catalog))
    }
    db.batch(
      "UPDATE subjects SET display_name = ? WHERE subject_code = ?",
      names.filter { it.second != null },
    ) { (code, name) ->
      listOf(name, code)
    }
    return names.count { it.second != null } to names.size
  }

  private fun linkOfferings(db: Connection, courses: List<Course>) {
    db.execute(
      "ALTER TABLE offerings ADD COLUMN course_offering_id TEXT",
      "CREATE INDEX offerings_course_offering ON offerings (course_offering_id, subject_code)",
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

/**
 * Indexes the API's lookups that course-data's indexes don't serve: the course offerings of a term
 * in order, a current ID's legacy IDs, and the teachings of a listing's section number, which a
 * grade row joins to credit its instructors. Without them each reads a whole table, or every
 * teaching of a listing for each of its grade rows.
 */
private fun writeLookupIndexes(db: Connection) =
  db.execute(
    "CREATE INDEX course_offerings_term ON course_offerings (term_code, course_offering_id)",
    "CREATE INDEX legacy_ids_id ON legacy_ids (id, kind)",
    "CREATE INDEX teachings_section ON teachings " +
      "(term_code, subject_code, course_number, section, instructor_id)",
  )

/** Opens the SQLite database at [path] read-only. */
internal fun readOnly(path: Path): Connection =
  DriverManager.getConnection("jdbc:sqlite:file:$path?mode=ro")
