package com.madgrades.coursedb

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class CourseListingsTest {
  @Test
  fun `orders by students in the latest term, then in every term, then abbreviation`() {
    assertThat(
        CourseListings.order(
          listOf(
            LatestListing("c", "266", "COMP SCI", 10, 100),
            LatestListing("c", "320", "E C E", 30, 50),
            LatestListing("c", "600", "MATH", 10, 200),
            LatestListing("c", "100", "ZOOLOGY", 0, 0),
            LatestListing("c", "101", "ART", 0, 0),
            LatestListing("d", "600", "MATH", 0, 0),
          )
        )
      )
      .containsExactly("c", listOf("320", "600", "266", "101", "100"), "d", listOf("600"))
  }
}
