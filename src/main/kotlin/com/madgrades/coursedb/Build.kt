package com.madgrades.coursedb

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.sql.Connection
import java.sql.DriverManager
import java.util.UUID

/**
 * Builds Madgrades' database: a copy of course-data's, plus courses, course offerings, legacy IDs,
 * short codes, the [Periods] calendar, the archive's [Editions], [CourseListings], [Aggregates],
 * [MaterializedViews] and a [SearchIndex], a `course_offering_id` on course-data's `offerings` and
 * `grades` rows, a `display_name` on its `subjects` rows and a `code` on its `instructors` rows.
 */
object Build {
  /**
   * Builds [output] from course-data's database at [input], returning a report. With [published],
   * the last published database, fails if any of its IDs would stop working: `retire` adds them to
   * the legacy IDs, or if any of its codes changed or went away. [catalog] gives courses their full
   * titles and subjects their display names. Fails if a course or instructor has no code in
   * [codes]: `assign-codes` adds them. With [subset], [input] is a [Fixture]'s few courses, and the
   * code ledgers' rows for the rest are left out. [archive] is madgrades-pdf-archive's manifests at
   * the commit course-data pins, and [release] the rest of what the build is from.
   */
  fun run(
    input: Path,
    output: Path,
    legacy: List<LegacyOffering>,
    splits: List<Split>,
    codes: CodeLedgers,
    courseSynonyms: Synonyms = Synonyms(emptyList()),
    nicknames: Synonyms = Synonyms(emptyList()),
    published: Path? = null,
    catalog: Catalog = Catalog(),
    subset: Boolean = false,
    cleanGrades: Path? = null,
    archive: Archive = Archive.EMPTY,
    release: ReleaseInfo = ReleaseInfo(),
    sourceTables: Path? = null,
    history: Path? = null,
    catalogUnmatched: Path? = null,
    maxFlaggedProgramItemsPercent: Double = ProgramItemCheck.MAX_FLAGGED_PERCENT,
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
      readOnly(published).use { checkPublishedCodes(it, codes) }
    }
    Files.copy(input, output, REPLACE_EXISTING)
    return DriverManager.getConnection("jdbc:sqlite:$output").use { db ->
      // Every foreign key is enforced as rows are written, and Keys.check finds any left broken.
      db.execute("PRAGMA foreign_keys = ON")
      db.autoCommit = false
      val courses = Courses.group(Offerings.read(db), splits)
      val match = LegacyMatches.match(legacy, courses)
      val abbreviations = mutableMapOf<String, String>()
      db.query("SELECT subject_code, abbreviation FROM subjects WHERE abbreviation IS NOT NULL") {
        abbreviations[it.getString(1)] = it.getString(2)
      }
      val fullTitles = Titles.fullTitles(courses, catalog, abbreviations)
      val courseCodes =
        Codebooks.resolve(
          codes.courses,
          courses.mapTo(HashSet()) { it.id.toString() },
          legacyCourses(match),
          codes.codes,
          subset,
        )
      val instructorCodes =
        Codebooks.resolve(
          codes.instructors,
          instructorIds(db).toSet(),
          emptyMap(),
          codes.codes,
          subset,
        )
      writeCourses(db, courses, fullTitles, courseCodes)
      Periods.write(
        db,
        Periods.forYears(
          Periods.yearsOf(
            courses.flatMap { c -> c.offerings.map { Periods.termId(it.termCode) } } +
              archive.editions.map { it.key }
          )
        ),
      )
      Editions.write(db, archive, release)
      val displayNames = writeDisplayNames(db, catalog)
      InstructorNames.normalizeTable(db)
      linkOfferings(db, courses)
      val unlinked = linkGrades(db, courses)
      Keys.write(db)
      Provenance.ensureAndPopulate(db, cleanGrades)
      Provenance.ensureSections(db, cleanGrades?.resolveSibling("dir"))
      writeLegacyIds(db, match)
      writeCodes(db, courseCodes, instructorCodes)
      CourseListings.write(db)
      val catalogReport =
        writeCatalog(
          db,
          courses,
          archive,
          sourceTables,
          catalogUnmatched,
          maxFlaggedProgramItemsPercent,
        )
      writeLookupIndexes(db)
      Aggregates.write(db)
      MaterializedViews.write(db)
      MaterializedViews.check(db)
      SearchIndex.write(db, courseSynonyms, nicknames)
      Keys.check(db)
      db.commit()
      db.autoCommit = true
      HistoryAsset.move(db, history)
      db.execute("VACUUM")
      Report.render(courses, legacy, splits) +
        "Grades without a course offering: $unlinked\n" +
        "Courses with a full title: ${fullTitles.size} of ${courses.size}\n" +
        "Subjects with a display name: ${displayNames.first} of ${displayNames.second}\n" +
        "Codes: ${codeReport(courseCodes)} for courses, ${codeReport(instructorCodes)} for " +
        "instructors\n" +
        catalogReport
    }
  }

  /**
   * Writes the Guide catalog's facts and programs and DAPIR's enrollment ranks from course-data's
   * [tables] for [archive]'s editions, every course matched to one of [courses] by
   * [CatalogMatcher]'s rules. Without [tables], writes the empty tables, so every build has the
   * same schema.
   */
  private fun writeCatalog(
    db: Connection,
    courses: List<Course>,
    archive: Archive,
    tables: Path?,
    unmatched: Path?,
    maxFlaggedPercent: Double,
  ): String {
    val editions = if (tables == null) emptyList() else CatalogFacts.read(tables, archive)
    val abbreviations = mutableMapOf<String, String>()
    db.query("SELECT subject_code, abbreviation FROM subjects WHERE abbreviation IS NOT NULL") {
      abbreviations[it.getString(1)] = it.getString(2)
    }
    val numbers = courses.associate { it.id.toString() to it.offerings.last().courseNumber }
    val mainListings = HashMap<UUID, Listing>()
    db.query("SELECT course_id, subject_code FROM course_listings WHERE position = 0") {
      val id = it.getString(1)
      mainListings[UUID.fromString(id)] = Listing(it.getString(2), numbers.getValue(id))
    }
    val matcher =
      CatalogMatcher.learn(
        courses,
        abbreviations,
        editions.map { it.entries to it.year },
        mainListings,
      )
    val skipped = archive.offChain(CatalogFacts.SOURCE)
    return CatalogFacts.write(db, editions, matcher, unmatched) +
      EnrollmentRanks.write(db, tables, archive, courses, matcher) +
      Programs.write(db, tables, archive, ProgramItemCheck.learn(db, editions), maxFlaggedPercent) +
      Editions.checkGuideFiles(db) +
      skipped.joinToString("") { "${it.editionId}: off its key's chain of editions, not loaded\n" }
  }

  /**
   * The code ledger rows [codes] lacks: one for each course and instructor in course-data's
   * database at [input] without a code, courses by first term, instructors by ID.
   */
  fun assignCodes(
    input: Path,
    legacy: List<LegacyOffering>,
    splits: List<Split>,
    codes: CodeLedgers,
  ): Pair<List<CodeRow>, List<CodeRow>> =
    readOnly(input).use { db ->
      val courses = Courses.group(Offerings.read(db), splits)
      val match = LegacyMatches.match(legacy, courses)
      Codebooks.assign(
        codes.courses,
        courses.map { it.id.toString() },
        legacyCourses(match),
        codes.codes,
      ) to Codebooks.assign(codes.instructors, instructorIds(db), emptyMap(), codes.codes)
    }

  private fun legacyCourses(match: LegacyMatch): Map<String, String> =
    match.courses.entries.associate { (old, new) -> old.toString() to new.toString() }

  private fun instructorIds(db: Connection): List<String> = buildList {
    db.query(
      "SELECT DISTINCT instructor_id FROM instructors WHERE instructor_id IS NOT NULL ORDER BY 1"
    ) {
      add(it.getString(1))
    }
  }

  /** How many codes [book] has, and their lengths. */
  private fun codeReport(book: Codebook): String {
    val lengths = book.rows.map { it.code.length }
    return if (lengths.isEmpty()) "0"
    else "${lengths.size} of ${lengths.min()} to ${lengths.max()} characters"
  }

  /**
   * Fails if any code [published] gave is missing from [codes] or now has another number or ID: the
   * ledgers are only appended to, so published codes keep leading where they did.
   */
  private fun checkPublishedCodes(published: Connection, codes: CodeLedgers) {
    for ((table, id, rows) in
      listOf(
        Triple("course_codes", "assigned_course_id", codes.courses),
        Triple("instructor_codes", "instructor_id", codes.instructors),
      )) {
      val exists =
        published.prepareStatement("SELECT 1 FROM sqlite_master WHERE name = ?").use {
          it.setString(1, table)
          it.executeQuery().use { r -> r.next() }
        }
      if (!exists) continue
      val publishedRows = buildList {
        published.query("SELECT number, $id, code FROM $table") {
          add(CodeRow(it.getInt(1), it.getString(2), it.getString(3)))
        }
      }
      val changed = Codebooks.changed(publishedRows, rows)
      check(changed.isEmpty()) {
        "${changed.size} published codes in $table changed or went away, such as " +
          "${changed.first()}. The ledgers in codes/ are only appended to."
      }
    }
  }

  /**
   * Writes the courses, with the report's title and, when the catalog has it, the full title, and
   * their offerings.
   */
  private fun writeCourses(
    db: Connection,
    courses: List<Course>,
    fullTitles: Map<UUID, String>,
    codes: Codebook,
  ) {
    db.execute(
      "CREATE TABLE courses (course_id TEXT PRIMARY KEY, course_number TEXT, title TEXT, " +
        "full_title TEXT, code TEXT NOT NULL UNIQUE)",
      "CREATE TABLE course_offerings (course_offering_id TEXT PRIMARY KEY, " +
        "course_id TEXT NOT NULL REFERENCES courses, " +
        "term_code INTEGER, course_number TEXT, title TEXT)",
      "CREATE INDEX course_offerings_course ON course_offerings (course_id)",
    )
    db.batch("INSERT INTO courses VALUES (?, ?, ?, ?, ?)", courses) { c ->
      listOf(
        c.id.toString(),
        c.number.toString(),
        c.title,
        fullTitles[c.id],
        codes.canonical.getValue(c.id.toString()),
      )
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

  /**
   * Writes `course_codes` and `instructor_codes`, every code and the current ID it leads to, and an
   * instructor's own code on their `instructors` rows. A course's own code is on its row already.
   */
  private fun writeCodes(db: Connection, courses: Codebook, instructors: Codebook) {
    db.execute(
      "CREATE TABLE course_codes (code TEXT PRIMARY KEY, number INTEGER NOT NULL UNIQUE, " +
        "assigned_course_id TEXT NOT NULL, course_id TEXT NOT NULL REFERENCES courses) " +
        "WITHOUT ROWID",
      "CREATE TABLE instructor_codes (code TEXT PRIMARY KEY, number INTEGER NOT NULL UNIQUE, " +
        "instructor_id TEXT NOT NULL REFERENCES instructors (instructor_id)) WITHOUT ROWID",
      "ALTER TABLE instructors ADD COLUMN code TEXT",
    )
    db.batch("INSERT INTO course_codes VALUES (?, ?, ?, ?)", courses.rows) { r ->
      listOf(r.code, r.number, r.id, courses.targets.getValue(r.code))
    }
    db.batch("INSERT INTO instructor_codes VALUES (?, ?, ?)", instructors.rows) { r ->
      listOf(r.code, r.number, r.id)
    }
    db.batch(
      "UPDATE instructors SET code = ? WHERE instructor_id = ?",
      instructors.canonical.entries.toList(),
    ) { (id, code) ->
      listOf(code, id)
    }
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
 * in order, a current ID's legacy IDs, the teachings of a listing's section number, which a grade
 * row joins to credit its instructors, an instructor by code, and a listing's offerings, newest
 * first, which a link like `/courses/psych-202` resolves through. Without them each reads a whole
 * table, or every teaching of a listing for each of its grade rows.
 */
private fun writeLookupIndexes(db: Connection) =
  db.execute(
    "CREATE INDEX course_offerings_term ON course_offerings (term_code, course_offering_id)",
    "CREATE INDEX legacy_ids_id ON legacy_ids (id, kind)",
    "CREATE UNIQUE INDEX instructors_code ON instructors (code)",
    "CREATE INDEX offerings_listing ON offerings " +
      "(subject_code, course_number, term_code DESC, course_offering_id)",
    "CREATE INDEX teachings_section ON teachings " +
      "(term_code, subject_code, course_number, section, instructor_id)",
  )

/** Opens the SQLite database at [path] read-only. */
internal fun readOnly(path: Path): Connection =
  DriverManager.getConnection("jdbc:sqlite:file:$path?mode=ro")
