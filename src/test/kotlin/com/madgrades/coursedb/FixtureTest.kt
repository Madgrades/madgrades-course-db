package com.madgrades.coursedb

import com.google.common.truth.Truth.assertThat
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir

class FixtureTest {
  @TempDir lateinit var dir: Path

  private val subset by lazy { dir.resolve("subset.sqlite") }

  /**
   * COMP SCI 577 in two terms, cross-listed with MATH 577 in the first, E C E 561 and PSYCH 202 in
   * one term each. PHYSICS 104 was last listed in 1222.
   */
  private val input by lazy {
    CourseDataDb(dir.resolve("course-data.sqlite"))
      .subjects("266,COMP SCI,,", "600,MATH,,", "320,E C E,,", "820,PSYCH,,", "754,PHYSICS,,")
      .offerings(
        "1212,266,577,1,Algorithms,266-577,",
        "1212,600,577,1,Algorithms,266-577,",
        "1222,266,577,1,Algorithms,266-577,",
        "1222,320,561,1,ML,320-561,",
        "1222,820,202,1,Psych,820-202,",
      )
      .sections("1212,266,577,1,A1,LEC,001", "1222,320,561,1,A1,LEC,001")
      .teachings("1212,266,577,1,A1,LEC,001,0000000001", "1222,320,561,1,A1,LEC,001,0000000002")
      .grades("1212,600,577,001,1,0,0,0,0,0,0", "1222,320,561,001,1,0,0,0,0,0,0")
      .instructors("0000000001,ALICE", "0000000002,BOB")
  }

  private fun query(sql: String) = CourseDataDb.open(subset).use { rows(it, sql) }

  @Test
  fun `keeps the listed courses whole, with their sections, grades and instructors`() {
    Fixture.subset(input.path, subset, listOf("MATH 577"), emptyList())

    assertThat(query("SELECT term_code, subject_code FROM offerings ORDER BY 1, 2"))
      .containsExactly(listOf("1212", "266"), listOf("1212", "600"), listOf("1222", "266"))
      .inOrder()
    assertThat(query("SELECT subject_code FROM sections")).containsExactly(listOf("266"))
    assertThat(query("SELECT instructor_id FROM teachings")).containsExactly(listOf("0000000001"))
    assertThat(query("SELECT subject_code FROM grades")).containsExactly(listOf("600"))
    assertThat(query("SELECT name FROM instructors")).containsExactly(listOf("ALICE"))
    assertThat(query("SELECT count(*) FROM subjects")).containsExactly(listOf("5"))
  }

  @Test
  fun `builds a release's tables from the subset, keeping the full ledgers' codes`() {
    val codes = codesFor(input.path)
    Fixture.subset(input.path, subset, listOf("E C E 561", "COMP SCI 577"), emptyList())
    val output = dir.resolve("fixture.sqlite")
    Build.run(subset, output, emptyList(), emptyList(), codes, subset = true)

    val built = CourseDataDb.open(output).use { rows(it, "SELECT code FROM courses ORDER BY 1") }
    val expected =
      CourseDataDb.open(input.path).use { db ->
        val all = Courses.group(Offerings.read(db))
        codes.courses
          .filter { row -> all.any { it.id.toString() == row.id && it.number in setOf(561, 577) } }
          .map { listOf(it.code) }
          .sortedBy { it[0] }
      }
    assertThat(built).containsExactlyElementsIn(expected).inOrder()
    CourseDataDb.open(output).use { db ->
      assertThat(rows(db, "SELECT count(*) FROM instructor_codes")).containsExactly(listOf("2"))
      assertThat(rows(db, "SELECT count(*) FROM mv_schema")).containsExactly(listOf("1"))
    }
  }

  @Test
  fun `reads a selection, leaving out comments and blank lines`() {
    val file = dir.resolve("courses.txt")
    Files.writeString(file, "# The courses\nCOMP SCI 577   # Algorithms\n\n  PSYCH 202\n")

    assertThat(Fixture.readSelection(file)).containsExactly("COMP SCI 577", "PSYCH 202").inOrder()
  }

  @Test
  fun `fails on a listing it can't find`() {
    for ((listing, message) in
      listOf(
        "COMP SCI" to "isn't a subject abbreviation and a number",
        "577" to "isn't a subject abbreviation and a number",
        "ART 100" to "No subject is abbreviated ART",
        "PHYSICS 104" to "No course was ever listed as PHYSICS 104",
      )) {
      val e =
        assertThrows<IllegalArgumentException> {
          Fixture.subset(input.path, subset, listOf(listing), emptyList())
        }
      assertThat(e).hasMessageThat().contains(message)
    }
  }
}
