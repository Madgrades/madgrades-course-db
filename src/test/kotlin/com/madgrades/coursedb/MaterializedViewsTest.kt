package com.madgrades.coursedb

import com.google.common.truth.Truth.assertThat
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class MaterializedViewsTest {
  @TempDir lateinit var dir: Path
  private lateinit var output: Path

  @BeforeEach
  fun build() {
    val input =
      CourseDataDb(dir.resolve("course-data.sqlite"))
        .offerings(
          "1222,266,300,1,Programming II,266-300,",
          "1224,266,300,1,Programming II,266-300,",
          "1232,266,300,1,Programming II,266-300,",
          "1222,560,302,1,Redacted,560-302,",
        )
        .subjects("266,COMP SCI,Computer Sciences,", "560,MATH,Mathematics,")
        .instructors("1,ONE", "2,TWO", "3,")
        .sections(
          "1222,266,300,1,A1,LEC,001",
          "1222,266,300,1,A1,LAB,001",
          "1222,266,300,1,A1,LEC,002",
          "1224,266,300,1,A1,LEC,001",
          "1222,560,302,1,A1,LEC,001",
        )
        .teachings(
          "1222,266,300,1,A1,LEC,001,1",
          "1222,266,300,1,A1,LAB,001,1",
          "1222,266,300,1,A1,LAB,001,2",
          "1222,266,300,1,A1,LEC,002,2",
          "1224,266,300,1,A1,LEC,001,1",
          "1222,560,302,1,A1,LEC,001,3",
        )
        .grades(
          // 1222 001: 2 A and 2 B. 002: 1 AB and 1 F. 1224 001: 3 C and 2 S. 1232: offered, no
          // grades.
          "1222,266,300,001,2,0,2,0,0,0,0",
          "1222,266,300,002,0,1,0,0,0,0,1",
          "1224,266,300,001,0,0,0,0,3,0,0,2,0,0,0,0,0,0,0,0",
          "1222,560,302,001,,,,,,,",
        )
    output = dir.resolve("madgrades.sqlite")
    Build.run(input.path, output, emptyList(), emptyList())
  }

  private fun query(sql: String) = CourseDataDb.open(output).use { rows(it, sql) }

  private fun course(number: String) =
    query("SELECT course_id FROM courses WHERE course_number = '$number'").single().single()

  @Test
  fun `writes the schema version`() {
    assertThat(query("SELECT version FROM mv_schema"))
      .containsExactly(listOf(MaterializedViews.SCHEMA_VERSION.toString()))
  }

  @Test
  fun `totals each course, with zeros for one without grades`() {
    assertThat(
        query(
          "SELECT c.course_number, a_count, ab_count, b_count, bc_count, c_count, d_count, " +
            "f_count, s_count, grade_reports FROM mv_course " +
            "JOIN courses c USING (course_id) ORDER BY 1"
        )
      )
      .containsExactly(
        listOf("300", "2", "1", "2", "0", "3", "0", "1", "2", "3"),
        // Its one grade row is redacted: no grade reports.
        listOf("302", "0", "0", "0", "0", "0", "0", "0", "0", "0"),
      )
      .inOrder()
  }

  @Test
  fun `lists every term a course was offered in, graded or not`() {
    assertThat(
        query(
          "SELECT term_code, a_count, ab_count, b_count, c_count, f_count, s_count, " +
            "grade_reports FROM mv_course_terms " +
            "WHERE course_id = '${course("300")}' ORDER BY term_code"
        )
      )
      .containsExactly(
        listOf("1222", "2", "1", "2", "0", "1", "0", "2"),
        listOf("1224", "0", "0", "0", "3", "0", "2", "1"),
        listOf("1232", "0", "0", "0", "0", "0", "0", "0"),
      )
      .inOrder()
  }

  @Test
  fun `credits each instructor of a section number once, by term`() {
    assertThat(
        query(
          "SELECT instructor_id, term_code, a_count, ab_count, b_count, c_count, f_count, " +
            "s_count, grade_reports FROM mv_course_instructor_terms " +
            "WHERE course_id = '${course("300")}' ORDER BY 1, 2"
        )
      )
      .containsExactly(
        listOf("1", "1222", "2", "0", "2", "0", "0", "0", "1"),
        listOf("1", "1224", "0", "0", "0", "3", "0", "2", "1"),
        listOf("2", "1222", "2", "1", "2", "0", "1", "0", "2"),
      )
      .inOrder()
  }

  @Test
  fun `lists each course's instructors with their totals and terms`() {
    assertThat(
        query(
          "SELECT c.course_number, instructor_id, display_name, a_count, c_count, " +
            "grade_reports, first_term_code, last_term_code FROM mv_course_instructors JOIN courses c USING (course_id) " +
            "ORDER BY 1, 2"
        )
      )
      .containsExactly(
        listOf("300", "1", "ONE", "2", "3", "2", "1222", "1224"),
        listOf("300", "2", "TWO", "2", "0", "2", "1222", "1222"),
        // Credited with a redacted row: listed, with no grades.
        listOf("302", "3", "", "0", "0", "0", "1222", "1222"),
      )
      .inOrder()
  }

  @Test
  fun `reads a selection by its key`() {
    for (sql in
      listOf(
        "SELECT * FROM mv_course WHERE course_id = 'x'",
        "SELECT * FROM mv_course_terms WHERE course_id = 'x'",
        "SELECT * FROM mv_course_instructors WHERE course_id = 'x'",
        "SELECT * FROM mv_course_instructor_terms WHERE course_id = 'x' AND instructor_id = 'y'",
        "SELECT instructor_id FROM mv_course_instructor_terms " +
          "WHERE course_id = 'x' AND term_code = 1",
      )) {
      val plan = query("EXPLAIN QUERY PLAN $sql").joinToString("\n") { it.last().orEmpty() }
      assertThat(plan).containsMatch("USING (PRIMARY KEY|COVERING INDEX)")
      assertThat(plan).doesNotContain("SCAN")
    }
  }

  @Test
  fun `counts a cross-listed section as one grade report, as the totals do`() {
    val input =
      CourseDataDb(dir.resolve("cross-listed.sqlite"))
        .offerings(
          "1222,266,577,1,Algorithms,266-577,offer_numbers",
          "1222,600,577,1,Algorithms,266-577,offer_numbers",
        )
        .subjects("266,COMP SCI,Computer Sciences,", "600,MATH,Mathematics,")
        .instructors("1,ONE")
        .sections("1222,266,577,1,A1,LEC,001", "1222,600,577,1,A1,LEC,001")
        .teachings("1222,266,577,1,A1,LEC,001,1", "1222,600,577,1,A1,LEC,001,1")
        // Section 001's students are split between the two listings.
        .grades("1222,266,577,001,3,0,0,0,0,0,0,,1", "1222,600,577,001,1,0,0,0,0,0,0,,1")
    val built = dir.resolve("cross-listed-madgrades.sqlite")
    // The build fails if the views and the totals disagree.
    Build.run(input.path, built, emptyList(), emptyList())
    CourseDataDb.open(built).use {
      assertThat(
          rows(
            it,
            "SELECT m.a_count, m.grade_reports, cg.grade_reports, t.grade_reports, " +
              "i.grade_reports, ig.grade_reports FROM mv_course m " +
              "JOIN course_grades cg USING (course_id) JOIN mv_course_terms t USING (course_id) " +
              "JOIN mv_course_instructors i USING (course_id) " +
              "JOIN instructor_grades ig USING (instructor_id)",
          )
        )
        .containsExactly(listOf("4", "1", "1", "1", "1", "1"))
    }
  }

  @Test
  fun `fails when a view disagrees with the canonical tables`() {
    CourseDataDb.open(output).use { db ->
      db.execute(
        "UPDATE mv_course_terms SET a_count = a_count + 1 WHERE term_code = 1224",
        "UPDATE mv_course_instructors SET last_term_code = 1232 WHERE instructor_id = '2'",
      )
      val error = assertThrows(IllegalStateException::class.java) { MaterializedViews.check(db) }
      assertThat(error).hasMessageThat().contains("course terms whose counts differ")
      assertThat(error).hasMessageThat().contains("course instructors whose counts or terms differ")
      assertThat(error).hasMessageThat().doesNotContain("instructor terms")
    }
  }

  @Test
  fun `fails when a view is missing rows`() {
    CourseDataDb.open(output).use { db ->
      db.execute(
        "DELETE FROM mv_course_instructor_terms WHERE instructor_id = '1'",
        "DELETE FROM mv_course_instructors WHERE instructor_id = '1'",
        "DELETE FROM mv_course_terms WHERE term_code = 1232",
      )
      val error = assertThrows(IllegalStateException::class.java) { MaterializedViews.check(db) }
      assertThat(error)
        .hasMessageThat()
        .contains("course instructor terms whose counts differ from the grade rows")
      assertThat(error).hasMessageThat().contains("differ from instructor_grades")
      assertThat(error).hasMessageThat().contains("offerings without their term")
    }
  }
}
