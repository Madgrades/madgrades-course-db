package com.madgrades.coursedb

import com.google.common.truth.Truth.assertThat
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir

class OfferingsTest {

  @Test
  fun `groups each term's listings by cross-listing`(@TempDir dir: Path) {
    writeOfferings(
      dir,
      "1222,266,561,2,Prob& InfoTheory in Mach Learn,320-561,offer_numbers",
      "1222,320,561,1,Prob& InfoTheory in Mach Learn,320-561,offer_numbers",
      "1222,224,561,1,Physical Chemistry,224-561,offer_numbers",
      "1224,224,561,1,Physical Chemistry,224-561,offer_numbers",
    )

    assertThat(Offerings.read(dir))
      .containsExactly(
        offering(1222, 561, "266", "320", title = "Prob& InfoTheory in Mach Learn"),
        offering(1222, 561, "224", title = "Physical Chemistry"),
        offering(1224, 561, "224", title = "Physical Chemistry"),
      )
  }

  @Test
  fun `titles an offering by the listing its cross-listing is named for`(@TempDir dir: Path) {
    writeOfferings(
      dir,
      "1222,266,561,2,Prob InfoThry,320-561,",
      "1222,320,561,1,Prob & Info Theory,320-561,",
    )

    assertThat(Offerings.read(dir).single().title).isEqualTo("Prob & Info Theory")
  }

  @Test
  fun `treats a listing without a cross-listing as its own offering`(@TempDir dir: Path) {
    writeOfferings(dir, "1002,320,561,,Accelerators,,", "1002,266,561,,Other,,")

    assertThat(Offerings.read(dir))
      .containsExactly(
        offering(1002, 561, "320", title = "Accelerators"),
        offering(1002, 561, "266", title = "Other"),
      )
  }

  @Test
  fun `fails without any tables`(@TempDir dir: Path) {
    Files.createDirectories(dir.resolve("offerings"))

    assertThrows<IllegalArgumentException> { Offerings.read(dir) }
  }

  @Test
  fun `fails on a missing column`(@TempDir dir: Path) {
    Files.writeString(
      Files.createDirectories(dir.resolve("offerings")).resolve("1222.csv"),
      "term_code,subject_code\n1222,320\n",
    )

    assertThrows<IllegalArgumentException> { Offerings.read(dir) }
  }
}
