package com.madgrades.coursedb

import com.google.common.truth.Truth.assertThat
import java.nio.file.Path
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class OfferingsTest {
  @TempDir lateinit var dir: Path

  private fun read(vararg rows: String) =
    CourseDataDb(dir.resolve("course-data.sqlite")).offerings(*rows).connect().use {
      Offerings.read(it)
    }

  @Test
  fun `groups each term's rows by cross-listing`() {
    assertThat(
        read(
          "1222,266,561,2,Prob& InfoTheory in Mach Learn,320-561,offer_numbers",
          "1222,320,561,1,Prob& InfoTheory in Mach Learn,320-561,offer_numbers",
          "1222,224,561,1,Physical Chemistry,224-561,offer_numbers",
          "1224,224,561,1,Physical Chemistry,224-561,offer_numbers",
        )
      )
      .containsExactly(
        Offering(1222, 561, listOf("224"), "Physical Chemistry", listOf("224" to 1)),
        Offering(
          1222,
          561,
          listOf("266", "320"),
          "Prob& InfoTheory in Mach Learn",
          listOf("266" to 2, "320" to 1),
        ),
        Offering(1224, 561, listOf("224"), "Physical Chemistry", listOf("224" to 1)),
      )
  }

  @Test
  fun `titles an offering by the listing its cross-listing is named for`() {
    assertThat(
        read("1222,266,561,2,Prob InfoThry,320-561,", "1222,320,561,1,Prob & Info Theory,320-561,")
          .single()
          .title
      )
      .isEqualTo("Prob & Info Theory")
  }

  @Test
  fun `falls back to another listing's title when that one has none`() {
    assertThat(
        read("1222,266,561,2,Prob InfoThry,320-561,", "1222,320,561,1,,320-561,").single().title
      )
      .isEqualTo("Prob InfoThry")
  }

  @Test
  fun `keeps a missing offer number`() {
    assertThat(read("1002,320,561,,Accelerators,320-561,").single().offers)
      .containsExactly("320" to null)
  }
}
