package com.madgrades.coursedb

import com.madgrades.coursedb.config.ShortCodes as ShortCodesConfig
import java.nio.file.Path
import org.sqids.Sqids

/**
 * Encodes courses' and instructors' permanent numbers as the short codes in their URLs, with
 * [Sqids]: reversible, so two numbers never share a code, and the same in every Sqids library.
 */
class ShortCodes(alphabet: String, minLength: Int, blocklist: Collection<String>) {
  private val sqids =
    Sqids.builder()
      .alphabet(alphabet)
      .minLength(minLength)
      .blockList(Sqids.Builder.DEFAULT_BLOCK_LIST + blocklist)
      .build()

  /** [number]'s code. */
  fun encode(number: Int): String = sqids.encode(listOf(number.toLong()))

  companion object {
    /** Reads `config/short_codes.textproto`, failing without an alphabet or minimum length. */
    fun read(path: Path): ShortCodes {
      val config = readTextproto(path, ShortCodesConfig.newBuilder())
      require(config.alphabet.isNotEmpty() && config.minLength > 0) {
        "$path: needs an alphabet and a min_length"
      }
      return ShortCodes(config.alphabet, config.minLength, config.blocklistList)
    }
  }
}
