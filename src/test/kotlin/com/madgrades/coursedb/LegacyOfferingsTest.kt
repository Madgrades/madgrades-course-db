package com.madgrades.coursedb

import com.google.common.truth.Truth.assertThat
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir

class LegacyOfferingsTest {

  @Test
  fun `reads offerings`(@TempDir dir: Path) {
    val file = dir.resolve("offerings.csv")
    Files.writeString(
      file,
      """
      term_code,course_number,subject_codes,offering_id,course_id
      1222,561,266 320,f6f2270e-7926-34b1-b0b0-bbc03d37a859,41017cd0-0e3a-3ea7-85e3-8581a8c5e68b
      """
        .trimIndent(),
    )

    assertThat(LegacyOfferings.read(file))
      .containsExactly(
        LegacyOffering(
          1222,
          561,
          listOf("266", "320"),
          UUID.fromString("f6f2270e-7926-34b1-b0b0-bbc03d37a859"),
          UUID.fromString("41017cd0-0e3a-3ea7-85e3-8581a8c5e68b"),
        )
      )
  }

  @Test
  fun `rejects a missing header`(@TempDir dir: Path) {
    val file = dir.resolve("offerings.csv")
    Files.writeString(file, "1222,561,266,f6f2270e-7926-34b1-b0b0-bbc03d37a859,x\n")

    assertThrows<IllegalArgumentException> { LegacyOfferings.read(file) }
  }

  @Test
  fun `rejects a short row`(@TempDir dir: Path) {
    val file = dir.resolve("offerings.csv")
    Files.writeString(
      file,
      "term_code,course_number,subject_codes,offering_id,course_id\n1222,561\n",
    )

    assertThrows<IllegalArgumentException> { LegacyOfferings.read(file) }
  }

  /** Production's IDs are the formulas applied to production's groupings, so both must agree. */
  @Test
  fun `every legacy ID matches the formulas`() {
    val offerings = LegacyOfferings.read(Path.of("legacy_ids/offerings.csv"))

    assertThat(offerings.size).isAtLeast(146_642)
    for (o in offerings) {
      assertThat(LegacyIds.offering(o.termCode, o.courseNumber, o.subjectCodes))
        .isEqualTo(o.offeringId)
    }
    for ((courseId, courseOfferings) in offerings.groupBy { it.courseId }) {
      val first = courseOfferings.minBy { it.termCode }
      assertThat(LegacyIds.course(first.courseNumber, first.offeringId)).isEqualTo(courseId)
    }
  }
}
