package com.madgrades.coursedb

import com.google.common.truth.Truth.assertThat
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class EnrollmentRanksTest {
  @TempDir lateinit var dir: Path

  private val input by lazy { CourseDataDb(dir.resolve("course-data.sqlite")) }
  private val output by lazy { dir.resolve("madgrades.sqlite") }
  private val tables by lazy { dir.resolve("tables") }

  private fun archive(): Archive {
    Files.createDirectories(dir.resolve("archive/manifest"))
    Files.writeString(
      dir.resolve("archive/sources.textproto"),
      "source { id: \"dapir-top-100\" publisher: \"DAPIR\" landing_url: \"https://data.wisc.edu/\" policy: \"series\" }",
    )
    Files.write(
      dir.resolve("archive/manifest/dapir-top-100.tsv"),
      listOf(
        "seq\tedition_id\tkey\tn\tpath\turl\tfetched_at\tpublished_on\tsha256\tbytes\ttext_sha256\tsupersedes\tkind\tnote",
        listOf(
            "1",
            "dapir-top-100:ay:2025-26:1",
            "ay:2025-26",
            "1",
            "dapir/top-100/2025-26/top.xlsx",
            "https://x/",
            "2026-12-11T17:00:00Z",
            "",
            "a".repeat(64),
            "1",
            "b".repeat(64),
            "",
            "first",
            "",
          )
          .joinToString("\t"),
      ),
    )
    return Archive.read(dir.resolve("archive"), "c0ffee")
  }

  @Test
  fun `ranks courses at the term or year DAPIR gives, by subject code or abbreviation`() {
    input
      .subjects("224,CHEM,Chemistry,", "266,COMP SCI,Computer Sciences,")
      .offerings("1262,224,103,1,General Chem,224-103,", "1264,266,200,1,Programming,266-200,")
    val file = Files.createDirectories(tables.resolve("dapir_rank")).resolve("2025-26.1.csv")
    Files.write(
      file,
      listOf(
        "edition_id,period_id,scope,rank,subject_code,subject,course_number,title,enrollment",
        "dapir-top-100:ay:2025-26:1,term:1262,fall,1,224,Chemistry,103,General Chemistry I,2355",
        "dapir-top-100:ay:2025-26:1,term:1264,spring,1,,COMP SCI,200,Programming I,900",
        "dapir-top-100:ay:2025-26:1,ay:2025-26,combined,1,,CHEM,103,General Chemistry I,3000",
        "dapir-top-100:ay:2025-26:1,term:1264,spring,2,,ZOOLOGY,101,Animal Biology,800",
      ),
    )
    val report =
      Build.run(
        input.path,
        output,
        emptyList(),
        emptyList(),
        codesFor(input.path),
        archive = archive(),
        sourceTables = tables,
      )

    val rows =
      CourseDataDb.open(output).use {
        rows(
          it,
          "SELECT c.course_number, r.period_id, r.scope, r.rank, r.students, r.recorded_seq FROM current_enrollment_rank r JOIN courses c ON c.course_id = r.entity_id ORDER BY 2, 1",
        )
      }
    assertThat(rows)
      .containsExactly(
        listOf("103", "ay:2025-26", "combined", "1", "3000", "1"),
        listOf("103", "term:1262", "fall", "1", "2355", "1"),
        listOf("200", "term:1264", "spring", "1", "900", "1"),
      )
      .inOrder()
    assertThat(report)
      .contains(
        "dapir-top-100:ay:2025-26:1: 3 of 4 ranked courses matched; unmatched: ZOOLOGY 101 (term:1264)"
      )
  }

  /** Builds with a 2025-26 edition of [rows], returning the ranked course numbers and report. */
  private fun rank(vararg rows: String): Pair<List<List<String?>>, String> {
    val file = Files.createDirectories(tables.resolve("dapir_rank")).resolve("2025-26.1.csv")
    Files.write(
      file,
      listOf(
        "edition_id,period_id,scope,rank,subject_code,subject,course_number,title,enrollment"
      ) + rows.map { "dapir-top-100:ay:2025-26:1,$it" },
    )
    val report =
      Build.run(
        input.path,
        output,
        emptyList(),
        emptyList(),
        codesFor(input.path),
        archive = archive(),
        sourceTables = tables,
      )
    val ranked =
      CourseDataDb.open(output).use {
        rows(
          it,
          "SELECT c.course_number, r.period_id, r.rank FROM current_enrollment_rank r JOIN courses c ON c.course_id = r.entity_id ORDER BY 2, 1",
        )
      }
    return ranked to report
  }

  @Test
  fun `doesn't rank a course that merges other subjects' listings of the number`() {
    // Cross-listed once, so CHEM, GENETICS and BIOCHEM 990 are one course, taught apart since.
    input
      .subjects("224,CHEM,Chemistry,", "514,GENETICS,Genetics,", "200,BIOCHEM,Biochemistry,")
      .offerings(
        "1102,224,990,1,Research,224-990,",
        "1102,514,990,1,Research,224-990,",
        "1102,200,990,1,Research,224-990,",
        "1262,224,990,1,Research,224-990,",
        "1262,514,990,1,Research,514-990,",
        "1264,200,990,1,Research,200-990,",
      )

    val (ranked, report) = rank("ay:2025-26,combined,90,,CHEM,990,Research,695")

    assertThat(ranked).isEmpty()
    assertThat(report)
      .contains(
        "0 of 1 ranked courses matched; unmatched: CHEM 990 (ay:2025-26) [course has other listings]"
      )
  }

  @Test
  fun `ranks a cross-listed course by all of its subjects`() {
    input
      .subjects("266,COMP SCI,Computer Sciences,", "600,E C E,Electrical and Computer Engr,")
      .offerings(
        "1262,266,252,1,Intro Computer Engr,266-252,",
        "1262,600,252,1,Intro Computer Engr,266-252,",
      )

    val (ranked, report) = rank("term:1262,fall,40,,COMP SCI; E C E,252,Intro Computer Engr,900")

    assertThat(ranked).containsExactly(listOf("252", "term:1262", "40"))
    assertThat(report).contains("1 of 1 ranked courses matched\n")
  }

  @Test
  fun `doesn't rank a cross-listed course by one of its subjects`() {
    input
      .subjects("266,COMP SCI,Computer Sciences,", "600,E C E,Electrical and Computer Engr,")
      .offerings(
        "1262,266,252,1,Intro Computer Engr,266-252,",
        "1262,600,252,1,Intro Computer Engr,266-252,",
      )

    val (ranked, report) = rank("term:1262,fall,40,,COMP SCI,252,Intro Computer Engr,900")

    assertThat(ranked).isEmpty()
    assertThat(report).contains("unmatched: COMP SCI 252 (term:1262) [course has other listings]")
  }

  @Test
  fun `ranks a single-listing course merged with nothing`() {
    input.subjects("224,CHEM,Chemistry,").offerings("1262,224,103,1,General Chem,224-103,")

    val (ranked, _) = rank("ay:2025-26,combined,1,224,Chemistry,103,General Chemistry I,3000")

    assertThat(ranked).containsExactly(listOf("103", "ay:2025-26", "1"))
  }
}
