package com.madgrades.coursedb

import com.google.common.truth.Truth.assertThat
import java.nio.file.Path
import java.util.UUID
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir

class BuildTest {
  @TempDir lateinit var dir: Path

  private val input by lazy { CourseDataDb(dir.resolve("course-data.sqlite")) }
  private val output by lazy { dir.resolve("madgrades.sqlite") }

  private fun build(legacy: List<LegacyOffering> = emptyList(), splits: List<Split> = emptyList()) =
    Build.run(input.path, output, legacy, splits, codesFor(input.path, legacy, splits))

  private fun query(sql: String) = CourseDataDb.open(output).use { rows(it, sql) }

  private val ml = offering(1222, 561, "266", "320")
  private val physChem = offering(1222, 561, "224")

  @Test
  fun `writes courses and course offerings`() {
    input.offerings(
      "1084,320,561,,Charged Particl Acceleratrs,320-561,",
      "1222,266,561,2,Prob& InfoTheory in Mach Learn,320-561,offer_numbers",
      "1222,320,561,1,Prob& InfoTheory in Mach Learn,320-561,offer_numbers",
    )
    build(splits = listOf(Split(Listing("320", 561), 1222, "reused")))

    assertThat(query("SELECT course_number, title FROM courses ORDER BY title"))
      .containsExactly(
        listOf("561", "Charged Particl Acceleratrs"),
        listOf("561", "Prob& InfoTheory in Mach Learn"),
      )
      .inOrder()
    assertThat(
        query(
          "SELECT course_offering_id, term_code, title FROM course_offerings WHERE term_code = 1222"
        )
      )
      .containsExactly(listOf("${ml.id}", "1222", "Prob& InfoTheory in Mach Learn"))
  }

  @Test
  fun `writes full titles and subjects' display names from the catalog`() {
    input
      .subjects("600,MATH,MATHEMATICS,", "295,E ASIAN,EAST ASIAN LANGUAGES,")
      .offerings(
        "1252,600,222,1,Calculus&Analytic Geometry 2,600-222,",
        "1252,600,999,1,Topics,600-999,",
      )
    Build.run(
      input.path,
      output,
      emptyList(),
      emptyList(),
      codesFor(input.path),
      catalog =
        Catalog(
          courseTitles = mapOf(Listing("600", 222) to "Calculus and Analytic Geometry 2"),
          subjectNamesByAbbreviation = mapOf("MATH" to "Mathematics"),
        ),
    )

    assertThat(query("SELECT course_number, title, full_title FROM courses ORDER BY 1"))
      .containsExactly(
        listOf("222", "Calculus&Analytic Geometry 2", "Calculus and Analytic Geometry 2"),
        listOf("999", "Topics", null),
      )
      .inOrder()
    assertThat(query("SELECT subject_code, name, display_name FROM subjects ORDER BY 1"))
      .containsExactly(
        listOf("295", "EAST ASIAN LANGUAGES", null),
        listOf("600", "MATHEMATICS", "Mathematics"),
      )
      .inOrder()
  }

  @Test
  fun `titles a course by its latest offering with a title`() {
    input.offerings("1222,320,561,1,Old Title,320-561,", "1224,320,561,1,,320-561,")
    build()

    assertThat(query("SELECT title FROM courses")).containsExactly(listOf("Old Title"))
  }

  @Test
  fun `links course-data's offerings, including those without offer numbers`() {
    input.offerings(
      "1084,320,561,,Accel,320-561,",
      "1222,266,561,2,ML,320-561,",
      "1222,320,561,1,ML,320-561,",
    )
    build()

    assertThat(
        query(
          "SELECT subject_code, term_code, course_offering_id FROM offerings ORDER BY term_code, subject_code"
        )
      )
      .containsExactly(
        listOf("320", "1084", "${offering(1084, 561, "320").id}"),
        listOf("266", "1222", "${ml.id}"),
        listOf("320", "1222", "${ml.id}"),
      )
      .inOrder()
  }

  @Test
  fun `links grades by subject and number, or by section when that's ambiguous`() {
    input
      .offerings(
        "1222,266,561,2,ML,320-561,",
        "1222,320,561,1,ML,320-561,",
        "1222,224,561,1,Phys Chem,224-561,",
      )
      .offerings("1222,224,561,2,Topics,600-561,", "1222,600,561,1,Topics,600-561,")
      .sections("1222,224,561,1,A1,LEC,001", "1222,224,561,2,A1,LEC,002")
      .grades(
        "1222,266,561,001,1,0,0,0,0,0,0",
        "1222,224,561,001,1,0,0,0,0,0,0",
        "1222,224,561,002,1,0,0,0,0,0,0",
        "1222,224,561,003,1,0,0,0,0,0,0",
      )
    val report = build()

    assertThat(
        query(
          "SELECT subject_code, section, course_offering_id FROM grades ORDER BY subject_code, section"
        )
      )
      .containsExactly(
        listOf("224", "001", "${physChem.id}"),
        listOf("224", "002", "${offering(1222, 561, "224", "600").id}"),
        listOf("224", "003", null),
        listOf("266", "001", "${ml.id}"),
      )
      .inOrder()
    assertThat(report).contains("Grades without a course offering: 1\n")
  }

