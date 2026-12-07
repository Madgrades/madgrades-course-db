package com.madgrades.coursedb

import com.google.common.truth.Truth.assertThat
import java.util.UUID
import org.junit.jupiter.api.Test

/** Pins the formulas to IDs in production, which the site links to. */
class LegacyIdsTest {

  @Test
  fun `an offering's ID matches production`() {
    assertThat(LegacyIds.offering(1222, 561, listOf("266", "320")))
      .isEqualTo(UUID.fromString("f6f2270e-7926-34b1-b0b0-bbc03d37a859"))
  }

  @Test
  fun `an offering's ID doesn't depend on the order of its subjects`() {
    assertThat(LegacyIds.offering(1222, 561, listOf("320", "266")))
      .isEqualTo(LegacyIds.offering(1222, 561, listOf("266", "320")))
  }

  @Test
  fun `a course's ID matches production`() {
    assertThat(LegacyIds.course(561, UUID.fromString("242b25db-e24c-3139-ae40-1ae710b7ef9f")))
      .isEqualTo(UUID.fromString("41017cd0-0e3a-3ea7-85e3-8581a8c5e68b"))
  }

  @Test
  fun `COMP SCI 300's ID matches its page on madgrades_com`() {
    assertThat(LegacyIds.course(300, UUID.fromString("c1e0d245-b2bf-3a8d-9440-af9828df3be1")))
      .isEqualTo(UUID.fromString("07eabcce-fdab-3781-99ca-7dc2dc3544ae"))
  }
}
