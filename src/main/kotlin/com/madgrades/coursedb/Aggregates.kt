package com.madgrades.coursedb

import java.sql.Connection

/**
 * Grade totals for the explore pages: one row for every course, subject and instructor, from grade
 * rows with counts (redacted rows have none). One with no such rows has 0, 0 and NULL.
 *
 * - `graded` is how many A to F grades were given, the grades that count toward a GPA.
 * - `grade_reports` is how many sections' grade reports had counts, so `graded / grade_reports` is
 *   the average class size. A cross-listed section has a grade row for each listing, each with that
 *   listing's students, and is one report however many listings it has.
 * - `gpa` is the average of those grades on UW's 4-point scale, or NULL without any.
 *
 * A row for everything, and an index for each way the explore pages sort, let the API page a sorted
 * list by scanning an index from these tables alone, however deep the page, and count it from one
 * table.
 */
object Aggregates {
  private const val GRADED = "a_count + ab_count + b_count + bc_count + c_count + d_count + f_count"
  private const val POINTS =
    "a_count * 4.0 + ab_count * 3.5 + b_count * 3.0 + bc_count * 2.5 + c_count * 2.0 + d_count * 1.0"
  /**
   * A grade row `g`'s section: its offering (or, for the few rows not linked to one, its listing),
   * its section, and the report's extra section number and occurrence. A cross-listed section's
   * rows share it, so counting distinct sections counts it as one grade report. The materialized
   * views count reports the same way.
   */
  internal const val SECTION =
    "coalesce(g.course_offering_id, g.term_code || ' ' || g.subject_code || ' ' || g.course_number)" +
      " || ' ' || g.section || ' ' || coalesce(g.section_extra, '') || ' ' || " +
      "coalesce(g.occurrence, '')"
  private const val TOTALS =
    "SUM($GRADED) AS graded, COUNT(DISTINCT $SECTION) AS grade_reports, " +
      "SUM($POINTS) / NULLIF(SUM($GRADED), 0) AS gpa"

  /**
   * The sort keys the API orders by, by name, as it writes them: its `average_graded` order is the
   * exact quotient, 0 without grade reports. An index only serves an `ORDER BY` with the same
   * expression.
   */
  private val SORTS =
    listOf(
      "graded" to "graded",
      "gpa" to "gpa",
      "average_graded" to "(coalesce(graded * 1.0 / grade_reports, 0))",
    )

  /** A totals table: its name and key, the table of what it totals, and those with grade rows. */
  private class Table(val name: String, val key: String, val resources: String, val totals: String)

  private val TABLES =
    listOf(
      Table(
        "course_grades",
        "course_id",
        "courses",
        "SELECT o.course_id, $TOTALS FROM grades g " +
          "JOIN course_offerings o USING (course_offering_id) WHERE g.a_count IS NOT NULL " +
          "GROUP BY o.course_id",
      ),
      Table(
        "subject_grades",
        "subject_code",
        "subjects",
        "SELECT subject_code, $TOTALS FROM grades g WHERE a_count IS NOT NULL GROUP BY subject_code",
      ),
      // An instructor is credited with a grade row when they teach any section of its listing with
      // its section number, once however many such sections they teach.
      Table(
        "instructor_grades",
        "instructor_id",
        "instructors",
        "SELECT t.instructor_id, $TOTALS FROM grades g " +
          "JOIN (SELECT DISTINCT term_code, subject_code, course_number, section, instructor_id " +
          "FROM teachings) t USING (term_code, subject_code, course_number, section) " +
          "WHERE g.a_count IS NOT NULL GROUP BY t.instructor_id",
      ),
    )

  fun write(db: Connection) {
    db.createStatement().use { s ->
      // The API joins each totals row to its subject or instructor by key; a unique key lets SQLite
      // skip that join when a query reads only the totals. course-data's keys are unique already.
      s.execute("CREATE UNIQUE INDEX subjects_key ON subjects (subject_code)")
      s.execute("CREATE UNIQUE INDEX instructors_key ON instructors (instructor_id)")
      for (t in TABLES) {
        s.execute(
          "CREATE TABLE ${t.name} (${t.key} TEXT NOT NULL PRIMARY KEY, " +
            "graded INTEGER NOT NULL, grade_reports INTEGER NOT NULL, gpa REAL)"
        )
        s.execute(
          "INSERT INTO ${t.name} SELECT r.${t.key}, coalesce(t.graded, 0), " +
            "coalesce(t.grade_reports, 0), t.gpa FROM ${t.resources} r " +
            "LEFT JOIN (${t.totals}) t USING (${t.key})"
        )
        // Each index ends with the key, the API's tie-break, and the other totals, so a page and
        // its filters read only the index.
        val columns = listOf(t.key, "graded", "grade_reports", "gpa")
        for ((name, sort) in SORTS) {
          val rest = columns.filter { it != sort }.joinToString(", ")
          s.execute("CREATE INDEX ${t.name}_${name} ON ${t.name} ($sort, $rest)")
          s.execute("CREATE INDEX ${t.name}_${name}_desc ON ${t.name} ($sort DESC, $rest)")
        }
      }
    }
  }
}