  @Test
  fun `writes replaced IDs as legacy IDs`() {
    input.offerings("1222,266,561,2,ML,320-561,", "1222,320,561,1,ML,320-561,")
    val old =
      LegacyOffering(
        1222,
        561,
        listOf("320"),
        LegacyIds.offering(1222, 561, listOf("320")),
        UUID(0, 1),
      )
    build(legacy = listOf(old))

    val course = query("SELECT course_id FROM courses").single().single()
    assertThat(query("SELECT legacy_id, kind, id FROM legacy_ids ORDER BY kind"))
      .containsExactly(
        listOf("${UUID(0, 1)}", "course", course),
        listOf("${old.offeringId}", "course_offering", "${ml.id}"),
      )
      .inOrder()
  }

  @Test
  fun `writes the calendar and the archive's editions`() {
    input.offerings("1072,320,561,,Charged Particl Acceleratrs,320-561,")
    Build.run(
      input.path,
      output,
      emptyList(),
      emptyList(),
      codesFor(input.path),
      archive = ArchiveTest.writeArchive(dir),
      release = ReleaseInfo("db-test", "cdc", "sha256:ff"),
    )

    assertThat(query("SELECT period_id FROM period WHERE kind = 'academic_year' ORDER BY 1"))
      .containsExactly(listOf("ay:2006-07"), listOf("ay:2017-18"), listOf("ay:2018-19"))
      .inOrder()
    assertThat(query("SELECT count(*) FROM period WHERE kind = 'term'"))
      .containsExactly(listOf("9"))
    assertThat(query("SELECT count(*) FROM source_edition")).containsExactly(listOf("4"))
    assertThat(query("SELECT release_tag, max_seq FROM release_info"))
      .containsExactly(listOf("db-test", "4"))
  }

  @Test
  fun `keeps course-data's tables`() {
    input.offerings("1222,320,561,1,ML,320-561,").sections("1222,320,561,1,A1,LEC,001")
    build()

    assertThat(query("SELECT section FROM sections")).containsExactly(listOf("001"))
  }

  @Test
  fun `indexes the API's lookups`() {
    input.offerings("1222,320,561,1,ML,320-561,").sections("1222,320,561,1,A1,LEC,001")
    build()

    val lookups =
      mapOf(
        "SELECT subject_code FROM offerings WHERE course_offering_id = 'x'" to
          "COVERING INDEX offerings_course_offering",
        "SELECT course_offering_id FROM course_offerings WHERE term_code = 1222 " +
          "ORDER BY term_code DESC, course_offering_id LIMIT 10" to "INDEX course_offerings_term",
        "SELECT legacy_id FROM legacy_ids WHERE id = 'x' AND kind = 'course'" to
          "INDEX legacy_ids_id",
        "SELECT instructor_id FROM teachings WHERE term_code = 1222 AND subject_code = '320' " +
          "AND course_number = 561 AND section = '001'" to "COVERING INDEX teachings_section",
        "SELECT instructor_id FROM instructors WHERE code = 'x'" to "INDEX instructors_code",
        "SELECT course_offering_id FROM offerings WHERE subject_code = '320' " +
          "AND course_number = '561' ORDER BY term_code DESC LIMIT 1" to
          "COVERING INDEX offerings_listing",
      )
    for ((sql, index) in lookups) {
      val plan = query("EXPLAIN QUERY PLAN $sql").joinToString { it.last().orEmpty() }
      assertThat(plan).contains(index)
      assertThat(plan).doesNotContain("TEMP B-TREE")
    }
  }

  @Test
  fun `writes every code, a retired one leading to the course that replaced it`() {
    input
      .offerings("1222,266,561,2,ML,320-561,", "1222,320,561,1,ML,320-561,")
      .instructors("0000000001,ALICE")
    val oldCourse = UUID(0, 1)
    val legacy =
      listOf(
        LegacyOffering(
          1222,
          561,
          listOf("320"),
          LegacyIds.offering(1222, 561, listOf("320")),
          oldCourse,
        )
      )
    val course = LegacyIds.course(561, ml.id).toString()
    val codes =
      CodeLedgers(
        SHORT_CODES,
        listOf(
          CodeRow(1, "$oldCourse", SHORT_CODES.encode(1)),
          CodeRow(2, course, SHORT_CODES.encode(2)),
        ),
        listOf(CodeRow(1, "0000000001", SHORT_CODES.encode(1))),
      )
    val report = Build.run(input.path, output, legacy, emptyList(), codes)

    assertThat(query("SELECT code FROM courses")).containsExactly(listOf(SHORT_CODES.encode(2)))
    assertThat(
        query("SELECT code, number, assigned_course_id, course_id FROM course_codes ORDER BY 2")
      )
      .containsExactly(
        listOf(SHORT_CODES.encode(1), "1", "$oldCourse", course),
        listOf(SHORT_CODES.encode(2), "2", course, course),
      )
      .inOrder()
    assertThat(query("SELECT instructor_id, code FROM instructors"))
      .containsExactly(listOf("0000000001", SHORT_CODES.encode(1)))
    assertThat(query("SELECT code, number, instructor_id FROM instructor_codes"))
      .containsExactly(listOf(SHORT_CODES.encode(1), "1", "0000000001"))
    assertThat(report)
      .contains("Codes: 2 of 4 to 4 characters for courses, 1 of 4 to 4 characters for instructors")
  }

