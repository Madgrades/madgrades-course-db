package com.madgrades.coursedb

import com.google.common.truth.Truth.assertThat
import java.nio.file.Path
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class AggregatesTest {
  @TempDir lateinit var dir: Path
  private lateinit var output: Path

  @BeforeEach
  fun build() {
    val input =
      CourseDataDb(dir.resolve("course-data.sqlite"))
        .offerings(
          "1222,266,300,1,Programming II,266-300,",
          "1222,560,301,1,Pass Fail,560-301,",
          "1222,560,302,1,Redacted,560-302,",
        )
        .subjects("266,COMP SCI,Computer Sciences,", "560,MATH,Mathematics,", "999,NONE,None,")
        .instructors("1,ONE", "2,TWO", "3,THREE")
        .sections(
          "1222,266,300,1,A1,LEC,001",
          "1222,266,300,1,A1,LAB,001",
          "1222,266,300,1,A1,LEC,002",
        )
        .teachings(
          "1222,266,300,1,A1,LEC,001,1",
          "1222,266,300,1,A1,LAB,001,1",
          "1222,266,300,1,A1,LAB,001,2",
          "1222,266,300,1,A1,LEC,002,2",
        )
        .grades(
          // 001: 2 A and 2 B, a 3.5. 002: 1 AB and 1 F, a 1.75. 003: redacted.
          "1222,266,300,001,2,0,2,0,0,0,0",
          "1222,266,300,002,0,1,0,0,0,0,1",
          "1222,266,300,003,,,,,,,",
          "1222,560,301,001,0,0,0,0,0,0,0",
          "1222,560,302,001,,,,,,,",
        )
    output = dir.resolve("madgrades.sqlite")
    Build.run(input.path, output, emptyList(), emptyList(), codesFor(input.path))
  }

  private fun query(sql: String) = CourseDataDb.open(output).use { rows(it, sql) }

  @Test
  fun `totals each course's grade rows with counts`() {
    assertThat(
        query(
          "SELECT graded, grade_reports, ROUND(gpa, 3) FROM course_grades ORDER BY graded DESC, grade_reports DESC"
        )
      )
      .containsExactly(listOf("6", "2", "2.917"), listOf("0", "1", null), listOf("0", "0", null))
      .inOrder()
  }

  @Test
  fun `counts a cross-listed section as one grade report`() {
    val input =
      CourseDataDb(dir.resolve("cross-listed.sqlite"))
        .offerings(
          "1222,266,577,1,Algorithms,266-577,offer_numbers",
          "1222,600,577,1,Algorithms,266-577,offer_numbers",
        )
        .subjects("266,COMP SCI,Computer Sciences,", "600,MATH,Mathematics,")
        .grades(
          // Section 001's students are split between the two listings; 001 and 301 are two reports.
          "1222,266,577,001,3,0,0,0,0,0,0,,1",
          "1222,600,577,001,1,0,0,0,0,0,0,,1",
          "1222,266,577,001,2,0,0,0,0,0,0,301,1",
        )
    val built = dir.resolve("cross-listed-madgrades.sqlite")
    Build.run(input.path, built, emptyList(), emptyList(), codesFor(input.path))
    CourseDataDb.open(built).use {
      assertThat(rows(it, "SELECT graded, grade_reports FROM course_grades"))
        .containsExactly(listOf("6", "2"))
      assertThat(
          rows(it, "SELECT subject_code, grade_reports FROM subject_grades ORDER BY subject_code")
        )
        .containsExactly(listOf("266", "2"), listOf("600", "1"))
        .inOrder()
    }
  }

  @Test
  fun `totals each subject's grade rows`() {
    assertThat(query("SELECT subject_code, graded FROM subject_grades ORDER BY subject_code"))
      .containsExactly(listOf("266", "6"), listOf("560", "0"), listOf("999", "0"))
      .inOrder()
  }

  @Test
  fun `credits each instructor of a section number once`() {
    // Instructor 1 teaches LEC 001 and LAB 001, so 001's grades count once for them.
    assertThat(
        query(
          "SELECT instructor_id, graded, grade_reports, ROUND(gpa, 3) FROM instructor_grades ORDER BY instructor_id"
        )
      )
      .containsExactly(
        listOf("1", "4", "1", "3.5"),
        listOf("2", "6", "2", "2.917"),
        listOf("3", "0", "0", null),
      )
      .inOrder()
  }

  @Test
  fun `pages each sort from an index`() {
    // The API's order for graded, gpa and average_graded, each way, ties by key.
    for (sort in
      listOf("graded", "gpa", "coalesce(graded * 1.0 / grade_reports, 0)")) for (direction in
      listOf("", " DESC")) {
      val plan =
        query(
          "EXPLAIN QUERY PLAN SELECT course_id FROM course_grades " +
            "ORDER BY $sort$direction NULLS LAST, course_id LIMIT 10 OFFSET 1"
        )
      assertThat(plan.joinToString { it.last().orEmpty() }).contains("USING COVERING INDEX")
      assertThat(plan.joinToString { it.last().orEmpty() }).doesNotContain("TEMP B-TREE")
    }
  }
}
