package com.madgrades.coursedb

import java.sql.Connection

/**
 * The course, instructor and subject pages' materialized views. SQLite has no native materialized
 * views, so each is a table this build fills from the canonical tables (`grades`,
 * `course_offerings`, `teachings`, `instructors`) by SQL, in the same transaction and file that
 * writes them. A release is never written again, so a view can't fall out of sync with what it's
 * derived from, and [check] fails the build if one disagrees with a recomputation from the
 * canonical tables.
 *
 * Each view holds what the page shows for one selection, keyed by that selection, so the API reads
 * it by primary key or a key prefix:
 * - `mv_course`, by course: the course's counts.
 * - `mv_course_terms`, by course and term: every term the course was offered in, with its counts
 *   that term (all 0 when it has none). It's also the page's GPA over time and its term list.
 * - `mv_course_instructors`, by course and instructor: each instructor credited with a grade row of
 *   the course, with their name, counts and first and last terms. It's also the instructor list.
 * - `mv_course_instructor_terms`, by course, instructor and term: an instructor's counts each term.
 * - `mv_instructor`, by instructor: every instructor's counts and the first and last terms they
 *   taught (NULL when none).
 * - `mv_instructor_terms`, by instructor and term: every term they taught a section in, with their
 *   counts that term (all 0 when it has none, such as a term without grade reports yet), as
 *   `mv_course_terms` lists every term a course was offered in. It's the instructor page's GPA over
 *   time.
 * - `mv_instructor_courses`, by instructor and course: each course they taught a section of or are
 *   credited with a grade row of, with their counts and the first and last terms they taught it.
 *   It's the instructor page's course list; where they're credited, its counts are
 *   `mv_course_instructors`' keyed the other way round.
 * - `mv_subject`, by subject: every subject's counts, from the grade rows listed under it, and the
 *   first and last terms of those rows (NULL when none).
 * - `mv_subject_terms`, by subject and term: its counts each term it has grade rows in. It's the
 *   subject page's GPA over time.
 * - `mv_subject_courses`, by subject and course: each course with an offering listed under the
 *   subject, with the course's own A to F total, grade reports and GPA, as the explore pages list a
 *   subject's courses, and an index for each way the subject page sorts them.
 *
 * Counts are the grade report's: how many students got each grade, A to F and S, U, CR, N, P, I,
 * NW, NR and other, as `{grade}_count`, and `grade_reports`, how many sections' grade reports had
 * counts (redacted rows have none), counted as [Aggregates] counts them, with a cross-listed
 * section's rows as one report, so a page can tell no grade reports from reports without A to F
 * grades. An instructor is credited with a grade row as [Aggregates] credits it: when they teach a
 * section of its listing with its number, once. A term's counts are of every offering of the course
 * in it. The few grade rows without a course offering count toward their instructors'
 * `mv_instructor` and `mv_instructor_terms`, as they do toward `instructor_grades`, but toward no
 * course. The instructor views list every term and course an instructor taught a section in, from
 * `teachings`, with 0 counts where they have no grade reports.
 */
object MaterializedViews {
  /**
   * The views' schema version, in `mv_schema`. The API refuses a release with an older one, so
   * change it with any change to the views' columns or meaning.
   */
  const val SCHEMA_VERSION = 3

  private const val PROVENANCE_COLUMNS =
    "pdf_page_start INTEGER, pdf_page_end INTEGER, " +
      "raw_csv_line_start INTEGER, raw_csv_line_end INTEGER, " +
      "clean_csv_line_start INTEGER, clean_csv_line_end INTEGER, " +
      "CHECK ((pdf_page_start IS NULL) = (pdf_page_end IS NULL)), " +
      "CHECK (pdf_page_end >= pdf_page_start), " +
      "CHECK ((raw_csv_line_start IS NULL) = (raw_csv_line_end IS NULL)), " +
      "CHECK (raw_csv_line_end >= raw_csv_line_start), " +
      "CHECK ((clean_csv_line_start IS NULL) = (clean_csv_line_end IS NULL)), " +
      "CHECK (clean_csv_line_end >= clean_csv_line_start)"

