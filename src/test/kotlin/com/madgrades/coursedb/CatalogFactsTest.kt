package com.madgrades.coursedb

import com.google.common.truth.Truth.assertThat
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir

class CatalogFactsTest {
  @TempDir lateinit var dir: Path

  private val input by lazy { CourseDataDb(dir.resolve("course-data.sqlite")) }
  private val output by lazy { dir.resolve("madgrades.sqlite") }
  private val history by lazy { dir.resolve("history.sqlite") }
  private val unmatched by lazy { dir.resolve("unmatched.csv") }
  private val clean by lazy { dir.resolve("tables") }

  private fun query(path: Path, sql: String) = CourseDataDb.open(path).use { rows(it, sql) }

  /** A catalog course: code, description, requisites and their status. */
  private data class Entry(
    val code: String,
    val description: String,
    val requisites: String = "",
    val status: String = "none",
    val page: Int = 1,
    val tree: String? = null,
    val designations: List<String> = emptyList(),
    val credits: Pair<Int, Int> = 3 to 3,
  )

  private val editionIds =
    mapOf(
      "2024-25.1" to "guide-catalog:ay:2024-25:1",
      "2024-25.2" to "guide-catalog:ay:2024-25:2",
      "2025-26.1" to "guide-catalog:ay:2025-26:1",
    )

  private fun csv(vararg fields: String) =
    fields.joinToString(",") { "\"" + it.replace("\"", "\"\"") + "\"" }

  /** An edition's catalog tables, as course-data's normalize writes them. */
  private fun edition(name: String, vararg entries: Entry) {
    val id = editionIds.getValue(name)
    val period = "ay:" + name.substringBefore('.')
    fun table(table: String, header: String, rows: List<String>) {
      val file = clean.resolve(table).resolve("$name.csv")
      Files.createDirectories(file.parent)
      Files.write(
        file,
        listOf("edition_id,period_id,$header") + rows.map { "${csv(id, period)},$it" },
      )
    }
    table(
      "catalog_course",
      "code,title,credits_min,credits_max,description,requisites,requisite_status,repeatable," +
        "last_taught_term,page,column,learning_outcomes",
      entries.map {
        csv(
          it.code,
          "TITLE OF ${it.code}",
          "${it.credits.first}",
          "${it.credits.second}",
          it.description,
          it.requisites,
          it.status,
          "No",
          // A term the catalog and the course agree on, so the made-up title doesn't matter.
          "1002",
          "${it.page}",
          "2",
          "1. Learn",
        )
      },
    )
    table(
      "catalog_listing",
      "code,subject,number",
      entries.flatMap { e ->
        val number = e.code.substringAfterLast(' ')
        e.code.substringBeforeLast(' ').split('/').map { csv(e.code, it, number) }
      },
    )
    table(
      "catalog_requisite",
      "code,text,status,tree,exclusions",
      entries
        .filter { it.requisites.isNotEmpty() }
        .map {
          val tree =
            it.tree
              ?: if (it.status == "full") """{"type":"course","code":"${it.requisites}"}""" else ""
          csv(it.code, it.requisites, it.status, tree, "[]")
        },
    )
    table(
      "catalog_requisite_edge",
      "code,required_code,kind",
      entries.filter { it.status == "full" }.map { csv(it.code, it.requisites, "required") },
    )
    // Each designation is "category|value", or "category|value|some" for some sections only.
    table(
      "catalog_designation",
      "code,category,value,designation_code,section_specific",
      entries.flatMap { e ->
        e.designations.map {
          val parts = it.split('|')
          csv(e.code, parts[0], parts[1], "", "${parts.size > 2}")
        }
      },
    )
  }

