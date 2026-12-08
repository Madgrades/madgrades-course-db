package com.madgrades.coursedb

import java.sql.Connection

/**
 * Grade totals for the explore pages: one row per course, subject and instructor, from grade rows
 * with counts (redacted rows have none).
 *
 * - `graded` is how many A to F grades were given, the grades that count toward a GPA.
 * - `grade_reports` is how many sections' grade reports had counts, so `graded / grade_reports` is
 *   the average class size. A cross-listed section has a grade row for each listing, each with that
 *   listing's students, and is one report however many listings it has.
 * - `gpa` is the average of those grades on UW's 4-point scale, or NULL without any.
 */
object Aggregates {
  private const val GRADED = "a_count + ab_count + b_count + bc_count + c_count + d_count + f_count"
  private const val POINTS =
    "a_count * 4.0 + ab_count * 3.5 + b_count * 3.0 + bc_count * 2.5 + c_count * 2.0 + d_count * 1.0"
  /**
   * A grade row's section: its offering (or, for the few rows not linked to one, its listing), its
   * section, and the report's extra section number and occurrence. A cross-listed section's rows
   * share it.
   */
  private const val SECTION =
    "coalesce(g.course_offering_id, g.term_code || ' ' || g.subject_code || ' ' || g.course_number)" +
      " || ' ' || g.section || ' ' || coalesce(g.section_extra, '') || ' ' || " +
      "coalesce(g.occurrence, '')"
  private const val TOTALS =
    "SUM($GRADED) AS graded, COUNT(DISTINCT $SECTION) AS grade_reports, " +
      "SUM($POINTS) / NULLIF(SUM($GRADED), 0) AS gpa"

  fun write(db: Connection) {
    db.createStatement().use { s ->
      s.execute(
        "CREATE TABLE course_grades AS SELECT o.course_id, $TOTALS FROM grades g " +
          "JOIN course_offerings o USING (course_offering_id) WHERE g.a_count IS NOT NULL " +
          "GROUP BY o.course_id"
      )
      s.execute(
        "CREATE TABLE subject_grades AS SELECT subject_code, $TOTALS FROM grades g " +
          "WHERE a_count IS NOT NULL GROUP BY subject_code"
      )
      // An instructor is credited with a grade row when they teach any section of its listing with
      // its section number, once however many such sections they teach.
      s.execute(
        "CREATE TABLE instructor_grades AS SELECT t.instructor_id, $TOTALS FROM grades g " +
          "JOIN (SELECT DISTINCT term_code, subject_code, course_number, section, instructor_id " +
          "FROM teachings) t USING (term_code, subject_code, course_number, section) " +
          "WHERE g.a_count IS NOT NULL GROUP BY t.instructor_id"
      )
      for (table in
        listOf(
          "course_grades" to "course_id",
          "subject_grades" to "subject_code",
          "instructor_grades" to "instructor_id",
        )) {
        s.execute("CREATE UNIQUE INDEX ${table.first}_key ON ${table.first} (${table.second})")
        s.execute("CREATE INDEX ${table.first}_gpa ON ${table.first} (gpa)")
        s.execute("CREATE INDEX ${table.first}_graded ON ${table.first} (graded)")
      }
    }
  }
}
