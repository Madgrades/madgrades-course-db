package com.madgrades.coursedb

import java.sql.Connection

/**
 * The course page's materialized views. SQLite has no native materialized views, so each is a table
 * this build fills from the canonical tables (`grades`, `course_offerings`, `teachings`,
 * `instructors`) by SQL, in the same transaction and file that writes them. A release is never
 * written again, so a view can't fall out of sync with what it's derived from, and [check] fails
 * the build if one disagrees with a recomputation from the canonical tables.
 *
 * Each view holds what the page shows for one selection, keyed by that selection, so the API reads
 * it by primary key or a key prefix:
 * - `mv_course`, by course: the course's A to F counts.
 * - `mv_course_terms`, by course and term: every term the course was offered in, with its counts
 *   that term (all 0 when it has none). It's also the page's GPA over time and its term list.
 * - `mv_course_instructors`, by course and instructor: each instructor credited with a grade row of
 *   the course, with their name, counts and first and last terms. It's also the instructor list.
 * - `mv_course_instructor_terms`, by course, instructor and term: an instructor's counts each term,
 *   and by course and term through `mv_course_instructor_terms_term`, a term's instructors.
 *
 * Counts are of grade rows with counts (redacted rows have none). An instructor is credited with a
 * grade row as [Aggregates] credits it: when they teach a section of its listing with its number,
 * once. A term's counts are of every offering of the course in it.
 */
object MaterializedViews {
  /**
   * The views' schema version, in `mv_schema`. The API refuses a release with an older one, so
   * change it with any change to the views' columns or meaning.
   */
  const val SCHEMA_VERSION = 1

  private val LETTERS = listOf("a", "ab", "b", "bc", "c", "d", "f")

  /** The counts' columns, each a count of students. */
  private val COUNT_COLUMNS = LETTERS.joinToString(", ") { "$it INTEGER NOT NULL CHECK ($it >= 0)" }

  /** The counts' columns, summed from grade rows `g`; 0 when none have counts. */
  private val SUMS = LETTERS.joinToString(", ") { "coalesce(sum(g.${it}_count), 0) AS $it" }

  private val LETTER_LIST = LETTERS.joinToString(", ")

  /** The grade rows each instructor is credited with: one row per grade row and instructor. */
  private const val CREDITED =
    "SELECT DISTINCT g.rowid AS grade_row, t.instructor_id FROM grades g " +
      "JOIN teachings t ON t.term_code = g.term_code AND t.subject_code = g.subject_code " +
      "AND t.course_number = g.course_number AND t.section = g.section " +
      "WHERE g.course_offering_id IS NOT NULL AND t.instructor_id IS NOT NULL"

  fun write(db: Connection) {
    db.execute(
      "CREATE TABLE mv_schema (version INTEGER NOT NULL)",
      "INSERT INTO mv_schema VALUES ($SCHEMA_VERSION)",
      "CREATE TABLE mv_course (course_id TEXT NOT NULL PRIMARY KEY REFERENCES courses, " +
        "$COUNT_COLUMNS) WITHOUT ROWID",
      "CREATE TABLE mv_course_terms (course_id TEXT NOT NULL REFERENCES courses, " +
        "term_code INTEGER NOT NULL, $COUNT_COLUMNS, PRIMARY KEY (course_id, term_code)) " +
        "WITHOUT ROWID",
      "CREATE TABLE mv_course_instructors (course_id TEXT NOT NULL REFERENCES courses, " +
        "instructor_id TEXT NOT NULL REFERENCES instructors (instructor_id), " +
        "display_name TEXT NOT NULL, $COUNT_COLUMNS, first_term_code INTEGER NOT NULL, " +
        "last_term_code INTEGER NOT NULL CHECK (last_term_code >= first_term_code), " +
        "PRIMARY KEY (course_id, instructor_id)) WITHOUT ROWID",
      "CREATE TABLE mv_course_instructor_terms (course_id TEXT NOT NULL REFERENCES courses, " +
        "instructor_id TEXT NOT NULL REFERENCES instructors (instructor_id), " +
        "term_code INTEGER NOT NULL, $COUNT_COLUMNS, " +
        "PRIMARY KEY (course_id, instructor_id, term_code)) WITHOUT ROWID",
      // A term's instructors, for the instructor list once a term is chosen.
      "CREATE INDEX mv_course_instructor_terms_term ON mv_course_instructor_terms " +
        "(course_id, term_code, instructor_id)",
      "INSERT INTO mv_course_terms SELECT co.course_id, co.term_code, $SUMS " +
        "FROM course_offerings co LEFT JOIN grades g USING (course_offering_id) " +
        "GROUP BY co.course_id, co.term_code",
      "INSERT INTO mv_course SELECT c.course_id, " +
        LETTERS.joinToString(", ") { "coalesce(sum(t.$it), 0)" } +
        " FROM courses c LEFT JOIN mv_course_terms t USING (course_id) GROUP BY c.course_id",
      "INSERT INTO mv_course_instructor_terms SELECT co.course_id, c.instructor_id, " +
        "co.term_code, $SUMS FROM ($CREDITED) c JOIN grades g ON g.rowid = c.grade_row " +
        "JOIN course_offerings co USING (course_offering_id) " +
        "GROUP BY co.course_id, c.instructor_id, co.term_code",
      "INSERT INTO mv_course_instructors SELECT t.course_id, t.instructor_id, " +
        "coalesce(i.name, ''), " +
        LETTERS.joinToString(", ") { "sum(t.$it)" } +
        ", min(t.term_code), max(t.term_code) FROM mv_course_instructor_terms t " +
        "JOIN instructors i USING (instructor_id) GROUP BY t.course_id, t.instructor_id",
    )
  }

