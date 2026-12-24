package com.madgrades.coursedb

import com.google.common.truth.Truth.assertThat
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class SplitsTest {
  @TempDir lateinit var dir: Path

  @Test
  fun `reads splits`() {
    val file = dir.resolve("splits.textproto")
    Files.writeString(
      file,
      """splits { subject_code: "448" course_number: 340 term_code: 1202 reason: "Spain; then Korea" }""",
    )

    assertThat(Splits.read(file))
      .containsExactly(Split(Listing("448", 340), 1202, "Spain; then Korea"))
  }

  @Test
  fun `fails on a split missing a field`() {
    val file = dir.resolve("splits.textproto")
    Files.writeString(file, """splits { subject_code: "448" course_number: 340 term_code: 1202 }""")

    assertThrows(IllegalArgumentException::class.java) { Splits.read(file) }
  }

  @Test
  fun `the checked-in config parses`() {
    assertThat(Splits.read(Path.of("config/splits.textproto"))).hasSize(135)
    assertThat(Synonyms.read(Path.of("config/course_synonyms.textproto")).aliases("Calculus II"))
      .contains("second")
    assertThat(Synonyms.read(Path.of("config/nicknames.textproto")).aliases("JAMES SMITH"))
      .contains("jim")
  }
}
