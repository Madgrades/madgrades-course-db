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
          // Two topics numbered alike, each with a section 001, the second cross-listed.
          "1224,560,302,1,Topic A,560-302,",
          "1224,560,302,2,Topic B,266-302,",
          "1224,266,302,1,Topic B,266-302,",
        )
        .subjects("266,COMP SCI,Computer Sciences,", "560,MATH,Mathematics,")
        .instructors("1,ONE", "2,TWO", "3,", "4,FOUR", "5,FIVE")
        .sections(
          "1222,266,300,1,A1,LEC,001",
          "1222,266,300,1,A1,LAB,001",
          "1222,266,300,1,A1,LEC,002",
          "1224,266,300,1,A1,LEC,001",
          "1222,560,302,1,A1,LEC,001",
          "1232,266,300,1,A1,LEC,001",
          "1224,560,302,1,A1,LEC,001",
          "1224,560,302,2,A1,LEC,001",
        )
        .teachings(
          "1222,266,300,1,A1,LEC,001,1",
          "1222,266,300,1,A1,LAB,001,1",
          "1222,266,300,1,A1,LAB,001,2",
          "1222,266,300,1,A1,LEC,002,2",
          "1224,266,300,1,A1,LEC,001,1",
          "1222,560,302,1,A1,LEC,001,3",
          "1224,560,302,1,A1,LEC,001,3",
          // Taught, but no grades yet.
          "1232,266,300,1,A1,LEC,001,4",
        )
        .grades(
          // 1222 001: 2 A and 2 B. 002: 1 AB and 1 F. 1224 001: 3 C and 2 S. 1232: offered, no
          // grades.
          "1222,266,300,001,2,0,2,0,0,0,0",
          "1222,266,300,002,0,1,0,0,0,0,1",
          "1224,266,300,001,0,0,0,0,3,0,0,2,0,0,0,0,0,0,0,0",
          "1222,560,302,001,,,,,,,",
          // Without a course offering, as section 001 could be either topic's: instructor 3's, but
          // no course's.
          "1224,560,302,001,1,0,0,0,0,0,0",
        )
    output = dir.resolve("madgrades.sqlite")
    Build.run(input.path, output, emptyList(), emptyList(), codesFor(input.path))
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
  fun `totals each instructor, with no terms for one who never taught`() {
    assertThat(
        query(
          "SELECT instructor_id, a_count, ab_count, b_count, c_count, f_count, s_count, " +
            "grade_reports, first_term_code, last_term_code FROM mv_instructor ORDER BY 1"
        )
      )
      .containsExactly(
        listOf("1", "2", "0", "2", "3", "0", "2", "2", "1222", "1224"),
        listOf("2", "2", "1", "2", "0", "1", "0", "2", "1222", "1222"),
        listOf("3", "1", "0", "0", "0", "0", "0", "1", "1222", "1224"),
        listOf("4", "0", "0", "0", "0", "0", "0", "0", "1232", "1232"),
        listOf("5", "0", "0", "0", "0", "0", "0", "0", null, null),
      )
      .inOrder()
  }

  @Test
  fun `lists every term each instructor taught, graded or not`() {
    assertThat(
        query(
          "SELECT instructor_id, term_code, a_count, ab_count, b_count, c_count, f_count, " +
            "s_count, grade_reports FROM mv_instructor_terms ORDER BY 1, 2"
        )
      )
      .containsExactly(
        listOf("1", "1222", "2", "0", "2", "0", "0", "0", "1"),
        listOf("1", "1224", "0", "0", "0", "3", "0", "2", "1"),
        listOf("2", "1222", "2", "1", "2", "0", "1", "0", "2"),
        listOf("3", "1222", "0", "0", "0", "0", "0", "0", "0"),
        listOf("3", "1224", "1", "0", "0", "0", "0", "0", "1"),
        listOf("4", "1232", "0", "0", "0", "0", "0", "0", "0"),
      )
      .inOrder()
  }

  @Test
  fun `lists every course each instructor taught, with their totals and terms`() {
    assertThat(
        query(
          "SELECT instructor_id, c.course_number, a_count, c_count, f_count, grade_reports, " +
            "first_term_code, last_term_code FROM mv_instructor_courses " +
            "JOIN courses c USING (course_id) ORDER BY 1, 2"
        )
      )
      .containsExactly(
        listOf("1", "300", "2", "3", "0", "2", "1222", "1224"),
        listOf("2", "300", "2", "0", "1", "2", "1222", "1222"),
        listOf("3", "302", "0", "0", "0", "0", "1222", "1224"),
        listOf("4", "300", "0", "0", "0", "0", "1232", "1232"),
      )
      .inOrder()
  }

  @Test
  fun `totals each subject from the grade rows listed under it`() {
    assertThat(
        query(
          "SELECT subject_code, a_count, ab_count, c_count, f_count, s_count, grade_reports, " +
            "first_term_code, last_term_code FROM mv_subject ORDER BY 1"
        )
      )
      .containsExactly(
        listOf("266", "2", "1", "3", "1", "2", "3", "1222", "1224"),
        // A redacted row, and a row without a course offering.
        listOf("560", "1", "0", "0", "0", "0", "1", "1222", "1224"),
      )
      .inOrder()
    assertThat(
        query(
          "SELECT subject_code, term_code, a_count, c_count, grade_reports FROM mv_subject_terms " +
            "ORDER BY 1, 2"
        )
      )
      .containsExactly(
        listOf("266", "1222", "2", "0", "2"),
        listOf("266", "1224", "0", "3", "1"),
        listOf("560", "1222", "0", "0", "0"),
        listOf("560", "1224", "1", "0", "1"),
      )
      .inOrder()
  }

  @Test
  fun `lists each subject's courses with the course's own totals`() {
    assertThat(
        query(
          "SELECT subject_code, c.course_number, graded, grade_reports, round(gpa, 4) " +
            "FROM mv_subject_courses JOIN courses c USING (course_id) ORDER BY 1"
        )
      )
      .containsExactly(
        listOf("266", "300", "9", "3", "2.6111"),
        listOf("266", "302", "0", "0", null),
        listOf("560", "302", "0", "0", null),
      )
      .inOrder()
  }

  @Test
  fun `reads a subject's courses in each order from an index`() {
    for (order in
      listOf(
        "graded",
        "graded DESC",
        "gpa",
        "gpa DESC",
        "coalesce(graded * 1.0 / grade_reports, 0)",
        "coalesce(graded * 1.0 / grade_reports, 0) DESC",
      )) {
      val plan =
        query(
            "EXPLAIN QUERY PLAN SELECT course_id FROM mv_subject_courses " +
              "WHERE subject_code = 'x' ORDER BY $order, course_id LIMIT 15"
          )
          .joinToString("\n") { it.last().orEmpty() }
      assertThat(plan).contains("USING COVERING INDEX mv_subject_courses_")
      assertThat(plan).doesNotContain("TEMP B-TREE")
    }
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
        "SELECT * FROM mv_instructor WHERE instructor_id = 'y'",
        "SELECT * FROM mv_instructor_terms WHERE instructor_id = 'y'",
        "SELECT * FROM mv_instructor_courses WHERE instructor_id = 'y'",
        "SELECT * FROM mv_subject WHERE subject_code = 'z'",
        "SELECT * FROM mv_subject_terms WHERE subject_code = 'z'",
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
    Build.run(input.path, built, emptyList(), emptyList(), codesFor(input.path))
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
        "UPDATE mv_instructor_courses SET f_count = 0 WHERE instructor_id = '2'",
        "UPDATE mv_subject_terms SET c_count = 4 WHERE term_code = 1224 AND subject_code = '266'",
      )
      val error = assertThrows(IllegalStateException::class.java) { MaterializedViews.check(db) }
      assertThat(error).hasMessageThat().containsMatch("(?m)^course terms whose counts differ")
      assertThat(error)
        .hasMessageThat()
        .containsMatch("(?m)^course instructors whose counts or terms differ")
      assertThat(error).hasMessageThat().containsMatch("(?m)^instructor courses that differ")
      assertThat(error).hasMessageThat().doesNotContainMatch("(?m)^instructor terms")
      assertThat(error).hasMessageThat().containsMatch("(?m)^subject terms whose counts differ")
    }
  }

  private fun failures(vararg statements: String): String =
    CourseDataDb.open(output).use { db ->
      db.execute(*statements)
      assertThrows(IllegalStateException::class.java) { MaterializedViews.check(db) }.message!!
    }

  @Test
  fun `fails when a course view is missing rows`() {
    val message =
      failures(
        "DELETE FROM mv_course_instructor_terms WHERE instructor_id = '1'",
        "DELETE FROM mv_course_instructors WHERE instructor_id = '1'",
        "DELETE FROM mv_course_terms WHERE term_code = 1232",
      )
    assertThat(message)
      .containsMatch("(?m)^course instructor terms whose counts differ from the grade rows")
    assertThat(message).containsMatch("(?m)^instructors whose courses' A to F total")
    assertThat(message).containsMatch("(?m)^course terms that aren't a course offering's")
    assertThat(message).doesNotContainMatch("(?m)^instructor terms")
  }

  @Test
  fun `fails when mv_instructor_terms is missing a taught term`() {
    val message = failures("DELETE FROM mv_instructor_terms WHERE instructor_id = '4'")
    assertThat(message).containsMatch("(?m)^instructor terms that aren't the terms they taught")
    assertThat(message).containsMatch("(?m)^instructors whose counts or terms differ")
  }

  @Test
  fun `fails when mv_instructor_terms is missing a graded term`() {
    val message = failures("DELETE FROM mv_instructor_terms WHERE instructor_id = '3'")
    assertThat(message).containsMatch("(?m)^instructor terms that aren't the terms they taught")
  }

  @Test
  fun `fails when mv_instructor is missing a row`() {
    val message = failures("DELETE FROM mv_instructor WHERE instructor_id = '1'")
    assertThat(message).containsMatch("(?m)^instructors whose counts or terms differ")
    assertThat(message)
      .containsMatch(
        "(?m)^instructors whose A to F total, grade reports or GPA differ from instructor_grades"
      )
  }

  @Test
  fun `fails when mv_instructor is missing a row without grades`() {
    val message = failures("DELETE FROM mv_instructor WHERE instructor_id = '5'")
    assertThat(message).containsMatch("(?m)^instructors whose counts or terms differ")
  }

  @Test
  fun `fails when mv_instructor_courses is missing a credited course`() {
    val message = failures("DELETE FROM mv_instructor_courses WHERE instructor_id = '1'")
    assertThat(message).containsMatch("(?m)^instructor courses that differ")
  }

  @Test
  fun `fails when mv_instructor_courses is missing a taught course`() {
    val message = failures("DELETE FROM mv_instructor_courses WHERE instructor_id = '4'")
    assertThat(message).containsMatch("(?m)^instructor courses that differ")
  }

  @Test
  fun `fails when mv_subject_terms is missing a row`() {
    val message = failures("DELETE FROM mv_subject_terms WHERE subject_code = '266'")
    assertThat(message).containsMatch("(?m)^subject terms whose counts differ")
    assertThat(message).containsMatch("(?m)^subjects whose counts or terms differ")
  }

  @Test
  fun `fails when mv_subject is missing a row`() {
    val message = failures("DELETE FROM mv_subject WHERE subject_code = '266'")
    assertThat(message).containsMatch("(?m)^subjects whose counts or terms differ")
    assertThat(message)
      .containsMatch("(?m)^subjects whose A to F total, grade reports or GPA differ")
  }

  @Test
  fun `fails when mv_subject_courses is missing a row`() {
    val message = failures("DELETE FROM mv_subject_courses WHERE subject_code = '560'")
    assertThat(message).containsMatch("(?m)^subject courses that aren't a listing's course")
  }
}
