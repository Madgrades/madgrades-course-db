package com.madgrades.coursedb

import java.util.UUID

/** A course: its offerings across terms, in term order. */
data class Course(val id: UUID, val number: Int, val offerings: List<Offering>) {
  /** The title of its latest offering with a title, or empty. */
  val title: String
    get() = offerings.lastOrNull { it.title.isNotEmpty() }?.title ?: ""
}

object Courses {
  /**
   * Groups [offerings] into courses. Offerings that share a listing are the same course, except
   * that a [Split] makes a listing's offerings from its term on a different listing.
   *
   * A course's ID comes from its first offering: the earliest, then the one whose subject codes
   * come first, as the old extractor chose.
   */
  fun group(offerings: List<Offering>, splits: List<Split> = emptyList()): List<Course> {
    val splitTerms = splits.groupBy({ it.listing }, { it.termCode })
    fun node(listing: Listing, termCode: Int) =
      listing to (splitTerms[listing]?.count { it <= termCode } ?: 0)

    val parent = HashMap<Pair<Listing, Int>, Pair<Listing, Int>>()
    fun find(x: Pair<Listing, Int>): Pair<Listing, Int> {
      var root = x
      while (parent.getOrPut(root) { root } != root) root = parent.getValue(root)
      var y = x
      while (y != root) y = parent.put(y, root)!!
      return root
    }
    for (o in offerings) {
      val nodes = o.listings.map { node(it, o.termCode) }
      nodes.drop(1).forEach { parent[find(it)] = find(nodes.first()) }
    }

    return offerings
      .groupBy { find(node(it.listings.first(), it.termCode)) }
      .values
      .map { group ->
        val sorted = group.sortedWith(FIRST_OFFERING)
        Course(
          LegacyIds.course(sorted.first().courseNumber, sorted.first().id),
          sorted.first().courseNumber,
          sorted,
        )
      }
      .sortedWith(compareBy({ it.offerings.first().termCode }, { it.id.toString() }))
  }

  private val FIRST_OFFERING =
    compareBy<Offering>({ it.termCode }, { it.subjectCodes.joinToString(" ") })
}
