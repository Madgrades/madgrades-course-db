package com.madgrades.coursedb

import java.util.UUID

/** A course in a catalog edition: its code, such as `COMP SCI/L I S 102`, and its listings. */
data class CatalogEntry(val code: String, val listings: List<GuideListing>)

/** The course a catalog entry is, or null and why not. */
data class CatalogMatch(val courseId: UUID?, val reason: String = "")

/**
 * Matches catalog courses to the build's courses by rules alone, with no hand-made table: a
 * listing's subject abbreviation leads to course-data's subject code, and the subject code and
 * number to the courses taught under them. The courses' IDs are the build's own, which the codes
 * and legacy-ID ledgers already lead every old ID and code to.
 *
 * [abbreviations] maps course-data subject codes to their abbreviations, [aliases] other
 * abbreviations to a subject code (see [learn]), and [mainListings] a course to the listing most of
 * its students took, which decides between catalog courses that match the same course.
 */
class CatalogMatcher(
  private val courses: List<Course>,
  private val abbreviations: Map<String, String>,
  private val mainListings: Map<UUID, Listing> = emptyMap(),
  val aliases: Map<String, String> = emptyMap(),
) {
  private val subjectCodes: Map<String, List<String>> =
    abbreviations.entries.groupBy({ normalize(it.value) }, { it.key }) +
      aliases.entries.associate { normalize(it.key) to listOf(it.value) }

  private fun codesOf(listing: GuideListing) = subjectCodes(listing.abbreviation)

  /** The subject codes an abbreviation names, by these rules, or null. */
  fun subjectCodes(abbreviation: String): List<String>? = subjectCodes[normalize(abbreviation)]

  /** Each listing's courses, with the terms each was taught under it. */
  private val taught: Map<Listing, Map<UUID, List<Int>>> =
    courses
      .flatMap { c -> c.offerings.flatMap { o -> o.listings.map { Triple(it, c.id, o.termCode) } } }
      .groupBy({ it.first }, { it.second to it.third })
      .mapValues { (_, uses) -> uses.groupBy({ it.first }, { it.second }) }

  /**
   * Matches [entry], from the catalog of the academic year starting in [year]. Each listing names
   * the course last taught under it by the end of that year, or else the first taught under it
   * after. Listings that name different courses match none; a listing naming none, such as a new
   * cross-listing, leaves the decision to the others.
   */
  fun match(entry: CatalogEntry, year: Int): CatalogMatch {
    val lastTerm = Periods.termCodes(year).last()
    val named = mutableSetOf<UUID>()
    val missing = mutableListOf<String>()
    for (listing in entry.listings) {
      val codes = codesOf(listing)
      if (codes == null) {
        missing.add("no subject ${listing.abbreviation}")
        continue
      }
      val candidates = codes.flatMap { taught[Listing(it, listing.courseNumber)].orEmpty().entries }
      val course =
        candidates
          .filter { (_, terms) -> terms.any { it <= lastTerm } }
          .maxByOrNull { (_, terms) -> terms.filter { it <= lastTerm }.max() }
          ?: candidates.minByOrNull { (_, terms) -> terms.min() }
      if (course == null)
        missing.add("no course taught as ${listing.abbreviation} ${listing.courseNumber}")
      else named.add(course.key)
    }
    return when (named.size) {
      1 -> CatalogMatch(named.single())
      0 -> CatalogMatch(null, missing.joinToString("; "))
      else -> CatalogMatch(null, "its listings name different courses")
    }
  }

  /**
   * Matches each of an edition's [entries], by code. Of entries matching the same course, the one
   * with its main listing keeps it, since a course has one catalog entry an edition; if none or
   * several have it, all stay unmatched.
   */
  fun matchAll(entries: List<CatalogEntry>, year: Int): Map<String, CatalogMatch> {
    val matches = entries.associate { it.code to match(it, year) }
    val byCode = entries.associateBy { it.code }
    val shared =
      matches.entries
        .filter { it.value.courseId != null }
        .groupBy({ it.value.courseId!! }, { it.key })
        .filterValues { it.size > 1 }
    val keeper = shared.mapValues { (id, codes) ->
      val main = mainListings[id] ?: return@mapValues null
      codes
        .filter { code ->
          byCode.getValue(code).listings.any {
            it.courseNumber == main.courseNumber && main.subjectCode in codesOf(it).orEmpty()
          }
        }
        .singleOrNull()
    }
    return matches.mapValues { (code, match) ->
      val id = match.courseId ?: return@mapValues match
      val codes = shared[id] ?: return@mapValues match
      val kept = keeper[id]
      when {
        kept == code -> match
        kept != null -> CatalogMatch(null, "$kept has the course's main listing")
        else -> CatalogMatch(null, "${codes.sorted().joinToString(" and ")} match the same course")
      }
    }
  }

  companion object {
    /**
     * A matcher that also knows the subject abbreviations course-data lacks, such as a subject's
     * new name, learned from the catalogs' cross-listings: when all of an entry's listings but one
     * name known subjects and match a course, the remaining listing's abbreviation is the subject
     * code the course is taught under that the others don't account for. An abbreviation is learned
     * only if every such entry, in every edition, agrees. [editions] are each edition's entries
     * with the year its academic year starts.
     */
    fun learn(
      courses: List<Course>,
      abbreviations: Map<String, String>,
      editions: List<Pair<List<CatalogEntry>, Int>>,
      mainListings: Map<UUID, Listing> = emptyMap(),
    ): CatalogMatcher {
      val plain = CatalogMatcher(courses, abbreviations)
      val subjectsOf = HashMap<Pair<UUID, Int>, MutableSet<String>>()
      for (c in courses) for (o in c.offerings) {
        subjectsOf.getOrPut(c.id to o.courseNumber) { mutableSetOf() }.addAll(o.subjectCodes)
      }
      val votes = HashMap<String, MutableSet<String>>()
      for ((entries, year) in editions) {
        for (entry in entries) {
          val unknown = entry.listings.filter { plain.codesOf(it) == null }
          if (unknown.size != 1 || entry.listings.size < 2) continue
          val id = plain.match(entry, year).courseId ?: continue
          val known = entry.listings.flatMap { plain.codesOf(it).orEmpty() }.toSet()
          val rest = subjectsOf[id to unknown.single().courseNumber].orEmpty() - known
          votes
            .getOrPut(normalize(unknown.single().abbreviation)) { mutableSetOf() }
            .add(rest.singleOrNull() ?: "")
        }
      }
      val aliases =
        votes
          .filterValues { it.size == 1 && it.single().isNotEmpty() }
          .mapValues { it.value.single() }
      return CatalogMatcher(courses, abbreviations, mainListings, aliases.toSortedMap())
    }

    /** An abbreviation as compared: spaces collapsed, and an ampersand read as nothing. */
    private fun normalize(abbreviation: String) =
      abbreviation.replace("&", "").trim().replace(Regex("\\s+"), " ")
  }
}