  private const val PROVENANCE_RANGE_LIST =
    "pdf_page_start, pdf_page_end, raw_csv_line_start, raw_csv_line_end, " +
      "clean_csv_line_start, clean_csv_line_end"

  private const val PROVENANCE_AGGREGATES =
    "min(g.pdf_page), max(g.pdf_page), min(g.raw_csv_line), max(g.raw_csv_line), " +
      "min(g.clean_csv_line), max(g.clean_csv_line)"

  /** The grades that count toward a GPA. */
  private val A_TO_F = listOf("a", "ab", "b", "bc", "c", "d", "f")

  /** The grades of a grade report, each with a `{grade}_count` column in `grades` and the views. */
  private val GRADES = A_TO_F + listOf("s", "u", "cr", "n", "p", "i", "nw", "nr", "other")

  /** The views' count columns: each grade's, then `grade_reports`. */
  private val COUNTS = GRADES.map { "${it}_count" } + "grade_reports"

  private val COUNT_LIST = COUNTS.joinToString(", ")

  private val COUNT_COLUMNS = COUNTS.joinToString(", ") { "$it INTEGER NOT NULL CHECK ($it >= 0)" }

  /**
   * How many sections' grade reports with counts the grade rows `g` are, as [Aggregates] counts.
   */
  private const val REPORTS =
    "count(DISTINCT CASE WHEN g.a_count IS NOT NULL THEN ${Aggregates.SECTION} END)"

  /** The counts summed from grade rows `g`, all 0 when there are none. */
  private val SUMS = (GRADES.map { "coalesce(sum(g.${it}_count), 0)" } + REPORTS).joinToString(", ")

  /** [SUMS], each named for its column. */
  private val NAMED_SUMS =
    (GRADES.map { "coalesce(sum(g.${it}_count), 0) AS ${it}_count" } + "$REPORTS AS grade_reports")
      .joinToString(", ")

  /** The counts of a left-joined row `s`, 0 without one. */
  private val JOINED_COUNTS = COUNTS.joinToString(", ") { "coalesce(s.$it, 0)" }

  /** The counts summed from view rows `t`. */
  private val VIEW_SUMS = COUNTS.joinToString(", ") { "sum(t.$it)" }

  /** How many A to F grades, the grades that count toward a GPA, a view's row has. */
  private val GRADED = A_TO_F.joinToString(" + ") { "${it}_count" }

  private val GPA =
    "(a_count * 4.0 + ab_count * 3.5 + b_count * 3.0 + bc_count * 2.5 + c_count * 2.0 + " +
      "d_count * 1.0) / nullif($GRADED, 0)"

  /**
   * The grade rows each instructor is credited with: one row per grade row and instructor. A few
   * rows have no course offering; they count toward the instructor's totals but no course's.
   */
  private const val CREDITED_ANY =
    "SELECT DISTINCT g.rowid AS grade_row, t.instructor_id FROM grades g " +
      "JOIN teachings t ON t.term_code = g.term_code AND t.subject_code = g.subject_code " +
      "AND t.course_number = g.course_number AND t.section = g.section " +
      "WHERE t.instructor_id IS NOT NULL"

  /** [CREDITED_ANY], of a course offering. */
  private const val CREDITED = "$CREDITED_ANY AND g.course_offering_id IS NOT NULL"

  /** The terms each instructor taught a section in. */
  private const val TAUGHT_TERMS =
    "SELECT DISTINCT instructor_id, term_code FROM teachings WHERE instructor_id IS NOT NULL"

  /** The courses each instructor taught a section of, and in which terms. */
  private const val TAUGHT_COURSES =
    "SELECT DISTINCT t.instructor_id, co.course_id, t.term_code FROM teachings t " +
      "JOIN offerings o USING (term_code, subject_code, course_number, offer) " +
      "JOIN course_offerings co USING (course_offering_id) WHERE t.instructor_id IS NOT NULL"

