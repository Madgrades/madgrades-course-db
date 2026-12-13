package com.madgrades.coursedb

import java.sql.Connection

/**
 * Checks the course rows of the Guide's programs: each code a row names must be a real course or
 * listing, in a Guide catalog edition or the grade reports, and its title must not start with a
 * digit or punctuation unless the course's own catalog title does. A code like "COMP SCI 6" with
 * the title "-8 565 Introduction to Data Visualization" is a table the parse misread. [Programs]
 * serves a row with a wrong code as text, its codes and title as read joined, with no course, so
 * the site never shows a made-up code; a row with real codes and a wrong title, like "ZOOLOGY 460"
 * with "5", keeps its courses and loses the title, so the site shows the catalog's.
 *
 * [known] is every listing a catalog edition or the grade reports have, and [titles] the catalog's
 * titles by listing.
 */
class ProgramItemCheck(
  private val known: Set<GuideListing>,
  private val titles: Map<GuideListing, Set<String>>,
) {
  /** Why a row naming [courses] with [title] is wrong, or null: its codes first, then its title. */
  fun flag(courses: List<String>, title: String?): String? = codes(courses) ?: title(courses, title)

  /** Why the codes [courses] name no real course, or null. */
  fun codes(courses: List<String>): String? {
    for (code in courses) {
      val match = CODE.matchEntire(code) ?: return "$code is not a course code"
      val number = match.groupValues[2].toInt()
      val missing = subjects(match).filter { GuideListing(it, number) !in known }
      if (missing.isNotEmpty()) {
        return "${missing.joinToString(", ") { "$it $number" }} is not a course"
      }
    }
    return null
  }

  /**
   * Why [title] is wrong for the real codes [courses]: it starts with a digit or punctuation and no
   * catalog title of theirs does. Null when it is fine.
   */
  fun title(courses: List<String>, title: String?): String? {
    val listings = courses.flatMap { code ->
      val match = CODE.matchEntire(code) ?: return@flatMap emptyList()
      val number = match.groupValues[2].toInt()
      subjects(match).map { GuideListing(it, number) }
    }
    val first = title?.firstOrNull() ?: return null
    if (first.isLetter() || first == '(' || first == '"') return null
    val printed = listings.flatMap { titles[it].orEmpty() }
    return if (printed.any { title.startsWith(it, ignoreCase = true) }) null
    else "the title starts with \"$first\""
  }

  private fun subjects(match: MatchResult) = match.groupValues[1].split('/').map { it.trim() }

  companion object {
    /**
     * The most current course rows, as a percentage of them all, that may name no real course
     * before the build fails. It was set just above the share course-data's programs had then, 1017
     * of 39564 (2.57%), so a new edition with the same parse passes; lower it as the parse
     * improves, never raise it.
     */
    const val MAX_FLAGGED_PERCENT = 2.6

    /** A code such as `COMP SCI/B M I 567`: subjects joined by slashes, then a number. */
    private val CODE = Regex("""^([A-Z][A-Z&\- ]*(?:/[A-Z][A-Z&\- ]*)*) (\d{1,3})$""")

    /** The check for [editions]' listings and titles and the grade reports' listings in [db]. */
    fun learn(db: Connection, editions: List<CatalogEdition>): ProgramItemCheck {
      val known = HashSet<GuideListing>()
      db.query(
        "SELECT DISTINCT s.abbreviation, o.course_number FROM offerings AS o " +
          "INNER JOIN subjects AS s USING (subject_code) WHERE s.abbreviation IS NOT NULL"
      ) {
        it.getString(2).toIntOrNull()?.let { number ->
          known += GuideListing(it.getString(1), number)
        }
      }
      val titles = HashMap<GuideListing, MutableSet<String>>()
      for (edition in editions) {
        val byCode = edition.courses.associateBy { it.code }
        for (entry in edition.entries) {
          known += entry.listings
          val title = byCode[entry.code]?.title ?: continue
          entry.listings.forEach { titles.getOrPut(it) { HashSet() } += title }
        }
      }
      return ProgramItemCheck(known, titles)
    }
  }
}
