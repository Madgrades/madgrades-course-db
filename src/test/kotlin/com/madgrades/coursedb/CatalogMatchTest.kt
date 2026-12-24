package com.madgrades.coursedb

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class CatalogMatchTest {
  private fun course(number: Int, vararg offerings: Pair<Int, List<String>>) =
    Courses.group(
        offerings.map { (term, subjects) -> offering(term, number, *subjects.toTypedArray()) }
      )
      .single()

  private val abbreviations =
    mapOf(
      "266" to "COMP SCI",
      "600" to "MATH",
      "320" to "E C E",
      "224" to "CHEM",
      "544" to "L I S",
      "325" to "GEN&WS",
      "999" to "MED MICR",
    )

  private val compSci200 = course(200, 1252 to listOf("266"))
  private val crossListed = course(240, 1222 to listOf("266", "600"))
  private val oldMl = course(561, 1084 to listOf("320"))
  private val newMl = course(561, 1222 to listOf("320"))
  private val physChem = course(561, 1222 to listOf("224"))

  private val womensStudies = course(101, 1252 to listOf("325"))
  private val immunology = course(410, 1252 to listOf("224", "999"))
  private val immunologyLab = course(411, 1252 to listOf("999"))
  private val courses =
    listOf(
      compSci200,
      crossListed,
      oldMl,
      newMl,
      physChem,
      womensStudies,
      immunology,
      immunologyLab,
    )

  private val matcher = CatalogMatcher(courses, abbreviations)

  private fun match(code: String, vararg listings: Pair<String, Int>, year: Int = 2025) =
    matcher.match(CatalogEntry(code, listings.map { (s, n) -> GuideListing(s, n) }), year)

  @Test
  fun `matches a listing to the course taught under it`() {
    assertThat(match("COMP SCI 200", "COMP SCI" to 200)).isEqualTo(CatalogMatch(compSci200.id))
  }

  @Test
  fun `a cross-listing matches through any of its listings`() {
    // L I S 240 is a new cross-listing no grade report has yet; MATH 240 decides.
    assertThat(match("COMP SCI/L I S/MATH 240", "COMP SCI" to 240, "L I S" to 240, "MATH" to 240))
      .isEqualTo(CatalogMatch(crossListed.id))
    assertThat(match("L I S 240", "L I S" to 240).courseId).isNull()
  }

  @Test
  fun `a reused number matches the course taught under it by the catalog's year`() {
    assertThat(match("E C E 561", "E C E" to 561, year = 2008).courseId).isEqualTo(oldMl.id)
    assertThat(match("E C E 561", "E C E" to 561, year = 2023).courseId).isEqualTo(newMl.id)
    // Listed before it was first taught: the first course taught under it after.
    assertThat(match("E C E 561", "E C E" to 561, year = 2005).courseId).isEqualTo(oldMl.id)
  }

  @Test
  fun `a new course under a number another course used matches none`() {
    val society =
      Courses.group(listOf(Offering(1024, 550, listOf("266"), "Computers and Society"))).single()
    val matcher = CatalogMatcher(listOf(society), abbreviations)
    fun match(title: String, lastTaught: Int?, year: Int = 2026) =
      matcher.match(
        CatalogEntry("COMP SCI 550", listOf(GuideListing("COMP SCI", 550)), title, lastTaught),
        year,
      )
    assertThat(match("ALGORITHMIC GAME THEORY & LEARNING", null))
      .isEqualTo(CatalogMatch(null, "a new course under the number of \"Computers and Society\""))
    assertThat(match("ALGORITHMIC GAME THEORY & LEARNING", 1264).courseId).isNull()
    // The catalog knows the course's own last term, so this is a new title for the same course.
    assertThat(match("ETHICS OF COMPUTING", 1024).courseId).isEqualTo(society.id)
    // No last term, but the same course by its title.
    assertThat(match("COMPUTERS & SOCIETY", null).courseId).isEqualTo(society.id)
    // Listed before the course was first taught.
    assertThat(match("ETHICS OF COMPUTING", null, year = 2000).courseId).isEqualTo(society.id)
  }

  @Test
  fun `listings naming different courses match none`() {
    val result = match("CHEM/E C E 561", "CHEM" to 561, "E C E" to 561, year = 2023)
    assertThat(result.courseId).isNull()
    assertThat(result.reason).contains("different courses")
  }

  @Test
  fun `says why a code matched nothing`() {
    assertThat(match("COMP SCI 999", "COMP SCI" to 999).reason)
      .isEqualTo("no course taught as COMP SCI 999")
    assertThat(match("ZOOLOGY 101", "ZOOLOGY" to 101).reason).isEqualTo("no subject ZOOLOGY")
  }

  @Test
  fun `reads an ampersand in a subject as nothing`() {
    assertThat(match("GENWS 101", "GENWS" to 101).courseId).isEqualTo(womensStudies.id)
  }

  @Test
  fun `learns a renamed subject from the cross-listings it shares with a known one`() {
    val immunologyEntry =
      CatalogEntry("CHEM/M M I 410", listOf(GuideListing("CHEM", 410), GuideListing("M M I", 410)))
    val learned =
      CatalogMatcher.learn(courses, abbreviations, listOf(listOf(immunologyEntry) to 2025))
    assertThat(learned.aliases).containsExactly("M M I", "999")
    assertThat(
        learned.match(CatalogEntry("M M I 411", listOf(GuideListing("M M I", 411))), 2025).courseId
      )
      .isEqualTo(immunologyLab.id)
  }

  @Test
  fun `an alias cross-listings disagree on is not learned`() {
    val entries =
      listOf(
        CatalogEntry(
          "CHEM/M M I 410",
          listOf(GuideListing("CHEM", 410), GuideListing("M M I", 410)),
        ),
        CatalogEntry(
          "COMP SCI/M M I 240",
          listOf(GuideListing("COMP SCI", 240), GuideListing("M M I", 240)),
        ),
      )
    assertThat(CatalogMatcher.learn(courses, abbreviations, listOf(entries to 2025)).aliases)
      .isEmpty()
  }

  @Test
  fun `of several catalog courses matching one course, the one with its main listing keeps it`() {
    val results =
      CatalogMatcher(courses, abbreviations, mapOf(crossListed.id to Listing("600", 240)))
        .matchAll(
          listOf(
            CatalogEntry("COMP SCI 240", listOf(GuideListing("COMP SCI", 240))),
            CatalogEntry("MATH 240", listOf(GuideListing("MATH", 240))),
          ),
          2025,
        )
    assertThat(results.getValue("MATH 240").courseId).isEqualTo(crossListed.id)
    assertThat(results.getValue("COMP SCI 240").reason)
      .isEqualTo("MATH 240 has the course's main listing")
  }

  @Test
  fun `two catalog courses matching one course both stay unmatched`() {
    val results =
      matcher.matchAll(
        listOf(
          CatalogEntry("COMP SCI 200", listOf(GuideListing("COMP SCI", 200))),
          CatalogEntry("COMP SCI/MATH 240", listOf(GuideListing("COMP SCI", 240))),
          CatalogEntry("MATH 240", listOf(GuideListing("MATH", 240))),
        ),
        2025,
      )
    assertThat(results.getValue("COMP SCI 200").courseId).isEqualTo(compSci200.id)
    assertThat(results.getValue("MATH 240").courseId).isNull()
    assertThat(results.getValue("MATH 240").reason)
      .isEqualTo("COMP SCI/MATH 240 and MATH 240 match the same course")
    assertThat(results.getValue("COMP SCI/MATH 240").courseId).isNull()
  }
}
