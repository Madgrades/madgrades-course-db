package com.madgrades.coursedb

import java.sql.Connection
import java.util.UUID

/** A subject's listing of a course number, such as E C E 561. */
data class Listing(val subjectCode: String, val courseNumber: Int)

/**
 * A course in one term, under all of its cross-listed subjects. [offers] are the rows of
 * course-data's `offerings` table it groups: each subject code with its offer number, which terms
 * before offer numbers don't have.
 */
data class Offering(
  val termCode: Int,
  val courseNumber: Int,
  val subjectCodes: List<String>,
  val title: String,
  val offers: List<Pair<String, Int?>> = emptyList(),
) {
  val id: UUID = LegacyIds.offering(termCode, courseNumber, subjectCodes)
  val listings: List<Listing>
    get() = subjectCodes.map { Listing(it, courseNumber) }
}

object Offerings {
  /**
   * Reads course-data's `offerings` table, grouping each term's rows by cross-listing. An offering
   * is titled by the listing its cross-listing is named for, or else the first with a title.
   */
  fun read(db: Connection): List<Offering> {
    data class Row(
      val term: Int,
      val subject: String,
      val number: Int,
      val offer: Int?,
      val title: String,
      val crossListing: String,
    )
    val rows = mutableListOf<Row>()
    db.createStatement().use { s ->
      s.executeQuery(
          "SELECT term_code, subject_code, course_number, offer, title, cross_listing FROM offerings " +
            "ORDER BY term_code, subject_code, course_number, offer"
        )
        .use { r ->
          while (r.next()) {
            rows.add(
              Row(
                r.getInt(1),
                r.getString(2),
                r.getString(3).toInt(),
                r.getObject(4)?.let { (it as Number).toInt() },
                r.getString(5) ?: "",
                r.getString(6),
              )
            )
          }
        }
    }
    return rows
      .groupBy { Triple(it.term, it.number, it.crossListing) }
      .map { (key, group) ->
        val named =
          group.firstOrNull { "${it.subject}-${it.number}" == key.third && it.title.isNotEmpty() }
            ?: group.firstOrNull { it.title.isNotEmpty() }
            ?: group.first()
        Offering(
          termCode = key.first,
          courseNumber = key.second,
          subjectCodes = group.map { it.subject }.distinct().sorted(),
          title = named.title,
          offers = group.map { it.subject to it.offer },
        )
      }
  }
}