  /**
   * Fails unless every view agrees with the canonical tables, recomputed another way: each course's
   * counts from its grade rows, and from [Aggregates]' totals, each instructor's from the grade
   * rows they're credited with, and the terms from the course offerings. Run after [write] and
   * [Aggregates.write], in the same transaction.
   */
  fun check(db: Connection) {
    val letterSums = LETTERS.joinToString(", ") { "coalesce(sum(${it}_count), 0)" }
    val graded = LETTERS.joinToString(" + ")
    val checks =
      mapOf(
        "terms that aren't a course offering's, or offerings without their term" to
          "SELECT (SELECT count(*) FROM (SELECT course_id, term_code FROM mv_course_terms " +
            "EXCEPT SELECT course_id, term_code FROM course_offerings)) " +
            "+ (SELECT count(*) FROM (SELECT course_id, term_code FROM course_offerings " +
            "EXCEPT SELECT course_id, term_code FROM mv_course_terms))",
        "courses missing from mv_course" to
          "SELECT (SELECT count(*) FROM courses) - (SELECT count(*) FROM mv_course)",
        "course terms whose counts differ from their grade rows" to
          "SELECT count(*) FROM (SELECT course_id, term_code, $LETTER_LIST FROM mv_course_terms " +
            "EXCEPT SELECT co.course_id, co.term_code, $letterSums FROM course_offerings co " +
            "LEFT JOIN grades USING (course_offering_id) GROUP BY 1, 2)",
        "courses whose counts differ from their grade rows" to
          "SELECT count(*) FROM (SELECT course_id, $LETTER_LIST FROM mv_course EXCEPT " +
            "SELECT c.course_id, $letterSums FROM courses c LEFT JOIN course_offerings co " +
            "USING (course_id) LEFT JOIN grades USING (course_offering_id) GROUP BY 1)",
        "courses whose A to F total or GPA differs from course_grades" to
          "SELECT count(*) FROM mv_course m JOIN course_grades cg USING (course_id) " +
            "WHERE ($graded) != cg.graded OR (cg.gpa IS NULL) != (($graded) = 0) " +
            "OR abs((a * 4.0 + ab * 3.5 + b * 3.0 + bc * 2.5 + c * 2.0 + d * 1.0) " +
            "/ nullif($graded, 0) - cg.gpa) > 1e-9",
        "course instructors whose counts or terms differ from their terms' rows" to
          "SELECT count(*) FROM (SELECT course_id, instructor_id, $LETTER_LIST, first_term_code, " +
            "last_term_code FROM mv_course_instructors EXCEPT SELECT course_id, instructor_id, " +
            LETTERS.joinToString(", ") { "sum($it)" } +
            ", min(term_code), max(term_code) FROM mv_course_instructor_terms GROUP BY 1, 2)",
        "course instructor terms whose counts differ from the grade rows they're credited with" to
          "SELECT count(*) FROM (SELECT course_id, instructor_id, term_code, $LETTER_LIST " +
            "FROM mv_course_instructor_terms EXCEPT SELECT co.course_id, t.instructor_id, " +
            "co.term_code, $letterSums FROM course_offerings co " +
            "JOIN grades g USING (course_offering_id) " +
            "JOIN (SELECT DISTINCT term_code, subject_code, course_number, section, instructor_id " +
            "FROM teachings WHERE instructor_id IS NOT NULL) t " +
            "USING (term_code, subject_code, course_number, section) GROUP BY 1, 2, 3)",
        "course instructors whose name differs from instructors" to
          "SELECT count(*) FROM mv_course_instructors m JOIN instructors i USING (instructor_id) " +
            "WHERE m.display_name != coalesce(i.name, '')",
      )
    val failures = mutableListOf<String>()
    for ((what, sql) in checks) {
      db.query(sql) { r ->
        val count = r.getLong(1)
        if (count != 0L) failures.add("$what: $count")
      }
    }
    check(failures.isEmpty()) {
      "The materialized views disagree with the canonical tables:\n" + failures.joinToString("\n")
    }
  }
}
