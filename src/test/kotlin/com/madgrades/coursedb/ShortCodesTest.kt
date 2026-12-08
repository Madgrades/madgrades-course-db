package com.madgrades.coursedb

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class ShortCodesTest {
  @Test
  fun `codes are lowercase letters, 4 characters up to 15,624 and 5 after`() {
    val codes = (1..20_000).map { SHORT_CODES.encode(it) }

    assertThat(codes.all { it.matches(Regex("[a-z]+")) }).isTrue()
    assertThat(codes.take(15_624).map { it.length }.toSet()).containsExactly(4)
    assertThat(codes.drop(15_624).map { it.length }.toSet()).containsExactly(5)
    assertThat(codes.toSet()).hasSize(codes.size)
  }

  @Test
  fun `no code has a blocklisted word`() {
    val codes = ShortCodes("abcdefghijklmnopqrstuvwxyz", 4, listOf("fail"))

    assertThat((1..100_000).map { codes.encode(it) }.filter { "fail" in it }).isEmpty()
  }

  /** Published codes depend on these; a change to the config or library would change them. */
  @Test
  fun `the first numbers' codes stay the same`() {
    assertThat((1..3).map { SHORT_CODES.encode(it) }).isEqualTo(FIRST_CODES)
  }

  private companion object {
    val FIRST_CODES = listOf("wuhu", "dwnx", "orun")
  }
}
