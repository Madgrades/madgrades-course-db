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
}
