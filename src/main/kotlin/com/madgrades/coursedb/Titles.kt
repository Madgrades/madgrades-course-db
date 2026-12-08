package com.madgrades.coursedb

import java.util.UUID

/**
 * Courses' full titles and subjects' display names from the [Catalog], matched to the grade
 * reports' abbreviated titles and capitalized names. A course or subject with no match has none:
 * the report's own title is the fallback, never a guess at its abbreviations.
 */
object Titles {
  /**
   * The terms around the AEFIS export of April 2018, fall 2016 to fall 2018. A course titled the
   * same in these terms as now hasn't been renamed since the export.
   */
  val EXPORT_TERMS = 1172..1192

  /** Each course's full title, by course ID, for the courses that have one. */
  fun fullTitles(courses: List<Course>, catalog: Catalog): Map<UUID, String> =
    courses.mapNotNull { c -> fullTitle(c, catalog.courseTitles)?.let { c.id to it } }.toMap()

  /**
   * [course]'s full title: the catalog's title of one of its listings that is the full form of the
   * course's current title. A catalog title counts when the current title abbreviates it, or when
   * the course had its current title around the export and most of its words are in the catalog
   * title, since some report titles shorten words past recognizing ("Neural Base Comm") or drop
   * words. The second test is limited to courses not renamed since the export, so a catalog title
   * from before a rename isn't used. When several listings' titles count, the one the current title
   * spells out word for word wins, and otherwise none does.
   */
  fun fullTitle(course: Course, titles: Map<Listing, String>): String? {
    val title = course.title
    if (title.isEmpty()) return null
    val unchanged = course.offerings.any { it.termCode in EXPORT_TERMS && it.title == title }
    val candidates =
      course.offerings
        .flatMap { it.listings }
        .distinct()
        .mapNotNull { titles[it] }
        .distinct()
        .filter { abbreviates(title, it) || (unchanged && resembles(title, it)) }
    return candidates.singleOrNull() ?: candidates.singleOrNull { tokens(it) == tokens(title) }
  }

  /**
   * Whether [short] abbreviates [full]: each of its words, in order, is a later word of [full] with
   * the same first letter and its letters in order ("Calc" for "Calculus"), or the same number
   * ("II" for "2", "1st" for "First"). [full] may have words [short] leaves out.
   */
  fun abbreviates(short: String, full: String): Boolean {
    val fullWords = tokens(full)
    var j = 0
    for (word in tokens(short)) {
      while (j < fullWords.size && !shortens(word, fullWords[j])) j++
      if (j == fullWords.size) return false
      j++
    }
    return true
  }

  /**
   * Whether at least 60% of [short]'s words, leaving out small words, are in [full] in any order:
   * spelled as [abbreviates] allows, or sharing their first 4 letters, or 3 for a word of up to 4.
   */
  fun resembles(short: String, full: String): Boolean {
    val words = tokens(short).filter { it !in SMALL_WORDS }
    if (words.isEmpty()) return false
    val fullWords = tokens(full)
    val found = words.count { w ->
      fullWords.any { f -> shortens(w, f) || sharesStart(w, f) }
    }
    return found * 5 >= words.size * 3
  }

  /**
   * A subject's display name: the Guide's name for its abbreviation, else the old extractor's for
   * its code, else either's name that is [name] in other capitals.
   */
  fun displayName(code: String, abbreviation: String?, name: String?, catalog: Catalog): String? =
    abbreviation?.let { catalog.subjectNamesByAbbreviation[it] }
      ?: catalog.subjectNamesByCode[code]
      ?: name?.let { n ->
        (catalog.subjectNamesByAbbreviation.values + catalog.subjectNamesByCode.values)
          .firstOrNull { it.equals(n.trim().replace(Regex("\\s+"), " "), ignoreCase = true) }
      }

  private val SMALL_WORDS = setOf("and", "of", "the", "in", "to", "for", "a", "an", "on", "with")

  /** Numbers as words, so "II", "2" and "Second" are the same word. */
  private val NUMBERS =
    listOf(
        listOf("1", "i", "1st", "first", "one"),
        listOf("2", "ii", "2nd", "second", "two"),
        listOf("3", "iii", "3rd", "third", "three"),
        listOf("4", "iv", "4th", "fourth", "four"),
        listOf("5", "v", "5th", "fifth", "five"),
        listOf("6", "vi", "6th", "sixth", "six"),
        listOf("7", "vii", "7th", "seventh", "seven"),
        listOf("8", "viii", "8th", "eighth", "eight"),
      )
      .flatMap { group -> group.map { it to group.first() } }
      .toMap()

  /** [text]'s words, lowercase, with "&" as "and" and numbers as digits. */
  private fun tokens(text: String) = words(text.replace("&", " and ")).map { NUMBERS[it] ?: it }

  private fun shortens(word: String, full: String): Boolean {
    if (word == full) return true
    if (word[0] != full[0] || word[0].isDigit()) return false
    var k = 0
    for (c in full) if (k < word.length && c == word[k]) k++
    return k == word.length
  }

  private fun sharesStart(word: String, full: String): Boolean {
    val common = word.zip(full).takeWhile { (a, b) -> a == b }.size
    return common >= 4 || (common >= 3 && word.length <= 4)
  }
}
