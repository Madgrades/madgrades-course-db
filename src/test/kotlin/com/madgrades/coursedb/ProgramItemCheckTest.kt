package com.madgrades.coursedb

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class ProgramItemCheckTest {
  private val known =
    setOf(
      GuideListing("COMP SCI", 565),
      GuideListing("COMP SCI", 567),
      GuideListing("B M I", 567),
      GuideListing("M M & I", 528),
      GuideListing("MICROBIO", 528),
      GuideListing("ART HIST", 350),
    )
  private val titles =
    mapOf(GuideListing("ART HIST", 350) to setOf("19th Century Painting in Europe"))

  private fun flag(courses: List<String>, title: String?) =
    ProgramItemCheck(known, titles).flag(courses, title)

  @Test
  fun `a course and a cross-listing each of whose subjects lists the number pass`() {
    assertThat(flag(listOf("COMP SCI 565"), "Introduction to Data Visualization")).isNull()
    assertThat(flag(listOf("COMP SCI/B M I 567"), "Biomedical Image Analysis")).isNull()
    assertThat(flag(listOf("M M & I/MICROBIO 528"), "Immunology")).isNull()
  }

  @Test
  fun `stray digits read as a course number are flagged`() {
    assertThat(flag(listOf("COMP SCI 6"), "-8 565 Introduction to Data Visualization"))
      .isEqualTo("COMP SCI 6 is not a course")
  }

  @Test
  fun `two codes run together are flagged`() {
    assertThat(flag(listOf("COMP SCI COMP SCI/B M I 567"), "Biomedical Image Analysis"))
      .isEqualTo("COMP SCI COMP SCI 567 is not a course")
  }

  @Test
  fun `a title starting with a digit or punctuation is flagged unless the catalog's does`() {
    assertThat(flag(listOf("COMP SCI 565"), "565 Introduction to Data Visualization"))
      .isEqualTo("the title starts with \"5\"")
    assertThat(flag(listOf("COMP SCI 565"), ", or COMP SCI 567"))
      .isEqualTo("the title starts with \",\"")
    assertThat(flag(listOf("ART HIST 350"), "19th Century Painting in Europe")).isNull()
    assertThat(flag(listOf("COMP SCI 565"), null)).isNull()
  }

  @Test
  fun `a code that isn't one, or a cross-listing with one unknown subject, is flagged`() {
    assertThat(flag(listOf("ST"), "Topics")).isEqualTo("ST is not a course code")
    assertThat(flag(listOf("COMP SCI/MATH 567"), "Biomedical Image Analysis"))
      .isEqualTo("MATH 567 is not a course")
  }

  @Test
  fun `tells a wrong code from a wrong title`() {
    val check = ProgramItemCheck(known, titles)
    assertThat(check.codes(listOf("COMP SCI 565"))).isNull()
    assertThat(check.title(listOf("COMP SCI 565"), "5")).isEqualTo("the title starts with \"5\"")
    assertThat(check.codes(listOf("COMP SCI 6"))).isEqualTo("COMP SCI 6 is not a course")
  }
}