  private fun archive(): Archive {
    val root = Files.createDirectories(dir.resolve("archive/manifest"))
    Files.writeString(
      dir.resolve("archive/sources.textproto"),
      "source { id: \"guide-catalog\" publisher: \"Guide\" landing_url: \"https://guide.wisc.edu/\" policy: \"latest\" }",
    )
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

  private fun row(seq: Int, key: String, n: Int, path: String, supersedes: String) =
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

  private fun build() =
    Build.run(
      input.path,
      output,
      emptyList(),
      emptyList(),
      codesFor(input.path),
      archive = archive(),
      sourceTables = clean,
      history = history,
      catalogUnmatched = unmatched,
    )

  private fun courses() {
    input
      .subjects("266,COMP SCI,Computer Sciences,", "600,MATH,Mathematics,")
      .offerings(
        "1252,266,200,1,Programming I,266-200,",
        "1262,266,200,1,Programming I,266-200,",
        "1244,600,100,1,Old Math,600-100,",
      )
  }

  @Test
  fun `serves the latest year's catalog and keeps the rest as history`() {
    courses()
    edition("2024-25.1", Entry("COMP SCI 200", "A", "MATH 96", "full"), Entry("MATH 100", "O"))
    edition("2024-25.2", Entry("COMP SCI 200", "A2", "MATH 96", "full"), Entry("MATH 100", "O"))
    edition(
      "2025-26.1",
      Entry("COMP SCI 200", "A2", "MATH 96", "full"),
      Entry("COMP SCI 999", "New"),
    )
    val report = build()

    assertThat(
        query(
          output,
          "SELECT catalog_code, period_id, text, learning_outcomes, recorded_seq FROM current_course_description",
        )
      )
      .containsExactly(listOf("COMP SCI 200", "ay:2025-26", "A2", "1. Learn", "3"))
    assertThat(
        query(
          output,
          "SELECT period_id, text, tree, status, recorded_seq FROM current_course_requisite",
        )
      )
      .containsExactly(
        listOf("ay:2025-26", "MATH 96", """{"type":"course","code":"MATH 96"}""", "full", "3")
      )
    assertThat(query(output, "SELECT name FROM sqlite_master WHERE name LIKE '%history%'"))
      .isEmpty()
    assertThat(query(output, "SELECT seq, path FROM source_file ORDER BY seq"))
      .containsExactly(
        listOf("1", "catalog/2024-25-fall/courses.pdf"),
        listOf("2", "catalog/2024-25-spring/courses.pdf"),
        listOf("3", "catalog/2025-26-fall/courses.pdf"),
      )
      .inOrder()

    assertThat(
        query(
          history,
          "SELECT text, period_id, recorded_seq, superseded_seq FROM course_description_history " +
            "ORDER BY recorded_seq, text",
        )
      )
      .containsExactly(
        listOf("A", "ay:2024-25", "1", "2"),
        listOf("O", "ay:2024-25", "1", "3"),
        listOf("A2", "ay:2024-25", "2", "3"),
      )
      .inOrder()
    assertThat(query(history, "SELECT count(*) FROM course_description_all"))
      .containsExactly(listOf("4"))
    assertThat(query(history, "SELECT count(*) FROM source_edition")).containsExactly(listOf("3"))

    assertThat(Files.readAllLines(unmatched))
      .containsExactly(
        "edition_id,code,reason",
        "guide-catalog:ay:2025-26:1,COMP SCI 999,no course taught as COMP SCI 999",
      )
    assertThat(report).contains("guide-catalog:ay:2025-26:1: 1 of 2 courses matched (50.0%)")
    assertThat(report).contains("guide-catalog:ay:2025-26:1: requisites read in full for 100.0%")
  }

  @Test
  fun `indexes each course's current description as its search row`() {
    courses()
    edition("2024-25.1", Entry("COMP SCI 200", "Learn to program"), Entry("MATH 100", "Count"))
    edition("2024-25.2", Entry("COMP SCI 200", "Learn to program"), Entry("MATH 100", "Count"))
    edition("2025-26.1", Entry("COMP SCI 200", "Learn to program"), Entry("MATH 100", ""))
    build()

    assertThat(
        query(
          output,
          "SELECT c.course_number FROM course_description_search d " +
            "JOIN course_search s ON s.rowid = d.rowid JOIN courses c ON c.course_id = s.course_id " +
            "WHERE course_description_search MATCH 'program*' AND d.course_id = s.course_id",
        )
      )
      .containsExactly(listOf("200"))
    assertThat(query(output, "SELECT count(*) FROM course_description_search"))
      .containsExactly(listOf("1"))
  }

  @Test
  fun `cites the newest edition printing each fact, without a version for a move`() {
    courses()
    edition("2024-25.1", Entry("COMP SCI 200", "A", "MATH 96", "full", page = 10))
    edition("2024-25.2", Entry("COMP SCI 200", "A", "MATH 96", "full", page = 12))
    edition("2025-26.1", Entry("COMP SCI 200", "A", "MATH 96", "full", page = 14))
    build()

    assertThat(
        query(
          output,
          "SELECT r.source_page, r.source_column, f.path FROM current_course_requisite r " +
            "JOIN source_file f USING (source_file_id)",
        )
      )
      .containsExactly(listOf("14", "2", "catalog/2025-26-fall/courses.pdf"))
    assertThat(query(output, "SELECT source_page FROM current_course_description"))
      .containsExactly(listOf("14"))
    assertThat(
        query(
          history,
          "SELECT source_page, recorded_seq, superseded_seq FROM course_requisite_history",
        )
      )
      .containsExactly(listOf("12", "1", "3"))
  }

  @Test
  fun `tells a rewording from a change in the parsed requisite`() {
    courses()
    fun tree(code: String, printed: String) =
      """{"type":"course","code":"$code","printed":"$printed"}"""
    edition(
      "2024-25.1",
      Entry("COMP SCI 200", "A", "MATH 96", "full", tree = tree("MATH 96", "MATH 96")),
    )
    edition(
      "2024-25.2",
      Entry("COMP SCI 200", "A", "Math 96", "full", tree = tree("MATH 96", "Math 96")),
    )
    edition(
      "2025-26.1",
      Entry("COMP SCI 200", "A", "MATH 97", "full", tree = tree("MATH 97", "MATH 97")),
    )
    build()

    assertThat(
        query(output, "SELECT text, recorded_seq, tree_since_seq FROM current_course_requisite")
      )
      .containsExactly(listOf("MATH 97", "3", "3"))
    assertThat(
        query(
          history,
          "SELECT text, recorded_seq, tree_since_seq FROM course_requisite_history ORDER BY recorded_seq",
        )
      )
      .containsExactly(listOf("MATH 96", "1", "1"), listOf("Math 96", "2", "1"))
      .inOrder()
  }

  @Test
  fun `links each current requisite to the courses it needs`() {
    input
      .subjects("266,COMP SCI,Computer Sciences,", "600,MATH,Mathematics,")
      .offerings(
        "1262,266,200,1,Programming I,266-200,",
        "1262,600,100,1,Math,600-100,",
      )
    edition("2024-25.1", Entry("COMP SCI 200", "A"))
    edition("2024-25.2", Entry("COMP SCI 200", "A"))
    edition(
      "2025-26.1",
      Entry("COMP SCI 200", "A", "MATH 100", "full"),
      Entry("MATH 100", "M", "MATH 1", "full"),
    )
    val report = build()

    assertThat(
        query(
          output,
          "SELECT d.catalog_code, r.catalog_code, e.kind FROM current_course_requisite_edge e " +
            "JOIN current_course_description d USING (course_id) " +
            "JOIN current_course_description r ON r.course_id = e.required_course_id",
        )
      )
      .containsExactly(listOf("COMP SCI 200", "MATH 100", "required"))
    assertThat(report)
      .contains("guide-catalog:ay:2025-26:1: 1 of 2 requisite edges resolved to two courses")
  }

  @Test
  fun `serves the newest designations in printed order and keeps older lines as history`() {
    courses()
    val older = listOf("Breadth|Humanities", "Level|Elementary")
    edition("2024-25.1", Entry("COMP SCI 200", "A", designations = older))
    edition("2024-25.2", Entry("COMP SCI 200", "A", designations = older))
    edition(
      "2025-26.1",
      Entry(
        "COMP SCI 200",
        "A",
        page = 7,
        designations =
          listOf(
            "Level|Intermediate",
            "Comm QR|Quantitative Reasoning A",
            "Honors|Honors Optional (%)|some",
          ),
      ),
    )
    build()

    assertThat(
        query(
          output,
          "SELECT position, period_id, category, value, section_specific, source_page, recorded_seq " +
            "FROM current_course_designation ORDER BY position",
        )
      )
      .containsExactly(
        listOf("0", "ay:2025-26", "Level", "Intermediate", "0", "7", "3"),
        listOf("1", "ay:2025-26", "Comm QR", "Quantitative Reasoning A", "0", "7", "3"),
        listOf("2", "ay:2025-26", "Honors", "Honors Optional (%)", "1", "7", "3"),
      )
      .inOrder()
    assertThat(
        query(
          history,
          "SELECT position, value, recorded_seq, superseded_seq FROM course_designation_history " +
            "ORDER BY position",
        )
      )
      .containsExactly(listOf("0", "Humanities", "1", "3"), listOf("1", "Elementary", "1", "3"))
      .inOrder()
    assertThat(query(history, "SELECT count(*) FROM course_designation_all"))
      .containsExactly(listOf("5"))
  }

  @Test
  fun `serves the newest credits and keeps older ones as history`() {
    courses()
    edition("2024-25.1", Entry("COMP SCI 200", "A", credits = 3 to 3))
    edition("2024-25.2", Entry("COMP SCI 200", "A", credits = 3 to 3))
    edition("2025-26.1", Entry("COMP SCI 200", "A", page = 7, credits = 1 to 4))
    build()

    assertThat(
        query(
          output,
          "SELECT period_id, credits_min, credits_max, source_page, recorded_seq " +
            "FROM current_course_credits",
        )
      )
      .containsExactly(listOf("ay:2025-26", "1", "4", "7", "3"))
    assertThat(
        query(
          history,
          "SELECT credits_min, credits_max, recorded_seq, superseded_seq FROM course_credits_history",
        )
      )
      .containsExactly(listOf("3", "3", "1", "3"))
  }

  @Test
  fun `leaves out designations of courses it can't match`() {
    courses()
    edition("2024-25.1", Entry("COMP SCI 200", "A"))
    edition("2024-25.2", Entry("COMP SCI 200", "A"))
    edition("2025-26.1", Entry("COMP SCI 999", "New", designations = listOf("Level|Advanced")))
    build()

    assertThat(query(output, "SELECT count(*) FROM current_course_designation"))
      .containsExactly(listOf("0"))
  }

  /** COMP SCI 240 and MATH 240, one course cross-listed under both, then catalog entries. */
  private fun crossListed(
    computing: List<String>,
    math: List<String>,
    earlier: List<String> = emptyList(),
    credits: Pair<Pair<Int, Int>, Pair<Int, Int>> = (3 to 3) to (3 to 3),
  ): String {
    input
      .subjects("266,COMP SCI,Computer Sciences,", "600,MATH,Mathematics,")
      .offerings("1252,266,240,1,Discrete,266-240,", "1252,600,240,1,Discrete,266-240,")
    edition("2024-25.1", Entry("COMP SCI 240", "A", designations = earlier))
    edition("2024-25.2", Entry("COMP SCI 240", "A", designations = earlier))
    edition(
      "2025-26.1",
      Entry("COMP SCI 240", "C", designations = computing, credits = credits.first),
      Entry("MATH 240", "M", designations = math, credits = credits.second),
    )
    return build()
  }

  @Test
  fun `gives no designations to a course whose listings' catalog entries disagree`() {
    val report =
      crossListed(
        listOf("Breadth|Natural Science"),
        listOf("Breadth|Humanities"),
        earlier = listOf("Breadth|Natural Science"),
      )

    assertThat(query(output, "SELECT count(*) FROM current_course_designation"))
      .containsExactly(listOf("0"))
    // Designations disagreeing leaves the credits, which agree, alone.
    assertThat(query(output, "SELECT credits_min, credits_max FROM current_course_credits"))
      .containsExactly(listOf("3", "3"))
    // The line from the year the entries agreed stays in the history.
    assertThat(query(history, "SELECT value, recorded_seq FROM course_designation_history"))
      .containsExactly(listOf("Natural Science", "1"))
    assertThat(query(output, "SELECT catalog_code FROM current_course_description"))
      .containsExactly(listOf("COMP SCI 240"))
    assertThat(report)
      .contains(
        "Courses without designations because their listings' catalog entries disagree: 1 " +
          "(COMP SCI 240 and MATH 240)"
      )
  }

  @Test
  fun `gives no credits to a course whose listings' catalog entries print different ones`() {
    val report = crossListed(emptyList(), emptyList(), credits = (3 to 3) to (4 to 4))

    assertThat(query(output, "SELECT count(*) FROM current_course_credits"))
      .containsExactly(listOf("0"))
    // Credits disagreeing leaves the designations, which agree, alone.
    assertThat(report)
      .contains(
        "Courses without designations because their listings' catalog entries disagree: 0\n"
      )
    assertThat(report)
      .contains(
        "Courses without credits because their listings' catalog entries disagree: 1 " +
          "(COMP SCI 240 and MATH 240)"
      )
  }

  @Test
  fun `keeps the credits a cross-listed course's catalog entries agree on`() {
    crossListed(emptyList(), emptyList(), credits = (2 to 3) to (2 to 3))

    assertThat(
        query(
          output,
          "SELECT d.catalog_code, c.credits_min, c.credits_max FROM current_course_credits c " +
            "JOIN current_course_description d USING (course_id)",
        )
      )
      .containsExactly(listOf("COMP SCI 240", "2", "3"))
  }

  @Test
  fun `counts an entry without designations as disagreeing with one that has them`() {
    crossListed(emptyList(), listOf("Level|Advanced"))

    assertThat(query(output, "SELECT count(*) FROM current_course_designation"))
      .containsExactly(listOf("0"))
  }

  @Test
  fun `keeps the designations its listings' catalog entries agree on, cited from its main listing`() {
    val report = crossListed(listOf("Level|Advanced"), listOf("Level|Advanced"))

    assertThat(
        query(
          output,
          "SELECT d.catalog_code, g.value FROM current_course_designation g " +
            "JOIN current_course_description d USING (course_id)",
        )
      )
      .containsExactly(listOf("COMP SCI 240", "Advanced"))
    assertThat(report)
      .contains(
        "Courses without designations because their listings' catalog entries disagree: 0\n"
      )
  }

  @Test
  fun `fails when a course cites a catalog entry printing none of its listings`() {
    // Cross-listed as COMP SCI 240 in 2024-25, then only MATH 240: its one catalog entry, COMP
    // SCI 240, matches it through the old listing, which its page no longer shows.
    input
      .subjects("266,COMP SCI,Computer Sciences,", "600,MATH,Mathematics,")
      .offerings(
        "1244,266,240,1,Discrete,266-240,",
        "1244,600,240,1,Discrete,266-240,",
        "1262,600,240,1,Discrete,600-240,",
      )
    edition("2024-25.1", Entry("COMP SCI 240", "A"))
    edition("2024-25.2", Entry("COMP SCI 240", "A"))
    edition("2025-26.1", Entry("COMP SCI 240", "A", designations = listOf("Level|Advanced")))

    val error = assertThrows<IllegalStateException> { build() }
    assertThat(error)
      .hasMessageThat()
      .contains("Catalog entries cited for a course none of whose listings they print:")
    assertThat(error)
      .hasMessageThat()
      .contains("COMP SCI 240 cited for the course listed as [MATH 240]")
  }

  @Test
  fun `fails when requisite coverage drops more than 2 points from the edition before`() {
    courses()
    edition(
      "2024-25.1",
      Entry("COMP SCI 200", "A", "MATH 96", "full"),
      Entry("MATH 100", "O", "X", "full"),
    )
    edition(
      "2024-25.2",
      Entry("COMP SCI 200", "A", "MATH 96", "full"),
      Entry("MATH 100", "O", "X", "full"),
    )
    edition(
      "2025-26.1",
      Entry("COMP SCI 200", "A", "MATH 96", "full"),
      Entry("MATH 100", "O", "X", "unparsed"),
    )
    val e = assertThrows<IllegalStateException> { build() }
    assertThat(e)
      .hasMessageThat()
      .contains("guide-catalog:ay:2025-26:1 reads 50.0% of requisites in full, down from 100.0%")
  }

  @Test
  fun `fails when an edition on the chain has no clean tables`() {
    courses()
    edition("2024-25.1", Entry("COMP SCI 200", "A"))
    edition("2025-26.1", Entry("COMP SCI 200", "A"))
    val e = assertThrows<IllegalArgumentException> { build() }
    assertThat(e).hasMessageThat().contains("2024-25.2.csv")
  }
}
