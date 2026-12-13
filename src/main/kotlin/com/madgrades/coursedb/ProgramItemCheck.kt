package com.madgrades.coursedb

import java.sql.Connection

/**
 * Checks the course rows of the Guide's programs: each code a row names must be a real course or
 * listing, in a Guide catalog edition or the grade reports, and its title must not start with a
 * digit or punctuation unless the course's own catalog title does. A code like "COMP SCI 6" with
 * the title "-8 565 Introduction to Data Visualization" is a table the parse misread. [Programs]
 * serves such a row as the catalog's text, with no course, so the site never shows a made-up code.
 *
 * [known] is every listing a catalog edition or the grade reports have, and [titles] the catalog's
 * titles by listing.
 */
class ProgramItemCheck(
  private val known: Set<GuideListing>,
  private val titles: Map<GuideListing, Set<String>>,
) {
  /** Why a row naming [courses] with [title] is wrong, or null. */
  fun flag(courses: List<String>, title: String?): String? {
    val listings = mutableListOf<GuideListing>()
    for (code in courses) {
      val match = CODE.matchEntire(code) ?: return "$code is not a course code"
      val number = match.groupValues[2].toInt()
      val subjects = match.groupValues[1].split('/').map { it.trim() }
      val missing = subjects.filter { GuideListing(it, number) !in known }
      if (missing.isNotEmpty()) {
        return "${missing.joinToString(", ") { "$it $number" }} is not a course"
      }
      listings += subjects.map { GuideListing(it, number) }
    }
    val first = title?.firstOrNull() ?: return null
    if (first.isLetter() || first == '(' || first == '"') return null
    val printed = listings.flatMap { titles[it].orEmpty() }
    return if (printed.any { title.startsWith(it, ignoreCase = true) }) null
    else "the title starts with \"$first\""
  }

  companion object {
    /**
     * How many served rows may be flagged before the build fails. It is the count course-data's
     * programs had when it was last set; lower it as the parse improves, never raise it.
     */
    const val MAX_FLAGGED = 1053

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
