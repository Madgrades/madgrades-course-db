package com.madgrades.coursedb

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class CasingTest {
  private val casing =
    Casing(
      listOf(
        "Introduction to Organic Chemistry",
        "Chemistry of HIV and AIDS",
        "Principles of Chemistry",
        "CHEMISTRY OF EVERYTHING",
        "Women's Studies",
      ),
      listOf("Covers vector calculus. Uses MATLAB and Vector spaces, with vector fields."),
    )

  @Test
  fun `capitalizes words but small ones, keeping acronyms as titles write them`() {
    assertThat(casing.of("INTRODUCTION TO CHEMISTRY")).isEqualTo("Introduction to Chemistry")
    assertThat(casing.of("THE CHEMISTRY OF ORGANIC")).isEqualTo("The Chemistry of Organic")
    assertThat(casing.of("CHEMISTRY OF HIV")).isEqualTo("Chemistry of HIV")
    assertThat(casing.of("WOMEN'S STUDIES")).isEqualTo("Women's Studies")
  }

  @Test
  fun `knows words from descriptions, keeping their other capitals`() {
    assertThat(casing.of("VECTOR CHEMISTRY")).isEqualTo("Vector Chemistry")
    assertThat(casing.of("CHEMISTRY OF MATLAB")).isEqualTo("Chemistry of MATLAB")
  }

  @Test
  fun `writes words as the course's own titles do`() {
    assertThat(casing.of("SEED CHEMISTRY", listOf("Seminar: Seed Chemistry (SEED)")))
      .isEqualTo("SEED Chemistry")
    assertThat(casing.of("HIV CHEMISTRY", listOf("Hiv Chemistry"))).isEqualTo("Hiv Chemistry")
  }

  @Test
  fun `keeps numbers with their letters, and letters after a slash`() {
    assertThat(casing.of("20TH CENTURY CHEMISTRY/S")).isNull()
    assertThat(
        Casing(listOf("Art of the 20th Century", "Chemistry")).of("20TH CENTURY CHEMISTRY/S")
      )
      .isEqualTo("20th Century Chemistry/s")
  }

  @Test
  fun `capitalizes a small word first, last, after a colon or a hyphen`() {
    assertThat(casing.of("CHEMISTRY-THE INTRODUCTION TO"))
      .isEqualTo("Chemistry-The Introduction To")
  }

  @Test
  fun `capitalizes a small word after a colon`() {
    assertThat(casing.of("CHEMISTRY: THE INTRODUCTION")).isEqualTo("Chemistry: The Introduction")
  }

  @Test
  fun `has no case for a word nothing writes, or only titles in capitals`() {
    assertThat(casing.of("INTRODUCTION TO ZORPS")).isNull()
    assertThat(casing.of("CHEMISTRY OF EVERYTHING")).isNull()
  }
}
