package com.madgrades.coursedb

import java.sql.Connection
import java.util.UUID

/**
 * Checks a build against the last published database, so no published ID stops working: each of its
 * offering and course IDs must be current or a legacy ID.
 */
object PublishedIds {
  /**
   * Rows for `legacy_ids/offerings.csv` that would keep [published]'s IDs working: one per offering
   * whose ID is neither in [courses] nor matched by [match], and one per such course, from its
   * first offering. Empty when every published ID still works.
   */
  fun missing(
    published: Connection,
    courses: List<Course>,
    match: LegacyMatch,
  ): List<LegacyOffering> {
    val known = HashSet<UUID>()
    for (c in courses) {
      known.add(c.id)
      c.offerings.mapTo(known) { it.id }
    }
    known.addAll(match.offerings.keys)
    known.addAll(match.courses.keys)

    val rows = mutableListOf<LegacyOffering>()
    published.query(
      "SELECT co.course_offering_id, co.course_id, co.term_code, co.course_number, " +
        "group_concat(o.subject_code, ' ') FROM course_offerings co " +
        "JOIN (SELECT DISTINCT course_offering_id, subject_code FROM offerings " +
        "ORDER BY subject_code) o USING (course_offering_id) " +
        "GROUP BY co.course_offering_id"
    ) { r ->
      rows.add(
        LegacyOffering(
          termCode = r.getInt(3),
          courseNumber = r.getString(4).toInt(),
          subjectCodes = r.getString(5).split(' ').sorted(),
          offeringId = UUID.fromString(r.getString(1)),
          courseId = UUID.fromString(r.getString(2)),
        )
      )
    }
    val firstOfferings =
      rows
        .groupBy { it.courseId }
        .mapValues { (_, o) ->
          o.minWith(compareBy({ it.termCode }, { it.subjectCodes.joinToString(" ") }))
        }
    return (rows.filter { it.offeringId !in known } +
        firstOfferings.filterKeys { it !in known }.values)
      .distinct()
      .sortedWith(compareBy({ it.termCode }, { it.courseNumber }, { it.offeringId.toString() }))
  }
}
