package com.madgrades.coursedb

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class CoursesTest {
  private val accelerators = offering(1084, 561, "320")
  private val machineLearning = offering(1222, 561, "266", "320")

  @Test
  fun `offerings that share a listing are one course`() {
    val courses = Courses.group(listOf(machineLearning, accelerators))

    assertThat(courses).hasSize(1)
    assertThat(courses.single().offerings).containsExactly(accelerators, machineLearning).inOrder()
    assertThat(courses.single().number).isEqualTo(561)
  }

  @Test
  fun `a course's ID comes from its first offering`() {
    assertThat(Courses.group(listOf(machineLearning, accelerators)).single().id)
      .isEqualTo(LegacyIds.course(561, accelerators.id))
  }

  @Test
  fun `the first of two offerings in the same term is the one whose subjects sort first`() {
    val a = offering(1222, 100, "300")
    val b = offering(1222, 100, "200")
    val both = offering(1224, 100, "200", "300")

    assertThat(Courses.group(listOf(a, b, both)).single().offerings.first()).isEqualTo(b)
  }

  @Test
  fun `cross-listings join different subjects' listings`() {
    val chem = offering(1222, 300, "224")
    val joint = offering(1224, 300, "224", "232")
    val other = offering(1232, 300, "232")
    val unrelated = offering(1222, 300, "600")

    val courses = Courses.group(listOf(chem, joint, other, unrelated))

    assertThat(courses.map { it.offerings.toSet() })
      .containsExactly(setOf(chem, joint, other), setOf(unrelated))
  }

  @Test
  fun `a split starts a new course from its term`() {
    val later = offering(1224, 561, "266", "320")
    val split = Split(Listing("320", 561), 1222, "reused")

    val courses = Courses.group(listOf(accelerators, machineLearning, later), listOf(split))

    assertThat(courses.map { it.offerings })
      .containsExactly(listOf(accelerators), listOf(machineLearning, later))
      .inOrder()
  }
}
