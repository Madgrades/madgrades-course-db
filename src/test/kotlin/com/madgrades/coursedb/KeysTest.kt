package com.madgrades.coursedb

import com.google.common.truth.Truth.assertThat
import java.nio.file.Path
import java.sql.DriverManager
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir

class KeysTest {
  @TempDir lateinit var dir: Path

  private fun input() =
    CourseDataDb(dir.resolve("course-data.sqlite"))
      .offerings("1222,266,300,1,Programming II,266-300,")
      .subjects("266,COMP SCI,Computer Sciences,")
      .instructors("1,ONE")
      .sections("1222,266,300,1,A1,LEC,001")

  private fun build(input: CourseDataDb) =
    Build.run(
      input.path,
      dir.resolve("madgrades.sqlite"),
      emptyList(),
      emptyList(),
      codesFor(input.path),
    )

  @Test
  fun `keys every section, meeting and teaching to the row it belongs to`() {
    val input = input().teachings("1222,266,300,1,A1,LEC,001,1")
    build(input)

    assertThat(
        CourseDataDb.open(dir.resolve("madgrades.sqlite")).use {
          rows(
            it,
            "SELECT o.title, s.section, t.instructor_id FROM teachings t " +
              "JOIN sections s USING (section_id) JOIN offerings o USING (offering_id)",
          )
        }
      )
      .containsExactly(listOf("Programming II", "001", "1"))
  }

  @Test
  fun `a teaching by an instructor who isn't there fails the build`() {
    val input = input().teachings("1222,266,300,1,A1,LEC,001,2")
    val e = assertThrows<Exception> { build(input) }
    assertThat(e).hasMessageThat().contains("FOREIGN KEY constraint failed")
  }

  @Test
  fun `check lists each row whose foreign key names nothing`() {
    DriverManager.getConnection("jdbc:sqlite:${dir.resolve("broken.sqlite")}").use { db ->
      db.execute(
        "CREATE TABLE courses (course_id TEXT PRIMARY KEY)",
        "CREATE TABLE course_offerings (course_offering_id TEXT PRIMARY KEY, " +
          "course_id TEXT NOT NULL REFERENCES courses)",
        "INSERT INTO course_offerings VALUES ('o', 'missing')",
      )
      val e = assertThrows<IllegalStateException> { Keys.check(db) }
      assertThat(e)
        .hasMessageThat()
        .contains("course_offerings row 1 refers to a missing courses row")
    }
  }
}