  fun write(db: Connection) {
    db.execute(
      "CREATE TABLE mv_schema (version INTEGER NOT NULL)",
      "INSERT INTO mv_schema VALUES ($SCHEMA_VERSION)",
      "CREATE TABLE mv_course (course_id TEXT NOT NULL PRIMARY KEY REFERENCES courses, " +
        "$COUNT_COLUMNS) WITHOUT ROWID",
      "CREATE TABLE mv_course_terms (course_id TEXT NOT NULL REFERENCES courses, " +
        "term_code INTEGER NOT NULL, $COUNT_COLUMNS, $PROVENANCE_COLUMNS, " +
        "PRIMARY KEY (course_id, term_code)) WITHOUT ROWID",
      "CREATE TABLE mv_course_instructors (course_id TEXT NOT NULL REFERENCES courses, " +
        "instructor_id TEXT NOT NULL REFERENCES instructors (instructor_id), " +
        "display_name TEXT NOT NULL, $COUNT_COLUMNS, first_term_code INTEGER NOT NULL, " +
        "last_term_code INTEGER NOT NULL CHECK (last_term_code >= first_term_code), " +
        "PRIMARY KEY (course_id, instructor_id)) WITHOUT ROWID",
      "CREATE TABLE mv_course_instructor_terms (course_id TEXT NOT NULL REFERENCES courses, " +
        "instructor_id TEXT NOT NULL REFERENCES instructors (instructor_id), " +
        "term_code INTEGER NOT NULL, $COUNT_COLUMNS, " +
        "PRIMARY KEY (course_id, instructor_id, term_code)) WITHOUT ROWID",
      "CREATE TABLE mv_instructor (instructor_id TEXT NOT NULL PRIMARY KEY " +
        "REFERENCES instructors (instructor_id), $COUNT_COLUMNS, first_term_code INTEGER, " +
        "last_term_code INTEGER, CHECK ((first_term_code IS NULL) = (last_term_code IS NULL)), " +
        "CHECK (last_term_code >= first_term_code)) WITHOUT ROWID",
      "CREATE TABLE mv_instructor_terms (instructor_id TEXT NOT NULL " +
        "REFERENCES instructors (instructor_id), term_code INTEGER NOT NULL, $COUNT_COLUMNS, " +
        "PRIMARY KEY (instructor_id, term_code)) WITHOUT ROWID",
      "CREATE TABLE mv_instructor_courses (instructor_id TEXT NOT NULL " +
        "REFERENCES instructors (instructor_id), course_id TEXT NOT NULL REFERENCES courses, " +
        "$COUNT_COLUMNS, first_term_code INTEGER NOT NULL, " +
        "last_term_code INTEGER NOT NULL CHECK (last_term_code >= first_term_code), " +
        "PRIMARY KEY (instructor_id, course_id)) WITHOUT ROWID",
      "CREATE TABLE mv_subject (subject_code TEXT NOT NULL PRIMARY KEY " +
        "REFERENCES subjects (subject_code), $COUNT_COLUMNS, first_term_code INTEGER, " +
        "last_term_code INTEGER, CHECK ((first_term_code IS NULL) = (last_term_code IS NULL)), " +
        "CHECK (last_term_code >= first_term_code)) WITHOUT ROWID",
      "CREATE TABLE mv_subject_terms (subject_code TEXT NOT NULL " +
        "REFERENCES subjects (subject_code), term_code INTEGER NOT NULL, $COUNT_COLUMNS, " +
        "PRIMARY KEY (subject_code, term_code)) WITHOUT ROWID",
      "CREATE TABLE mv_subject_courses (subject_code TEXT NOT NULL " +
        "REFERENCES subjects (subject_code), course_id TEXT NOT NULL REFERENCES courses, " +
        "graded INTEGER NOT NULL CHECK (graded >= 0), " +
        "grade_reports INTEGER NOT NULL CHECK (grade_reports >= 0), " +
        "gpa REAL CHECK ((gpa IS NULL) = (graded = 0)), " +
        "PRIMARY KEY (subject_code, course_id)) WITHOUT ROWID",
      "INSERT INTO mv_course_terms SELECT co.course_id, co.term_code, $SUMS, " +
        "$PROVENANCE_AGGREGATES FROM course_offerings co " +
        "LEFT JOIN grades g USING (course_offering_id) GROUP BY co.course_id, co.term_code",
      "INSERT INTO mv_course SELECT c.course_id, " +
        COUNTS.joinToString(", ") { "coalesce(sum(t.$it), 0)" } +
        " FROM courses c LEFT JOIN mv_course_terms t USING (course_id) GROUP BY c.course_id",
      "INSERT INTO mv_course_instructor_terms SELECT co.course_id, c.instructor_id, " +
        "co.term_code, $SUMS FROM ($CREDITED) c JOIN grades g ON g.rowid = c.grade_row " +
        "JOIN course_offerings co USING (course_offering_id) " +
        "GROUP BY co.course_id, c.instructor_id, co.term_code",
      "INSERT INTO mv_course_instructors SELECT t.course_id, t.instructor_id, " +
        "coalesce(i.name, ''), $VIEW_SUMS, min(t.term_code), max(t.term_code) " +
        "FROM mv_course_instructor_terms t JOIN instructors i USING (instructor_id) " +
        "GROUP BY t.course_id, t.instructor_id",
      "INSERT INTO mv_instructor_terms SELECT k.instructor_id, k.term_code, $JOINED_COUNTS " +
        "FROM ($TAUGHT_TERMS) k LEFT JOIN (SELECT c.instructor_id, g.term_code, $NAMED_SUMS " +
        "FROM ($CREDITED_ANY) c JOIN grades g ON g.rowid = c.grade_row GROUP BY 1, 2) s " +
        "USING (instructor_id, term_code)",
      "INSERT INTO mv_instructor_courses SELECT k.instructor_id, k.course_id, $JOINED_COUNTS, " +
        "k.first_term_code, k.last_term_code FROM (SELECT instructor_id, course_id, " +
        "min(term_code) AS first_term_code, max(term_code) AS last_term_code FROM (" +
        "$TAUGHT_COURSES UNION SELECT c.instructor_id, co.course_id, g.term_code " +
        "FROM ($CREDITED) c JOIN grades g ON g.rowid = c.grade_row " +
        "JOIN course_offerings co USING (course_offering_id)) GROUP BY 1, 2) k " +
        "LEFT JOIN (SELECT c.instructor_id, co.course_id, $NAMED_SUMS FROM ($CREDITED) c " +
        "JOIN grades g ON g.rowid = c.grade_row JOIN course_offerings co " +
        "USING (course_offering_id) GROUP BY 1, 2) s USING (instructor_id, course_id)",
      "INSERT INTO mv_instructor SELECT i.instructor_id, " +
        COUNTS.joinToString(", ") { "coalesce(sum(t.$it), 0)" } +
        ", min(t.term_code), max(t.term_code) FROM instructors i " +
        "LEFT JOIN mv_instructor_terms t USING (instructor_id) GROUP BY i.instructor_id",
      "INSERT INTO mv_subject_terms SELECT g.subject_code, g.term_code, $SUMS FROM grades g " +
        "GROUP BY g.subject_code, g.term_code",
      "INSERT INTO mv_subject SELECT s.subject_code, " +
        COUNTS.joinToString(", ") { "coalesce(sum(t.$it), 0)" } +
        ", min(t.term_code), max(t.term_code) FROM subjects s " +
        "LEFT JOIN mv_subject_terms t USING (subject_code) GROUP BY s.subject_code",
      "INSERT INTO mv_subject_courses SELECT m.subject_code, m.course_id, " +
        "coalesce(cg.graded, 0), coalesce(cg.grade_reports, 0), cg.gpa FROM (" +
        "SELECT DISTINCT o.subject_code, co.course_id FROM offerings o " +
        "JOIN course_offerings co USING (course_offering_id)) m " +
        "LEFT JOIN course_grades cg USING (course_id)",
      // The subject page sorts a subject's courses as the API's lists do (each order then the
      // course ID), so each order reads a key range of its index.
      "CREATE INDEX mv_subject_courses_graded ON mv_subject_courses " +
        "(subject_code, graded, course_id)",
      "CREATE INDEX mv_subject_courses_graded_desc ON mv_subject_courses " +
        "(subject_code, graded DESC, course_id)",
      "CREATE INDEX mv_subject_courses_gpa ON mv_subject_courses (subject_code, gpa, course_id)",
      "CREATE INDEX mv_subject_courses_gpa_desc ON mv_subject_courses " +
        "(subject_code, gpa DESC, course_id)",
      "CREATE INDEX mv_subject_courses_average_graded ON mv_subject_courses " +
        "(subject_code, (coalesce(graded * 1.0 / grade_reports, 0)), course_id)",
      "CREATE INDEX mv_subject_courses_average_graded_desc ON mv_subject_courses " +
        "(subject_code, (coalesce(graded * 1.0 / grade_reports, 0)) DESC, course_id)",
    )
  }

