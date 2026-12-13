package com.madgrades.coursedb

import com.google.common.truth.Truth.assertThat
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ProgramsTest {
  @TempDir lateinit var dir: Path

  private val input by lazy { CourseDataDb(dir.resolve("course-data.sqlite")) }
  private val output by lazy { dir.resolve("madgrades.sqlite") }
  private val history by lazy { dir.resolve("history.sqlite") }
  private val tables by lazy { dir.resolve("tables") }

  private fun query(path: Path, sql: String) = CourseDataDb.open(path).use { rows(it, sql) }

  private val editionIds =
    mapOf(
      "2024-25.1" to "guide-catalog:ay:2024-25:1",
      "2024-25.2" to "guide-catalog:ay:2024-25:2",
      "2025-26.1" to "guide-catalog:ay:2025-26:1",
    )

  private fun table(name: String, edition: String, header: String, vararg rows: String) {
    val file = tables.resolve(name).resolve("$edition.csv")
    Files.createDirectories(file.parent)
    val prefix = "${editionIds.getValue(edition)},ay:${edition.substringBefore('.')}"
    Files.write(file, listOf("edition_id,period_id,$header") + rows.map { "$prefix,$it" })
  }

  /** An edition's catalog tables, empty, so the catalog loads, and its programs. */
  private fun edition(name: String, credits: String = "3", page: Int = 10) {
    table(
      "catalog_course",
      name,
      "code,title,credits_min,credits_max,description,requisites,requisite_status,repeatable," +
        "last_taught_term,page,column,learning_outcomes",
      // The courses the programs' rows name, so the build's check finds them real.
      "MATH 221,CALCULUS,5,5,,,,No,,1,1,",
      "MATH 211,SURVEY OF CALCULUS 1,5,5,,,,No,,1,1,",
      "MATH 213,SURVEY OF CALCULUS 2,5,5,,,,No,,1,1,",
    )
    table(
      "catalog_listing",
      name,
      "code,subject,number",
      "MATH 221,MATH,221",
      "MATH 211,MATH,211",
      "MATH 213,MATH,213",
    )
    table("catalog_requisite", name, "code,text,status,tree,exclusions")
    table("catalog_requisite_edge", name, "code,required_code,kind")
    table("catalog_designation", name, "code,category,value,designation_code,section_specific")
    table(
      "program",
      name,
      "program,name,kind,degree,qualifier,parent,option,page,found",
      "1,\"Biology, B.S. (CALS)\",major,BS,(CALS),,,$page,true",
      "2,Biology: Evolutionary Biology,option,BS,(CALS),Biology,Evolutionary Biology,${page + 5},true",
      "3,\"Individual Major, BS\",major,BS,,,,70,true",
      "4,\"Individual Major, BS\",major,BS,,,,90,false",
    )
    table(
      "program_requirement_group",
      name,
      "program,group,section,label,rule,rule_count,credits_min,credits_max,page,column",
      "1,1,Requirements,Calculus (complete one),courses,1,5,10,${page + 1},1",
      "1,2,Electives,,all,,,,${page + 2},2",
    )
    table(
      "program_requirement_item",
      name,
      "program,group,item,alternative,courses,title,credits_min,credits_max,page,column",
      "1,1,1,1,MATH 221,Calculus,$credits,$credits,${page + 1},1",
      "1,1,1,2,MATH 211 & MATH 213,Calculus Sequence,5,5,${page + 1},1",
    )
    table(
      "program_requirement_range",
      name,
      "program,group,subject,from,to",
      "1,2,BIOLOGY,300,699",
      "1,2,ZOOLOGY,400,",
    )
    table(
      "program_cip",
      name,
      "program,name,kind,degree,cdr_edition_id,cip_code,major_code,status,reason",
      "1,\"Biology, B.S. (CALS)\",major,BS,cdr-major-codes:ay:2025-26:1,26.0101,01234,linked,",
      "2,Biology: Evolutionary Biology,option,BS,cdr-major-codes:ay:2025-26:1,26.0101,01234,inherited,",
    )
  }

  private fun archive(): Archive {
    val root = Files.createDirectories(dir.resolve("archive/manifest"))
    Files.writeString(
      dir.resolve("archive/sources.textproto"),
      "source { id: \"guide-catalog\" publisher: \"Guide\" landing_url: \"https://guide.wisc.edu/\" policy: \"latest\" }",
    )
    fun row(seq: Int, key: String, n: Int, path: String, supersedes: String) =
      listOf(
          "$seq",
          "guide-catalog:$key:$n",
          key,
          "$n",
          path,
          "https://guide.wisc.edu/pdf/",
          "2026-12-11T17:00:00Z",
          "",
          "a".repeat(64),
          "1",
          "b".repeat(64),
          supersedes,
          if (n == 1) "first" else "update",
          "",
        )
        .joinToString("\t")
    Files.write(
      root.resolve("guide-catalog.tsv"),
      listOf(
        "seq\tedition_id\tkey\tn\tpath\turl\tfetched_at\tpublished_on\tsha256\tbytes\ttext_sha256\tsupersedes\tkind\tnote",
        row(1, "ay:2024-25", 1, "catalog/2024-25-fall/", ""),
        row(2, "ay:2024-25", 2, "catalog/2024-25-spring/", "guide-catalog:ay:2024-25:1"),
        row(3, "ay:2025-26", 1, "catalog/2025-26-fall/", ""),
      ),
    )
    for (folder in
      listOf("catalog/2024-25-fall/", "catalog/2024-25-spring/", "catalog/2025-26-fall/")) {
      ArchiveTest.writeGuideFiles(dir.resolve("archive"), folder)
    }
    return Archive.read(dir.resolve("archive"), "c0ffee")
  }

  private fun build(archive: Archive = archive(), maxFlaggedPercent: Double = 0.0): String {
    input
      .subjects("266,COMP SCI,Computer Sciences,")
      .offerings("1252,266,200,1,Programming I,266-200,")
    return Build.run(
      input.path,
      output,
      emptyList(),
      emptyList(),
      codesFor(input.path),
      archive = archive,
      sourceTables = tables,
      history = history,
      maxFlaggedProgramItemsPercent = maxFlaggedPercent,
    )
  }

  @Test
  fun `keys programs by a slug of their name, degree and qualifier for options, and order`() {
    assertThat(Programs.slug("Biology, B.S. (CALS)")).isEqualTo("biology-bs-cals")
    assertThat(Programs.slug("Études, ﬁne Arts & Design")).isEqualTo("etudes-fine-arts-design")
  }

  @Test
  fun `serves the latest year's programs with their requirements and CIP code`() {
    edition("2024-25.1")
    edition("2024-25.2")
    edition("2025-26.1", page = 20)
    val report = build()

    assertThat(
        query(
          output,
          "SELECT program_key, period_id, kind, degree, qualifier, parent_key, option_name, found, " +
            "cip_code, cip_status, source_page, recorded_seq FROM current_program ORDER BY source_page",
        )
      )
      .containsExactly(
        listOf(
          "biology-bs-cals",
          "ay:2025-26",
          "major",
          "BS",
          "(CALS)",
          null,
          null,
          "1",
          "26.0101",
          "linked",
          "20",
          "3",
        ),
        listOf(
          "biology-evolutionary-biology-bs-cals",
          "ay:2025-26",
          "option",
          "BS",
          "(CALS)",
          "biology-bs-cals",
          "Evolutionary Biology",
          "1",
          "26.0101",
          "inherited",
          "25",
          "3",
        ),
        listOf(
          "individual-major-bs",
          "ay:2025-26",
          "major",
          "BS",
          null,
          null,
          null,
          "1",
          null,
          null,
          "70",
          "3",
        ),
        listOf(
          "individual-major-bs-2",
          "ay:2025-26",
          "major",
          "BS",
          null,
          null,
          null,
          "0",
          null,
          null,
          "90",
          "3",
        ),
      )
      .inOrder()
    assertThat(
        query(
          output,
          "SELECT group_number, section, label, rule, rule_count, credits_min, credits_max, " +
            "source_page, source_column FROM current_program_requirement_group ORDER BY group_number",
        )
      )
      .containsExactly(
        listOf(
          "1",
          "Requirements",
          "Calculus (complete one)",
          "courses",
          "1",
          "5",
          "10",
          "21",
          "1",
        ),
        listOf("2", "Electives", null, "all", null, null, null, "22", "2"),
      )
      .inOrder()
    assertThat(
        query(
          output,
          "SELECT alternative, courses, title, credits_min FROM current_program_requirement_item " +
            "ORDER BY alternative",
        )
      )
      .containsExactly(
        listOf("1", """["MATH 221"]""", "Calculus", "3"),
        listOf("2", """["MATH 211","MATH 213"]""", "Calculus Sequence", "5"),
      )
      .inOrder()
    assertThat(
        query(
          output,
          "SELECT range_number, subject, from_number, to_number FROM current_program_requirement_range",
        )
      )
      .containsExactly(listOf("1", "BIOLOGY", "300", "699"), listOf("2", "ZOOLOGY", "400", null))
    assertThat(
        query(
          output,
          "SELECT DISTINCT f.path FROM current_program p JOIN source_file f USING (source_file_id)",
        )
      )
      .containsExactly(listOf("catalog/2025-26-fall/undergrad.pdf"))
    assertThat(query(output, "SELECT name FROM sqlite_master WHERE name LIKE 'program%history'"))
      .isEmpty()
    assertThat(report)
      .contains("guide-catalog:ay:2025-26:1: 4 programs, 3 found in the text (75.0%)")
  }

  @Test
  fun `keeps a changed program's earlier rows as history, and no version for a move`() {
    edition("2024-25.1", page = 10)
    edition("2024-25.2", credits = "4", page = 12)
    edition("2025-26.1", credits = "4", page = 14)
    build()

    assertThat(
        query(
          history,
          "SELECT program_key, recorded_seq, superseded_seq FROM program_history " +
            "ORDER BY program_key, recorded_seq",
        )
      )
      .containsExactly(
        listOf("biology-bs-cals", "1", "2"),
        listOf("biology-bs-cals", "2", "3"),
        listOf("biology-evolutionary-biology-bs-cals", "1", "3"),
        listOf("individual-major-bs", "1", "3"),
        listOf("individual-major-bs-2", "1", "3"),
      )
      .inOrder()
    assertThat(
        query(
          history,
          "SELECT credits_min, recorded_seq FROM program_requirement_item_history " +
            "WHERE alternative = 1 ORDER BY recorded_seq",
        )
      )
      .containsExactly(listOf("3", "1"), listOf("4", "2"))
      .inOrder()
    assertThat(
        query(
          output,
          "SELECT source_page, recorded_seq FROM current_program WHERE program_key = 'biology-bs-cals'",
        )
      )
      .containsExactly(listOf("14", "3"))
    assertThat(query(history, "SELECT count(*) FROM program_requirement_range_all"))
      .containsExactly(listOf("6"))
  }

  @Test
  fun `skips an edition without programs`() {
    edition("2024-25.1")
    edition("2024-25.2")
    edition("2025-26.1")
    Files.delete(tables.resolve("program/2024-25.2.csv"))
    val report = build()
    assertThat(report).contains("guide-catalog:ay:2024-25:2: no programs")
    assertThat(query(output, "SELECT count(*) FROM current_program")).containsExactly(listOf("4"))
  }

  @Test
  fun `fails the build when a served row names no real course`() {
    edition("2024-25.1")
    edition("2024-25.2")
    edition("2025-26.1")
    table(
      "program_requirement_item",
      "2025-26.1",
      "program,group,item,alternative,courses,title,credits_min,credits_max,page,column",
      "1,1,1,1,MATH 221,Calculus,3,3,11,1",
      "1,1,2,1,COMP SCI 6,-8 565 Introduction to Data Visualization,,,11,2",
    )
    val error = org.junit.jupiter.api.assertThrows<IllegalStateException> { build() }
    assertThat(error)
      .hasMessageThat()
      .contains(
        "biology-bs-cals group 1 item 2.1: COMP SCI 6 -8 565 Introduction to Data " +
          "Visualization (COMP SCI 6 is not a course)"
      )
  }

  @Test
  fun `passes a build with rows naming no real course within the limit, and lists them`() {
    edition("2024-25.1")
    edition("2024-25.2")
    edition("2025-26.1")
    table(
      "program_requirement_item",
      "2025-26.1",
      "program,group,item,alternative,courses,title,credits_min,credits_max,page,column",
      "1,1,1,1,MATH 221,Calculus,3,3,11,1",
      "1,1,2,1,COMP SCI 6,-8 565 Introduction to Data Visualization,,,11,2",
    )
    val report = build(maxFlaggedPercent = 50.0)
    assertThat(report)
      .contains("Program course rows naming no real course, served as text: 1 of 2 (50.00%")
    assertThat(
        query(
          output,
          "SELECT courses, title FROM current_program_requirement_item WHERE item_number = 2",
        )
      )
      .containsExactly(listOf("[]", "COMP SCI 6 -8 565 Introduction to Data Visualization"))
  }

  @Test
  fun `serves a row naming no real course as text, and drops a real course's wrong title`() {
    edition("2025-26.1")
    table(
      "program_requirement_item",
      "2025-26.1",
      "program,group,item,alternative,courses,title,credits_min,credits_max,page,column",
      "1,1,1,1,MATH 221,Calculus,3,3,11,1",
      "1,1,2,1,COMP SCI 6,-8 565 Introduction to Data Visualization,,,11,2",
      "1,1,3,1,MATH 222,5,,,11,2",
    )
    val check =
      ProgramItemCheck(setOf(GuideListing("MATH", 221), GuideListing("MATH", 222)), emptyMap())
    val flagged = HashMap<String, String>()
    val untitled = HashMap<String, String>()
    val programs = Programs.read(tables, archive().editions.last(), check, flagged, untitled)!!
    assertThat(programs.getValue("biology-bs-cals").first.items.map { it.subList(3, 5) })
      .containsExactly(
        listOf("[\"MATH 221\"]", "Calculus"),
        listOf("[]", "COMP SCI 6 -8 565 Introduction to Data Visualization"),
        listOf("[\"MATH 222\"]", null),
      )
      .inOrder()
    assertThat(flagged)
      .containsExactly(
        "COMP SCI 6 -8 565 Introduction to Data Visualization",
        "COMP SCI 6 is not a course",
      )
    assertThat(untitled)
      .containsExactly(
        "biology-bs-cals group 1 item 3.1",
        "MATH 222, \"5\": the title starts with \"5\"",
      )
  }

  @Test
  fun `keeps a subject holding the joiner in one code`() {
    assertThat(Programs.courses("M M & I/MICROBIO 528 & BIOCHEM 501"))
      .containsExactly("M M & I/MICROBIO 528", "BIOCHEM 501")
      .inOrder()
    assertThat(Programs.courses("M M & I 341 & M M & I 342"))
      .containsExactly("M M & I 341", "M M & I 342")
      .inOrder()
    assertThat(Programs.courses("RP & SE 300 & MATH 221"))
      .containsExactly("RP & SE 300", "MATH 221")
      .inOrder()
  }

  @Test
  fun `cites each Guide PDF's archived copy`() {
    edition("2024-25.1")
    edition("2024-25.2")
    edition("2025-26.1")
    val report = build()
    // The catalog's courses.pdf, for its courses, and undergrad.pdf, for its programs.
    assertThat(report).contains("Guide PDFs cited, each with its archived copy: 2")
    val files =
      query(output, "SELECT path, asset_url LIKE '${Archive.ASSETS_URL}%' FROM source_file")
    assertThat(files).contains(listOf("catalog/2025-26-fall/undergrad.pdf", "1"))
  }

  @Test
  fun `fails the build when a cited Guide PDF has no archived copy`() {
    edition("2024-25.1")
    edition("2024-25.2")
    edition("2025-26.1")
    archive()
    Files.delete(dir.resolve("archive/catalog/2025-26-fall/files.tsv"))
    val error =
      org.junit.jupiter.api.assertThrows<IllegalStateException> {
        build(Archive.read(dir.resolve("archive"), "c0ffee"))
      }
    assertThat(error)
      .hasMessageThat()
      .contains("catalog/2025-26-fall/undergrad.pdf: no archived copy")
  }

  @Test
  fun `writes empty tables without course-data's tables`() {
    input
      .subjects("266,COMP SCI,Computer Sciences,")
      .offerings("1252,266,200,1,Programming I,266-200,")
    Build.run(input.path, output, emptyList(), emptyList(), codesFor(input.path))
    assertThat(query(output, "SELECT count(*) FROM current_program_requirement_item"))
      .containsExactly(listOf("0"))
  }
}
