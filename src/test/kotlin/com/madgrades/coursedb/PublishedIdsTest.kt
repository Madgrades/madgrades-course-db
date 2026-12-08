package com.madgrades.coursedb

import com.google.common.truth.Truth.assertThat
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class PublishedIdsTest {
  @TempDir lateinit var dir: Path

  private val published by lazy { dir.resolve("published.sqlite") }

  /** Publishes a build of an offering of E C E 561 in fall 2021. */
  private fun publish() {
    val first = CourseDataDb(dir.resolve("first.sqlite")).offerings("1222,320,561,1,ML,320-561,")
    Build.run(first.path, published, emptyList(), emptyList(), codesFor(first.path))
  }

  private fun missing(input: CourseDataDb, legacy: List<LegacyOffering> = emptyList()) =
    input.connect().use { db ->
      val courses = Courses.group(Offerings.read(db), emptyList())
      readOnly(published).use {
        PublishedIds.missing(it, courses, LegacyMatches.match(legacy, courses))
      }
    }

  @Test
  fun `nothing is missing when the IDs stay the same`() {
    publish()
    val input =
      CourseDataDb(dir.resolve("input.sqlite"))
        .offerings("1222,320,561,1,ML,320-561,", "1224,320,561,1,ML,320-561,")

    assertThat(missing(input)).isEmpty()
  }

  @Test
  fun `a course whose first offering changed is missing, with that offering`() {
    publish()
    val input =
      CourseDataDb(dir.resolve("input.sqlite"))
        .offerings("1084,320,561,1,Accel,320-561,", "1222,320,561,1,ML,320-561,")
    val ml = offering(1222, 561, "320")

    assertThat(missing(input))
      .containsExactly(
        LegacyOffering(1222, 561, listOf("320"), ml.id, LegacyIds.course(561, ml.id))
      )
  }

  @Test
  fun `an offering grouped differently is missing, and stops being once it's a legacy ID`() {
    publish()
    val input =
      CourseDataDb(dir.resolve("input.sqlite"))
        .offerings("1222,266,561,2,ML,320-561,", "1222,320,561,1,ML,320-561,")
    val retired = missing(input)

    assertThat(retired.map { it.offeringId }).containsExactly(offering(1222, 561, "320").id)
    assertThat(missing(input, retired)).isEmpty()
  }

  @Test
  fun `build fails when a published ID would stop working`() {
    publish()
    val input =
      CourseDataDb(dir.resolve("input.sqlite"))
        .offerings("1222,266,561,2,ML,320-561,", "1222,320,561,1,ML,320-561,")

    val e =
      assertThrows(IllegalStateException::class.java) {
        Build.run(
          input.path,
          dir.resolve("out.sqlite"),
          emptyList(),
          emptyList(),
          codesFor(input.path),
          published = published,
        )
      }
    assertThat(e).hasMessageThat().contains("Run retire")
  }

  @Test
  fun `appends to a legacy offerings file`() {
    val file = dir.resolve("offerings.csv")
    Files.writeString(file, "term_code,course_number,subject_codes,offering_id,course_id\n")
    val ml = offering(1222, 561, "266", "320")
    val row = LegacyOffering(1222, 561, listOf("266", "320"), ml.id, LegacyIds.course(561, ml.id))

    LegacyOfferings.append(file, listOf(row))

    assertThat(LegacyOfferings.read(file)).containsExactly(row)
  }
}
