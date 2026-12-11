package com.madgrades.coursedb

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class PeriodsTest {
  @Test
  fun `a term's academic year ends with the summer after it`() {
    assertThat(Periods.academicYearOf(1252)).isEqualTo("ay:2024-25")
    assertThat(Periods.academicYearOf(1254)).isEqualTo("ay:2024-25")
    assertThat(Periods.academicYearOf(1256)).isEqualTo("ay:2024-25")
    assertThat(Periods.academicYearOf(1002)).isEqualTo("ay:1999-00")
  }

  @Test
  fun `an academic year holds its fall, spring and summer`() {
    assertThat(Periods.termCodes(2024)).containsExactly(1252, 1254, 1256).inOrder()
    assertThat(Periods.yearStart("ay:2024-25")).isEqualTo(2024)
    assertThat(Periods.yearStart("ay:1999-00")).isEqualTo(1999)
    assertThat(Periods.yearStart("term:1252")).isNull()
    assertThrows(IllegalArgumentException::class.java) { Periods.yearStart("ay:2024-26") }
  }

  @Test
  fun `generates each year's period and its terms'`() {
    val periods = Periods.forYears(setOf(2024))
    assertThat(periods)
      .containsExactly(
        Period("ay:2024-25", "academic_year", "2024-25", "2024-09-01", "2025-08-31", null, null),
        Period("term:1252", "term", "Fall 2024", "2024-09-01", "2024-12-31", 1252, "ay:2024-25"),
        Period("term:1254", "term", "Spring 2025", "2025-01-01", "2025-05-31", 1254, "ay:2024-25"),
        Period("term:1256", "term", "Summer 2025", "2025-06-01", "2025-08-31", 1256, "ay:2024-25"),
      )
      .inOrder()
  }

  @Test
  fun `term periods are named by code`() {
    assertThat(Periods.termId(1262)).isEqualTo("term:1262")
    assertThat(Periods.yearsOf(listOf("term:1262", "ay:2017-18", "term:1074")))
      .containsExactly(2025, 2017, 2006)
  }
}
