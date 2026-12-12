package com.madgrades.coursedb

import com.google.common.truth.Truth.assertThat
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ProvenanceTest {
  @TempDir lateinit var dir: Path

  @Test
  fun `parses raw CSV line and PDF page from source column`() {
    assertThat(parseSource("1264-PDGR.csv:2 (page 1)")).isEqualTo(SourceLocation(2, 1))
    assertThat(parseSource("1012-PDGR.csv:144 (page 25)")).isEqualTo(SourceLocation(144, 25))
    assertThat(parseSource("1264-PDGR.csv:9 (page )")).isEqualTo(SourceLocation(9, null))
    assertThat(parseSource("(page 3)")).isEqualTo(SourceLocation(null, 3))
    assertThat(parseSource("unrecognized")).isEqualTo(SourceLocation(null, null))
    assertThat(parseSource("")).isEqualTo(SourceLocation(null, null))
    assertThat(parseSource(null)).isEqualTo(SourceLocation(null, null))
  }

  @Test
  fun `parses RFC-4180 CSV lines with quotes and commas`() {
    assertThat(parseCsvLine("a,b,c\r")).containsExactly("a", "b", "c").inOrder()
    assertThat(parseCsvLine("1264,\"Intro, Part \"\"A\"\"\",001"))
      .containsExactly("1264", "Intro, Part \"A\"", "001")
      .inOrder()
  }

  @Test
  fun `preserves provenance columns already present in course-data grades`() {
    val input =
      CourseDataDb(dir.resolve("course-data.sqlite"))
        .offerings(
          "1264,266,300,1,Programming II,266-300,",
          "1272,266,300,1,Programming II,266-300,",
        )
        .subjects("266,COMP SCI,Computer Sciences,")
        .grades("1264,266,300,001,5,0,0,0,0,0,0,,1", "1264,266,300,002,3,0,0,0,0,0,0,,1")
    input.connect().use { db ->
      db.execute(
        "ALTER TABLE grades ADD COLUMN pdf_page INTEGER",
        "ALTER TABLE grades ADD COLUMN raw_csv_line INTEGER",
        "ALTER TABLE grades ADD COLUMN clean_csv_line INTEGER",
        "UPDATE grades SET pdf_page = 110, raw_csv_line = 400, clean_csv_line = 350 " +
          "WHERE section = '001'",
        "UPDATE grades SET pdf_page = 111, raw_csv_line = 405, clean_csv_line = 355 " +
          "WHERE section = '002'",
      )
    }

    val output = dir.resolve("course-db.sqlite")
    Build.run(input.path, output, emptyList(), emptyList(), codesFor(input.path))

    CourseDataDb.open(output).use { db ->
      assertThat(
          rows(
            db,
            "SELECT section, pdf_page, raw_csv_line, clean_csv_line FROM grades ORDER BY section",
          )
        )
        .containsExactly(
          listOf("001", "110", "400", "350"),
          listOf("002", "111", "405", "355"),
        )
        .inOrder()
      assertThat(
          rows(
            db,
            "SELECT term_code, pdf_page_start, pdf_page_end, raw_csv_line_start, " +
              "raw_csv_line_end, clean_csv_line_start, clean_csv_line_end " +
              "FROM mv_course_terms ORDER BY term_code",
          )
        )
        .containsExactly(
          listOf("1264", "110", "111", "400", "405", "350", "355"),
          listOf("1272", null, null, null, null, null, null),
        )
        .inOrder()
    }
  }

  @Test
  fun `falls back to clean grades CSV when course-data lacks provenance columns`() {
    val input =
      CourseDataDb(dir.resolve("course-data.sqlite"))
        .offerings("1264,266,300,1,Programming II,266-300,")
        .subjects("266,COMP SCI,Computer Sciences,")
        .grades(
          "1264,266,300,001,5,0,0,0,0,0,0,,1",
          "1264,266,300,001,4,0,0,0,0,0,0,,2",
          "1264,266,300,002,3,0,0,0,0,0,0,A,1",
        )
    val cleanGrades = Files.createDirectories(dir.resolve("clean/grades"))
    Files.writeString(
      cleanGrades.resolve("1264.csv"),
      listOf(
          "term_code,subject_code,course_number,course_name,section,section_extra,source",
          "1264,266,300,\"Programming, II\",001,,1264-PDGR.csv:10 (page 5)",
          "1264,266,300,\"Programming, II\",001,,1264-PDGR.csv:11 (page 5)",
          "1264,266,300,\"Programming, II\",002,A,1264-PDGR.csv:15 (page 6)",
        )
        .joinToString("\n", postfix = "\n"),
    )

    val output = dir.resolve("course-db.sqlite")
    Build.run(
      input.path,
      output,
      emptyList(),
      emptyList(),
      codesFor(input.path),
      cleanGrades = cleanGrades,
    )

    CourseDataDb.open(output).use { db ->
      assertThat(
          rows(
            db,
            "SELECT section, section_extra, occurrence, pdf_page, raw_csv_line, clean_csv_line " +
              "FROM grades ORDER BY clean_csv_line",
          )
        )
        .containsExactly(
          listOf("001", null, "1", "5", "10", "2"),
          listOf("001", null, "2", "5", "11", "3"),
          listOf("002", "A", "1", "6", "15", "4"),
        )
        .inOrder()
      assertThat(
          rows(
            db,
            "SELECT pdf_page_start, pdf_page_end, raw_csv_line_start, raw_csv_line_end, " +
              "clean_csv_line_start, clean_csv_line_end FROM mv_course_terms",
          )
        )
        .containsExactly(listOf("5", "6", "10", "15", "2", "4"))

      db.execute("UPDATE mv_course_terms SET pdf_page_end = 99")
      val error = assertThrows(IllegalStateException::class.java) { MaterializedViews.check(db) }
      assertThat(error).hasMessageThat().containsMatch("(?m)^course terms whose provenance differs")
    }
  }

  @Test
  fun `cites each section's first DIR line, keeping what course-data already has`() {
    val input =
      CourseDataDb(dir.resolve("course-data.sqlite"))
        .offerings(
          "1264,266,300,1,Programming II,266-300,",
          "1104,266,300,,Programming II,266-300,",
        )
        .subjects("266,COMP SCI,Computer Sciences,")
        .sections(
          "1264,266,300,1,A1,LEC,001",
          "1264,266,300,1,A1,LAB,311",
          "1264,266,300,1,A1,LAB,312",
          "1104,266,300,,A1,LEC,001",
        )
    input.connect().use { db ->
      db.execute(
        "ALTER TABLE sections ADD COLUMN pdf_page INTEGER",
        "ALTER TABLE sections ADD COLUMN raw_csv_line INTEGER",
        "ALTER TABLE sections ADD COLUMN clean_csv_line INTEGER",
        "UPDATE sections SET pdf_page = 9, raw_csv_line = 60, clean_csv_line = 59 " +
          "WHERE section = '312'",
      )
    }
    val cleanDir = Files.createDirectories(dir.resolve("clean/dir"))
    val header = "term_code,subject_code,course_number,offer,session,component,section,source"
    Files.writeString(
      cleanDir.resolve("1264.csv"),
      listOf(
          header,
          "1264,266,300,1,A1,LEC,001,1264-DIR.csv:40 (page 7)",
          "1264,266,300,1,A1,LEC,001,1264-DIR.csv:41 (page 8)",
          "1264,266,300,1,A1,LAB,311,1264-DIR.csv:42 (page 8)",
        )
        .joinToString("\n", postfix = "\n"),
    )
    Files.writeString(
      cleanDir.resolve("1104.csv"),
      listOf(header, "1104,266,300,,A1,LEC,001,1104-DIR.csv:9 (page 2)")
        .joinToString("\n", postfix = "\n"),
    )

    val output = dir.resolve("course-db.sqlite")
    Build.run(
      input.path,
      output,
      emptyList(),
      emptyList(),
      codesFor(input.path),
      cleanGrades = dir.resolve("clean/grades"),
    )

    CourseDataDb.open(output).use { db ->
      assertThat(
          rows(
            db,
            "SELECT term_code, component, section, pdf_page, raw_csv_line, clean_csv_line " +
              "FROM sections ORDER BY term_code, section",
          )
        )
        .containsExactly(
          listOf("1104", "LEC", "001", "2", "9", "2"),
          listOf("1264", "LEC", "001", "7", "40", "2"),
          listOf("1264", "LAB", "311", "8", "42", "4"),
          listOf("1264", "LAB", "312", "9", "60", "59"),
        )
        .inOrder()
    }
  }

  @Test
  fun `fixture build populates provenance and matches full build schema`() {
    val input =
      CourseDataDb(dir.resolve("course-data.sqlite"))
        .offerings(
          "1264,266,300,1,Programming II,266-300,",
          "1264,560,221,1,Calculus,560-221,",
        )
        .subjects("266,COMP SCI,Computer Sciences,", "560,MATH,Mathematics,")
        .grades("1264,266,300,001,5,0,0,0,0,0,0,,1", "1264,560,221,001,4,0,0,0,0,0,0,,1")
    val cleanGrades = Files.createDirectories(dir.resolve("clean/grades"))
    Files.writeString(
      cleanGrades.resolve("1264.csv"),
      listOf(
          "term_code,subject_code,course_number,section,section_extra,source",
          "1264,266,300,001,,1264-PDGR.csv:20 (page 12)",
          "1264,560,221,001,,1264-PDGR.csv:80 (page 40)",
        )
        .joinToString("\n", postfix = "\n"),
    )

    val codes = codesFor(input.path)
    val full = dir.resolve("full.sqlite")
    Build.run(input.path, full, emptyList(), emptyList(), codes, cleanGrades = cleanGrades)

    val subset = dir.resolve("subset.sqlite")
    Fixture.subset(input.path, subset, listOf("COMP SCI 300"), emptyList())
    val fixture = dir.resolve("fixture.sqlite")
    Build.run(
      subset,
      fixture,
      emptyList(),
      emptyList(),
      codes,
      subset = true,
      cleanGrades = cleanGrades,
    )

    fun schema(path: Path) =
      CourseDataDb.open(path).use { db ->
        rows(
          db,
          "SELECT sql FROM sqlite_master WHERE sql IS NOT NULL ORDER BY type, name",
        )
      }

    assertThat(schema(fixture)).isEqualTo(schema(full))
    CourseDataDb.open(fixture).use { db ->
      assertThat(
          rows(
            db,
            "SELECT pdf_page_start, pdf_page_end, raw_csv_line_start, raw_csv_line_end, " +
              "clean_csv_line_start, clean_csv_line_end FROM mv_course_terms",
          )
        )
        .containsExactly(listOf("12", "12", "20", "20", "2", "2"))
    }
  }
}
