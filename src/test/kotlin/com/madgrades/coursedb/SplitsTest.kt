package com.madgrades.coursedb

import com.google.common.truth.Truth.assertThat
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class SplitsTest {

  @Test
  fun `reads splits, including quoted reasons`(@TempDir dir: Path) {
    val file = dir.resolve("splits.csv")
    Files.writeString(
      file,
      "subject_code,course_number,term_code,reason\n448,340,1202,\"Spain, Italy; then Korea\"\n",
    )

    assertThat(Splits.read(file))
      .containsExactly(Split(Listing("448", 340), 1202, "Spain, Italy; then Korea"))
  }

  @Test
  fun `the checked-in splits parse`() {
    assertThat(Splits.read(Path.of("corrections/splits.csv"))).isNotEmpty()
  }
}
