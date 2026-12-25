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

  /**
   * The terms around the Guide snapshot of December 2026, fall 2023 to spring 2027. A course titled
   * the same in these terms as now has the title the Guide lists.
   */
  val GUIDE_TERMS = 1242..1274

  /**
   * How closely a catalog title fits a course's report title, best first: spelled out word for
   * word, abbreviated, or most words alike (see [fullTitle]).
   */
  enum class Fit {
    SPELLED_OUT,
    ABBREVIATED,
    RESEMBLED,
  }

  /**
   * Each course's full title, by course ID, for the courses that have one: the best fitting of the
   * Guide's current titles, in the case UW's own titles and descriptions write its words, and the
   * AEFIS export's, the Guide's when they fit as well. [abbreviations] are subjects' abbreviations
   * by code, which the Guide names listings by.
   */
  fun fullTitles(
    courses: List<Course>,
    catalog: Catalog,
    abbreviations: Map<String, String> = emptyMap(),
  ): Map<UUID, String> {
    val casing =
      Casing(
        catalog.courseTitles.values + courses.flatMap { c -> c.offerings.map { it.title } },
        catalog.courseDescriptions,
      )
    val codes = abbreviations.entries.groupBy({ it.value }, { it.key })
    val guideTitles =
      catalog.guideCourseTitles.entries
        .flatMap { (listing, title) ->
          codes[listing.abbreviation].orEmpty().map { Listing(it, listing.courseNumber) to title }
        }
        .toMap()
    return courses
      .mapNotNull { c ->
        val listings = c.offerings.flatMap { it.listings }.distinct()
        val own = c.offerings.map { it.title } + listings.mapNotNull { catalog.courseTitles[it] }
        val cased =
          listings
            .mapNotNull { l -> guideTitles[l]?.let { casing.of(it, own) }?.let { l to it } }
            .toMap()
        val guide = fits(c, cased, GUIDE_TERMS)
        val export = fits(c, catalog.courseTitles, EXPORT_TERMS)
        best(listOf(guide, export))?.let { c.id to it }
      }
      .toMap()
  }

  /**
   * [course]'s full title from one catalog of around [terms], as [fullTitles] picks it with only
   * that catalog.
   */
  fun fullTitle(
    course: Course,
    titles: Map<Listing, String>,
    terms: IntRange = EXPORT_TERMS,
  ): String? = best(listOf(fits(course, titles, terms)))

  /**
   * The title of the best [Fit] any catalog has, the first catalog's when several do, if that
   * catalog has only one title that fits that well. Cross-listings can give several.
   */
  private fun best(catalogs: List<Map<Fit, List<String>>>): String? {
    for (fit in Fit.entries) {
      val titles = catalogs.firstNotNullOfOrNull { it[fit] } ?: continue
      return titles.singleOrNull()
    }
    return null
  }

  /**
   * The titles a catalog of around [terms] gives [course]'s listings that are the full form of the
   * course's current title, by how well they fit. A catalog title fits when the current title
   * spells it out, or abbreviates it, or when the course had its current title in [terms] and most
   * of its words are in the catalog title, since some report titles shorten words past recognizing
   * ("Neural Base Comm") or drop words. The last is limited to courses not renamed since the
   * catalog, so a catalog title from before a rename isn't used. A course the reports never titled
   * takes its listings' one catalog title, as spelled out, if it was offered in [terms].
   */
  private fun fits(
    course: Course,
    titles: Map<Listing, String>,
    terms: IntRange,
  ): Map<Fit, List<String>> {
    val title = course.title
    val listed =
      course.offerings.flatMap { it.listings }.distinct().mapNotNull { titles[it] }.distinct()
    if (title.isEmpty()) {
      val only = listed.singleOrNull()
      return if (only != null && course.offerings.any { it.termCode in terms })
        mapOf(Fit.SPELLED_OUT to listOf(only))
      else emptyMap()
    }
    val unchanged = course.offerings.any { it.termCode in terms && it.title == title }
    return listed
      .mapNotNull { full ->
        when {
          tokens(full) == tokens(title) -> Fit.SPELLED_OUT
          abbreviates(title, full) -> Fit.ABBREVIATED
          unchanged && resembles(title, full) -> Fit.RESEMBLED
          else -> null
        }?.let { it to full }
      }
      .groupBy({ it.first }, { it.second })
  }

  /**
   * Whether [short] abbreviates [full]: each of its words, in order, is a later word of [full] with
   * the same first letter and its letters in order ("Calc" for "Calculus"), or the same number
   * ("II" for "2", "1st" for "First"). [full] may have words [short] leaves out.
   */
  fun abbreviates(short: String, full: String): Boolean {
    val fullWords = tokens(full)
    return readings(short).any { words ->
      var j = 0
      words.all { word ->
        while (j < fullWords.size && !shortens(word, fullWords[j])) j++
        j++ < fullWords.size
      }
    }
  }

  /**
   * Whether at least [percent]% of [short]'s words, leaving out small words, are in [full] in any
   * order: spelled as [abbreviates] allows, or sharing their first 4 letters, or 3 for a word of up
   * to 4.
   */
  fun resembles(short: String, full: String, percent: Int = 60): Boolean {
    val fullWords = tokens(full)
    return readings(short).any { reading ->
      val words = reading.filter { it !in SMALL_WORDS }
      val found = words.count { w ->
        fullWords.any { f -> shortens(w, f) || sharesStart(w, f) }
      }
      words.isNotEmpty() && found * 100 >= words.size * percent
    }
  }

  /** Whether [full] only drops words of [short], such as "Physical Agents in Rehab"'s last. */
  fun dropsWords(short: String, full: String): Boolean =
    tokens(full).count { it !in SMALL_WORDS } >= 2 && abbreviates(full, short)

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
        listOf("9", "ix", "9th", "ninth", "nine"),
        listOf("10", "10th", "tenth", "ten"),
        listOf("11", "11th", "eleventh", "eleven"),
        listOf("12", "12th", "twelfth", "twelve"),
        listOf("13", "13th", "thirteenth", "thirteen"),
        listOf("14", "14th", "fourteenth", "fourteen"),
        listOf("15", "15th", "fifteenth", "fifteen"),
        listOf("16", "16th", "sixteenth", "sixteen"),
        listOf("17", "17th", "seventeenth", "seventeen"),
        listOf("18", "18th", "eighteenth", "eighteen"),
        listOf("19", "19th", "nineteenth", "nineteen"),
        listOf("20", "20th", "twentieth", "twenty"),
      )
      .flatMap { group -> group.map { it to group.first() } }
      .toMap()

  /**
   * [text]'s words, lowercase, with "&" as "and" and numbers as digits. An apostrophe inside a word
   * is dropped, not a break, so "Finc'l" is one word.
   */
  private fun tokens(text: String) =
    words(text.replace("&", " and ").replace(APOSTROPHES, "")).map { NUMBERS[it] ?: it }

  /**
   * The ways to read a report title's words: as written ("UniverCity"), and with words it runs
   * together ("BusAnalytics") apart.
   */
  private fun readings(text: String) =
    listOf(tokens(text), tokens(text.replace(JOINED_WORDS, " "))).distinct()

  private val JOINED_WORDS = Regex("(?<=\\p{Ll}{2})(?=\\p{Lu}\\p{Ll}{2})")

  private val APOSTROPHES = Regex("(?<=\\p{L})['\u2019](?=\\p{L})")

  /**
   * Whether [word] is [full] or a shortening of it: the same first letter and its letters in order.
   * A plural shortens a singular ("Ntwrks" for "Network"), as the reports sometimes write.
   */
  private fun shortens(word: String, full: String): Boolean {
    if (word == full) return true
    if (word[0] != full[0] || word[0].isDigit()) return false
    var k = 0
    for (c in full) if (k < word.length && c == word[k]) k++
    return k == word.length ||
      (word.length > 2 &&
        word.endsWith('s') &&
        !full.endsWith('s') &&
        shortens(word.dropLast(1), full))
  }

  private fun sharesStart(word: String, full: String): Boolean {
    val common = word.zip(full).takeWhile { (a, b) -> a == b }.size
    return common >= 4 || (common >= 3 && word.length <= 4)
  }
}