  /** SQL counting the rows in only one of the queries [a] and [b], running each once. */
  private fun differences(a: String, b: String) =
    "WITH a AS MATERIALIZED ($a), b AS MATERIALIZED ($b) " +
      "SELECT (SELECT count(*) FROM (SELECT * FROM a EXCEPT SELECT * FROM b)) " +
      "+ (SELECT count(*) FROM (SELECT * FROM b EXCEPT SELECT * FROM a))"

  /**
   * Fails unless every view agrees with the canonical tables. Each view is compared both ways with
   * a recomputation, so a missing row fails as a wrong one does, and checked against what other
   * code computes from the same rows: [Aggregates]' totals for each course and instructor, and
   * bounds that hold between a course's terms and its instructors. Run after [write] and
   * [Aggregates.write], in the same transaction.
   */
  fun check(db: Connection) {
    val gradeSums = (GRADES.map { "coalesce(sum(g.${it}_count), 0)" } + REPORTS).joinToString(", ")
    val teachers =
      "(SELECT DISTINCT term_code, subject_code, course_number, section, instructor_id " +
        "FROM teachings WHERE instructor_id IS NOT NULL)"
    val checks =
      mapOf(
        "course terms that aren't a course offering's, or offerings without their term" to
          differences(
            "SELECT course_id, term_code FROM mv_course_terms",
            "SELECT course_id, term_code FROM course_offerings",
          ),
        "course terms whose counts differ from their grade rows" to
          differences(
            "SELECT course_id, term_code, $COUNT_LIST FROM mv_course_terms",
            "SELECT co.course_id, co.term_code, $gradeSums FROM course_offerings co " +
              "LEFT JOIN grades g USING (course_offering_id) GROUP BY 1, 2",
          ),
        "course terms whose provenance differs from their grade rows" to
          differences(
            "SELECT course_id, term_code, $PROVENANCE_RANGE_LIST FROM mv_course_terms",
            "SELECT co.course_id, co.term_code, $PROVENANCE_AGGREGATES FROM course_offerings co " +
              "LEFT JOIN grades g USING (course_offering_id) GROUP BY 1, 2",
          ),
        "courses whose counts differ from their terms'" to
          differences(
            "SELECT course_id, $COUNT_LIST FROM mv_course",
            "SELECT c.course_id, " +
              COUNTS.joinToString(", ") { "coalesce(sum(t.$it), 0)" } +
              " FROM courses c LEFT JOIN mv_course_terms t USING (course_id) GROUP BY 1",
          ),
        "courses whose terms' A to F total, grade reports or GPA differ from course_grades" to
          "SELECT count(*) FROM course_grades cg LEFT JOIN (SELECT course_id, " +
            "sum($GRADED) AS graded, sum(grade_reports) AS grade_reports, " +
            "sum(a_count) AS a_count, sum(ab_count) AS ab_count, sum(b_count) AS b_count, " +
            "sum(bc_count) AS bc_count, sum(c_count) AS c_count, sum(d_count) AS d_count, " +
            "sum(f_count) AS f_count FROM mv_course_terms GROUP BY course_id) t " +
            "USING (course_id) WHERE coalesce(t.graded, 0) != cg.graded " +
            "OR coalesce(t.grade_reports, 0) != cg.grade_reports " +
            "OR (cg.gpa IS NULL) != (coalesce(t.graded, 0) = 0) " +
            "OR abs((t.a_count * 4.0 + t.ab_count * 3.5 + t.b_count * 3.0 + t.bc_count * 2.5 " +
            "+ t.c_count * 2.0 + t.d_count * 1.0) / nullif(t.graded, 0) - cg.gpa) > 1e-9",
        "courses whose A to F total, grade reports or GPA differ from course_grades" to
          "SELECT count(*) FROM course_grades cg LEFT JOIN mv_course m USING (course_id) " +
            "WHERE m.course_id IS NULL OR ($GRADED) != cg.graded " +
            "OR m.grade_reports != cg.grade_reports OR (cg.gpa IS NULL) != (($GRADED) = 0) " +
            "OR abs($GPA - cg.gpa) > 1e-9",
        "course instructor terms whose counts differ from the grade rows they're credited with" to
          differences(
            "SELECT course_id, instructor_id, term_code, $COUNT_LIST FROM mv_course_instructor_terms",
            "SELECT co.course_id, t.instructor_id, co.term_code, $gradeSums " +
              "FROM course_offerings co JOIN grades g USING (course_offering_id) " +
              "JOIN $teachers t USING (term_code, subject_code, course_number, section) " +
              "GROUP BY 1, 2, 3",
          ),
        "course instructors whose counts or terms differ from their terms' rows" to
          differences(
            "SELECT course_id, instructor_id, $COUNT_LIST, first_term_code, last_term_code " +
              "FROM mv_course_instructors",
            "SELECT course_id, instructor_id, $VIEW_SUMS, min(term_code), max(term_code) " +
              "FROM mv_course_instructor_terms t GROUP BY 1, 2",
          ),
        // instructor_grades also credits the few grade rows without a course offering, which no
        // course has, so those are added to the courses' sums.
        "instructors whose courses' A to F total or grade reports differ from instructor_grades" to
          differences(
            "SELECT instructor_id, graded, grade_reports FROM instructor_grades " +
              "WHERE grade_reports > 0",
            "SELECT instructor_id, sum(graded), sum(grade_reports) FROM (" +
              "SELECT instructor_id, $GRADED AS graded, grade_reports FROM mv_course_instructors " +
              "UNION ALL SELECT t.instructor_id, sum(" +
              A_TO_F.joinToString(" + ") { "g.${it}_count" } +
              "), $REPORTS FROM grades g JOIN $teachers t " +
              "USING (term_code, subject_code, course_number, section) " +
              "WHERE g.course_offering_id IS NULL AND g.a_count IS NOT NULL GROUP BY 1) " +
              "GROUP BY 1 HAVING sum(grade_reports) > 0",
          ),
        "course instructor terms with more of a grade than their course that term" to
          "SELECT count(*) FROM mv_course_instructor_terms it JOIN mv_course_terms ct " +
            "USING (course_id, term_code) WHERE " +
            COUNTS.joinToString(" OR ") { "it.$it > ct.$it" },
        // Every graded row of a course's term credited to an instructor is counted by each of
        // them, so their sum is at least the term's.
        "course terms whose graded rows are all credited, with fewer A to F grades across " +
          "instructors" to
          "SELECT count(*) FROM mv_course_terms ct WHERE ($GRADED) > (SELECT " +
            "coalesce(sum(" +
            A_TO_F.joinToString(" + ") { "it.${it}_count" } +
            "), 0) FROM mv_course_instructor_terms it WHERE it.course_id = ct.course_id " +
            "AND it.term_code = ct.term_code) AND NOT EXISTS (SELECT 1 FROM course_offerings co " +
            "JOIN grades g USING (course_offering_id) WHERE co.course_id = ct.course_id " +
            "AND co.term_code = ct.term_code AND g.a_count IS NOT NULL AND NOT EXISTS (" +
            "SELECT 1 FROM teachings t WHERE t.term_code = g.term_code " +
            "AND t.subject_code = g.subject_code AND t.course_number = g.course_number " +
            "AND t.section = g.section AND t.instructor_id IS NOT NULL))",
        "instructor terms that aren't the terms they taught, with the counts of the grade rows " +
          "they're credited with" to
          differences(
            "SELECT instructor_id, term_code, $COUNT_LIST FROM mv_instructor_terms",
            "SELECT t.instructor_id, t.term_code, $gradeSums FROM $teachers t " +
              "LEFT JOIN grades g USING (term_code, subject_code, course_number, section) " +
              "GROUP BY 1, 2",
          ),
        "instructors whose counts or terms differ from their terms' rows" to
          differences(
            "SELECT instructor_id, $COUNT_LIST, first_term_code, last_term_code FROM mv_instructor",
            "SELECT i.instructor_id, " +
              COUNTS.joinToString(", ") { "coalesce(sum(t.$it), 0)" } +
              ", min(t.term_code), max(t.term_code) FROM instructors i " +
              "LEFT JOIN mv_instructor_terms t USING (instructor_id) GROUP BY 1",
          ),
        "instructors whose A to F total, grade reports or GPA differ from instructor_grades" to
          "SELECT count(*) FROM instructor_grades ig LEFT JOIN mv_instructor m " +
            "USING (instructor_id) WHERE m.instructor_id IS NULL OR ($GRADED) != ig.graded " +
            "OR m.grade_reports != ig.grade_reports OR (ig.gpa IS NULL) != (($GRADED) = 0) " +
            "OR abs($GPA - ig.gpa) > 1e-9",
        // Each course an instructor is credited in has mv_course_instructors' row; each other
        // course they taught a section of has 0 counts.
        "instructor courses that differ from mv_course_instructors and the courses they taught" to
          differences(
            "SELECT instructor_id, course_id, $COUNT_LIST, first_term_code, last_term_code " +
              "FROM mv_instructor_courses",
            "SELECT instructor_id, course_id, $VIEW_SUMS, min(first_term_code), " +
              "max(last_term_code) FROM (SELECT instructor_id, course_id, $COUNT_LIST, " +
              "first_term_code, last_term_code FROM mv_course_instructors UNION ALL " +
              "SELECT t.instructor_id, co.course_id, " +
              COUNTS.joinToString(", ") { "0" } +
              ", t.term_code, t.term_code FROM teachings t " +
              "JOIN offerings o USING (term_code, subject_code, course_number, offer) " +
              "JOIN course_offerings co USING (course_offering_id) " +
              "WHERE t.instructor_id IS NOT NULL) t GROUP BY 1, 2",
          ),
        "subject terms whose counts differ from their grade rows" to
          differences(
            "SELECT subject_code, term_code, $COUNT_LIST FROM mv_subject_terms",
            "SELECT subject_code, term_code, $gradeSums FROM grades g GROUP BY 1, 2",
          ),
        "subjects whose counts or terms differ from their terms' rows" to
          differences(
            "SELECT subject_code, $COUNT_LIST, first_term_code, last_term_code FROM mv_subject",
            "SELECT s.subject_code, " +
              COUNTS.joinToString(", ") { "coalesce(sum(t.$it), 0)" } +
              ", min(t.term_code), max(t.term_code) FROM subjects s " +
              "LEFT JOIN mv_subject_terms t USING (subject_code) GROUP BY 1",
          ),
        "subjects whose A to F total, grade reports or GPA differ from subject_grades" to
          "SELECT count(*) FROM subject_grades sg LEFT JOIN mv_subject m USING (subject_code) " +
            "WHERE m.subject_code IS NULL OR ($GRADED) != sg.graded " +
            "OR m.grade_reports != sg.grade_reports OR (sg.gpa IS NULL) != (($GRADED) = 0) " +
            "OR abs($GPA - sg.gpa) > 1e-9",
        "subject courses that aren't a listing's course, or listings' courses without a row" to
          differences(
            "SELECT subject_code, course_id FROM mv_subject_courses",
            "SELECT DISTINCT o.subject_code, co.course_id FROM course_offerings co " +
              "JOIN offerings o USING (course_offering_id)",
          ),
        "subject courses whose totals differ from the course's" to
          "SELECT count(*) FROM mv_subject_courses sc JOIN mv_course m USING (course_id) " +
            "WHERE sc.graded != ($GRADED) OR sc.grade_reports != m.grade_reports " +
            "OR (sc.gpa IS NULL) != (($GRADED) = 0) OR abs($GPA - sc.gpa) > 1e-9",
        "course instructors whose name differs from instructors" to
          "SELECT count(*) FROM mv_course_instructors m LEFT JOIN instructors i " +
            "USING (instructor_id) WHERE i.instructor_id IS NULL " +
            "OR m.display_name != coalesce(i.name, '')",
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
