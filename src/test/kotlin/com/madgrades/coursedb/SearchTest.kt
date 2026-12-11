package com.madgrades.coursedb

import com.google.common.truth.Truth.assertThat
import java.nio.file.Path
import java.sql.Connection
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class SearchTest {
  @TempDir lateinit var dir: Path

  private val input by lazy {
    CourseDataDb(dir.resolve("course-data.sqlite"))
      .subjects(
        "266,COMP SCI,COMPUTER SCIENCES,",
        "320,E C E,ELECTRICAL AND COMPUTER ENGINEERING,",
        "600,MATH,MATHEMATICS,",
        "448,HISTORY,HISTORY,",
      )
  }
  private var db: Connection? = null

  @AfterEach fun close() = db?.close() ?: Unit

  /** Builds from [input] and opens a [Search] of the result, mapping IDs back to names. */
  private fun search(catalog: Catalog = Catalog()): Search {
    val output = dir.resolve("madgrades.sqlite")
    Build.run(
      input.path,
      output,
      emptyList(),
      emptyList(),
      codesFor(input.path),
      Synonyms(listOf(listOf("ii", "2", "two"), listOf("intro", "introduction"))),
      Synonyms(listOf(listOf("James", "Jim"), listOf("Gary", "Gar"))),
      catalog = catalog,
    )
    db = CourseDataDb.open(output)
    return Search(db!!)
  }

  private fun titles(ids: List<String>) = ids.map { id ->
    rows(db!!, "SELECT title FROM courses WHERE course_id = '$id'").single()[0]
  }

  private fun names(ids: List<String>, table: String, column: String, idColumn: String) =
    ids.map { id ->
      rows(db!!, "SELECT $column FROM $table WHERE $idColumn = '$id'").single()[0]
    }

  @Test
  fun `finds a course by its subject's initials and number`() {
    input.offerings(
      "1222,266,300,1,Programming II,266-300,",
      "1222,448,300,1,History at Work,448-300,",
      "1222,266,400,1,Programming III,266-400,",
    )
    val search = search()

    assertThat(titles(search.courses("cs 300")).first()).isEqualTo("Programming II")
  }

  @Test
  fun `splits a word from the number it's attached to`() {
    input.offerings("1222,600,340,1,Linear Algebra,600-340,", "1222,448,340,1,Rome,448-340,")
    val search = search()

    assertThat(titles(search.courses("math340")).first()).isEqualTo("Linear Algebra")
  }

  @Test
  fun `finds a subject's abbreviation without its spaces`() {
    input.offerings("1222,320,252,1,Intro to Computer Engineering,320-252,")
    val search = search()

    assertThat(titles(search.courses("ece"))).containsExactly("Intro to Computer Engineering")
  }

  @Test
  fun `finds titles by the start of their words, whole words first`() {
    input.offerings("1222,600,221,1,Calculus,600-221,", "1222,600,222,1,Calc Lab,600-222,")
    val search = search()

    assertThat(titles(search.courses("calc"))).containsExactly("Calc Lab", "Calculus").inOrder()
  }

  @Test
  fun `finds titles by their synonyms, ranking the words themselves higher`() {
    input.offerings(
      "1222,600,222,1,Calculus II,600-222,",
      "1222,600,223,1,Calculus 2,600-223,",
      "1222,600,221,1,Calculus 1,600-221,",
    )
    val search = search()

    assertThat(titles(search.courses("calculus 2")))
      .containsExactly("Calculus 2", "Calculus II", "Calculus 1")
      .inOrder()
  }

  @Test
  fun `counts a word once however many of a course's titles have it`() {
    input.offerings(
      "1222,600,211,1,Calculus,600-211,",
      "1224,600,211,1,Survey of Calculus,600-211,",
      "1232,600,211,1,Survey of Calculus 1,600-211,",
      "1222,600,222,1,Calculus II,600-222,",
    )
    val search = search()

    assertThat(titles(search.courses("calculus ii")).first()).isEqualTo("Calculus II")
  }

  @Test
  fun `ranks courses that more students took higher among equal matches`() {
    input
      .offerings("1222,448,101,1,World History,448-101,", "1222,448,102,1,World History,448-102,")
      .grades("1222,448,102,001,10,0,0,0,0,0,0")
    val search = search()

    val first = search.courses("world history").first()
    assertThat(rows(db!!, "SELECT course_number FROM courses WHERE course_id = '$first'"))
      .containsExactly(listOf("102"))
  }

  @Test
  fun `numbers each course's search row as its totals row`() {
    input.offerings(
      "1222,600,222,1,Calculus II,600-222,",
      "1222,448,101,1,World History,448-101,",
      "1222,600,221,1,Calculus,600-221,",
    )
    search()

    assertThat(
        rows(
          db!!,
          "SELECT count(*) FROM course_search s " +
            "LEFT JOIN course_grades g ON g.rowid = s.rowid WHERE g.course_id IS s.course_id",
        )
      )
      .containsExactly(listOf("3"))
  }

  @Test
  fun `corrects typos when a query finds few results`() {
    input.offerings("1222,600,221,1,Calculus,600-221,")
    val search = search()

    assertThat(titles(search.courses("calculs"))).containsExactly("Calculus")
  }

  @Test
  fun `doesn't correct typos when a query finds enough results`() {
    input.offerings(
      *Array(5) { "1222,448,10$it,1,Topics,448-10$it," },
      "1222,448,200,1,Tropics,448-200,",
    )
    val search = search()

    assertThat(titles(search.courses("topics"))).doesNotContain("Tropics")
    assertThat(titles(search.courses("tropic"))).containsExactly("Tropics")
  }

  @Test
  fun `finds nothing for a query without words`() {
    input.offerings("1222,600,221,1,Calculus,600-221,")

    assertThat(search().courses(" &! ")).isEmpty()
  }

  @Test
  fun `finds instructors by all of a query's words, and their nicknames`() {
    input.instructors("1,JAMES SMITH", "2,JAMES BROWN", "3,GARY DAHL")
    val search = search()

    assertThat(names(search.instructors("jim smith"), "instructors", "name", "instructor_id"))
      .containsExactly("JAMES SMITH")
    assertThat(names(search.instructors("gery dahl"), "instructors", "name", "instructor_id"))
      .containsExactly("GARY DAHL")
  }

  @Test
  fun `finds subjects by abbreviation, name or initials`() {
    input.offerings("1222,266,300,1,Programming II,266-300,")
    val search = search()

    assertThat(search.subjects("comp sci")).containsExactly("266")
    assertThat(search.subjects("compsci")).containsExactly("266")
    assertThat(search.subjects("computer")).containsExactly("266", "320")
    assertThat(search.subjects("cs")).containsExactly("266")
  }

  @Test
  fun `finds courses and subjects by their full names and their reports' names`() {
    input.offerings("1222,600,234,1,Calc--Functns of Variables,600-234,")
    val search =
      search(
        Catalog(
          courseTitles = mapOf(Listing("600", 234) to "Calculus--Functions of Several Variables"),
          subjectNamesByAbbreviation = mapOf("E C E" to "Electrical and Computer Engineering"),
          subjectNamesByCode = mapOf("448" to "History and Historiography"),
        )
      )

    assertThat(titles(search.courses("several"))).containsExactly("Calc--Functns of Variables")
    assertThat(titles(search.courses("functns"))).containsExactly("Calc--Functns of Variables")
    assertThat(search.subjects("historiography")).containsExactly("448")
    assertThat(search.subjects("history")).containsExactly("448")
    assertThat(search.subjects("electrical")).containsExactly("320")
  }

  @Test
  fun `tells words one typo apart`() {
    assertThat(Search.oneTypoApart("calculs", "calculus")).isTrue()
    assertThat(Search.oneTypoApart("calculuss", "calculus")).isTrue()
    assertThat(Search.oneTypoApart("calcalus", "calculus")).isTrue()
    assertThat(Search.oneTypoApart("calcluus", "calculus")).isTrue()
    assertThat(Search.oneTypoApart("calculus", "calculus")).isFalse()
    assertThat(Search.oneTypoApart("calcls", "calculus")).isFalse()
    assertThat(Search.oneTypoApart("cslculis", "calculus")).isFalse()
  }

  @Test
  fun `writes the synonyms a text's words have and it lacks`() {
    val synonyms = Synonyms(listOf(listOf("ii", " 2", " two"), listOf("ii", "second")))

    assertThat(synonyms.aliases("Calculus II")).isEqualTo("2 second two")
    assertThat(synonyms.aliases("Calculus II, 2")).isEqualTo("second two")
  }
}
