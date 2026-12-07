package com.madgrades.coursedb

import com.google.common.truth.Truth.assertThat
import java.util.UUID
import org.junit.jupiter.api.Test

class LegacyMatchesTest {
  private fun legacy(term: Int, number: Int, vararg subjects: String, course: String) =
    LegacyOffering(
      term,
      number,
      subjects.toList(),
      LegacyIds.offering(term, number, subjects.toList()),
      UUID.nameUUIDFromBytes(course.toByteArray()),
    )

  @Test
  fun `maps a legacy offering to the one sharing the most subjects`() {
    val old = legacy(1222, 469, "100", "200", "300", course = "arts")
    val most = offering(1222, 469, "100", "200")
    val fewer = offering(1222, 469, "300")
    val courses = Courses.group(listOf(most, fewer))

    val match = LegacyMatches.match(listOf(old), courses)

    assertThat(match.offerings).containsExactly(old.offeringId, most.id)
    assertThat(match.courses)
      .containsExactly(old.courseId, courses.single { most in it.offerings }.id)
  }

  @Test
  fun `breaks ties by the lower ID`() {
    val old = legacy(1222, 469, "100", "200", course = "arts")
    val a = offering(1222, 469, "100")
    val b = offering(1222, 469, "200")

    val match = LegacyMatches.match(listOf(old), Courses.group(listOf(a, b)))

    assertThat(match.offerings.getValue(old.offeringId))
      .isEqualTo(minOf(a.id, b.id, compareBy { it.toString() }))
  }

  @Test
  fun `maps a legacy course to where most of its offerings went`() {
    val olds =
      listOf(
        legacy(1222, 100, "1", course = "c"),
        legacy(1224, 100, "1", course = "c"),
        legacy(1232, 100, "2", course = "c"),
      )
    val current =
      Courses.group(
        listOf(offering(1222, 100, "1"), offering(1224, 100, "1"), offering(1232, 100, "2"))
      )

    val match = LegacyMatches.match(olds, current)

    assertThat(match.courses.getValue(olds.first().courseId))
      .isEqualTo(current.single { it.offerings.size == 2 }.id)
  }

  @Test
  fun `leaves out IDs that are still current`() {
    val o = offering(1222, 300, "266")
    val c = Courses.group(listOf(o)).single()
    val old = LegacyOffering(1222, 300, listOf("266"), o.id, c.id)

    val match = LegacyMatches.match(listOf(old), listOf(c))

    assertThat(match.offerings).isEmpty()
    assertThat(match.courses).isEmpty()
    assertThat(match.unmatched).isEmpty()
  }

  @Test
  fun `reports legacy offerings with no current offering`() {
    val old = legacy(1222, 300, "266", course = "gone")

    val match = LegacyMatches.match(listOf(old), Courses.group(listOf(offering(1222, 300, "999"))))

    assertThat(match.unmatched).containsExactly(old)
    assertThat(match.courses).isEmpty()
  }
}
