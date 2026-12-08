package com.madgrades.coursedb

/**
 * Title case for titles printed in capitals, such as the Guide's. Each word is capitalized, small
 * words ("and", "of") are lowercase between spaces inside a title, and a word UW's own titles or
 * [prose] mostly write with other capitals ("HIV", "iPhones") keeps that form. A title with a word
 * neither has has no title case, rather than a guess at whether it's an acronym. Titles printed all
 * in capitals don't count.
 */
class Casing(titles: Collection<String>, prose: Collection<String> = emptyList()) {
  /** Each known word's most common form, by the word in lowercase; titles' forms win. */
  private val forms: Map<String, String> = mostCommon(prose) + mostCommon(mixedCase(titles))

  /**
   * [title] in title case, or null if any word isn't known. A word a course's [own] titles write
   * with other capitals ("SEED") keeps that form, and one they write plainly is plain whatever
   * other titles do.
   */
  fun of(title: String, own: Collection<String> = emptyList()): String? {
    val owned = mostCommon(mixedCase(own))
    var known = true
    val cased =
      WORD.replace(title) { word ->
        val lower = word.value.lowercase()
        val form = owned[lower] ?: forms[lower]
        val before = title.substring(0, word.range.first)
        val inside =
          before.endsWith(' ') &&
            !before.trimEnd().endsWith(':') &&
            word.range.last < title.length - 1
        when {
          // A letter after a slash is a plural or gender ending: "Literature/s", "Latinx/e".
          lower.length == 1 && before.endsWith('/') -> lower
          form == null && lower !in SMALL_WORDS -> word.value.also { known = false }
          form != null && form.drop(1).any { it.isUpperCase() } -> form
          lower in SMALL_WORDS && inside -> lower
          else -> lower.replaceFirstChar { it.uppercaseChar() }
        }
      }
    return if (known) cased else null
  }

  private companion object {
    val WORD = Regex("[\\p{L}\\p{N}][\\p{L}\\p{N}'’]*")

    fun mixedCase(titles: Collection<String>) = titles.filter { it != it.uppercase() }

    /** Words title case leaves lowercase inside a title. */
    val SMALL_WORDS =
      setOf(
        "a",
        "an",
        "and",
        "as",
        "at",
        "but",
        "by",
        "for",
        "from",
        "in",
        "into",
        "nor",
        "of",
        "on",
        "onto",
        "or",
        "per",
        "the",
        "to",
        "via",
        "vs",
        "with",
      )

    /**
     * Each word's most common form in [texts], by the word in lowercase; ties go to the first in
     * sort order.
     */
    fun mostCommon(texts: Collection<String>): Map<String, String> =
      texts
        .flatMap { text -> WORD.findAll(text).map { it.value } }
        .groupingBy { it }
        .eachCount()
        .entries
        .groupBy { it.key.lowercase() }
        .mapValues { (_, counts) ->
          counts
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .first()
            .key
        }
  }
}