  @Test
  fun `fails when a course has no code`() {
    input.offerings("1222,320,561,1,ML,320-561,")

    val e =
      assertThrows<IllegalStateException> {
        Build.run(
          input.path,
          output,
          emptyList(),
          emptyList(),
          CodeLedgers(SHORT_CODES, emptyList(), emptyList()),
        )
      }
    assertThat(e).hasMessageThat().contains("Run assign-codes")
  }

  @Test
  fun `fails when a published code changed`() {
    input.offerings("1222,320,561,1,ML,320-561,").instructors("0000000001,ALICE")
    val published = dir.resolve("published.sqlite")
    Build.run(input.path, published, emptyList(), emptyList(), codesFor(input.path))
    val renumbered =
      CourseDataDb(dir.resolve("renumbered.sqlite"))
        .offerings("1222,320,561,1,ML,320-561,")
        .instructors("0000000000,BOB", "0000000001,ALICE")

    val e =
      assertThrows<IllegalStateException> {
        Build.run(
          renumbered.path,
          output,
          emptyList(),
          emptyList(),
          codesFor(renumbered.path),
          published = published,
        )
      }
    assertThat(e).hasMessageThat().contains("published codes in instructor_codes changed")
    Build.run(
      renumbered.path,
      output,
      emptyList(),
      emptyList(),
      codesFor(input.path).let {
        it.copy(instructors = it.instructors + CodeRow(2, "0000000000", SHORT_CODES.encode(2)))
      },
      published = published,
    )
  }

  @Test
  fun `lists each course's latest term's listings, the one most students took first`() {
    input
      .subjects("266,COMP SCI,COMPUTER SCIENCES,", "320,E C E,ELECTRICAL ENGINEERING,")
      .offerings(
        "1084,320,561,,Accel,320-561,",
        "1222,266,561,2,ML,320-561,",
        "1222,320,561,1,ML,320-561,",
      )
      .grades("1222,266,561,001,5,0,0,0,0,0,0", "1222,320,561,001,9,0,0,0,0,0,0")
    build(splits = emptyList())

    assertThat(
        query(
          "SELECT l.position, l.subject_code FROM course_listings l " +
            "JOIN courses c USING (course_id) ORDER BY l.position"
        )
      )
      .containsExactly(listOf("0", "320"), listOf("1", "266"))
      .inOrder()
  }

  @Test
  fun `normalizes instructor names in instructors, materialized views, and search index`() {
    input
      .offerings("1222,320,561,1,ML,320-561,")
      .sections("1222,320,561,1,A1,LEC,001")
      .teachings(
        "1222,320,561,1,A1,LEC,001,0000000001",
        "1222,320,561,1,A1,LEC,001,0000000002",
        "1222,320,561,1,A1,LEC,001,0000000003",
      )
      .grades("1222,320,561,001,5,0,0,0,0,0,0")
      .instructors(
        "0000000001" to "SWANSON,SONA Z",
        "0000000002" to "CRISTINA DE  MIGUEL",
        "0000000003" to "MARC RENAULT",
      )
    build()

    assertThat(query("SELECT instructor_id, name FROM instructors ORDER BY instructor_id"))
      .containsExactly(
        listOf("0000000001", "SONA Z SWANSON"),
        listOf("0000000002", "CRISTINA DE MIGUEL"),
        listOf("0000000003", "MARC RENAULT"),
      )
      .inOrder()
    assertThat(
        query(
          "SELECT instructor_id, display_name FROM mv_course_instructors ORDER BY instructor_id"
        )
      )
      .containsExactly(
        listOf("0000000001", "SONA Z SWANSON"),
        listOf("0000000002", "CRISTINA DE MIGUEL"),
        listOf("0000000003", "MARC RENAULT"),
      )
      .inOrder()
    assertThat(query("SELECT instructor_id, name FROM instructor_search ORDER BY instructor_id"))
      .containsExactly(
        listOf("0000000001", "SONA Z SWANSON"),
        listOf("0000000002", "CRISTINA DE MIGUEL"),
        listOf("0000000003", "MARC RENAULT"),
      )
      .inOrder()
  }
}
