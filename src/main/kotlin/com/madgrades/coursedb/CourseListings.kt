package com.madgrades.coursedb

import java.sql.Connection

/**
 * A course's listing in the latest term it was offered, with how many students its grade reports
 * counted under that listing: [latest] in that term and [total] in every term.
 */
data class LatestListing(
  val courseId: String,
  val subjectCode: String,
  val abbreviation: String,
  val latest: Long,
  val total: Long,
)

/**
 * The listings a course page's heading shows: those of the course's latest term, the main one
 * first. A cross-listed course is known by the listing most of its students took.
 */
object CourseListings {
  /**
   * [listings] by course, each course's in heading order: most students in the latest term first,
   * then most in every term, then by abbreviation, so a term without grades yet still has an order.
   */
  fun order(listings: List<LatestListing>): Map<String, List<String>> =
    listings
      .groupBy { it.courseId }
      .mapValues { (_, l) ->
        l.sortedWith(
            compareBy<LatestListing>(
              { -it.latest },
              { -it.total },
              { it.abbreviation },
              { it.subjectCode },
            )
          )
          .map { it.subjectCode }
      }

  /** Writes `course_listings` from the linked offerings and grades. */
  fun write(db: Connection) {
    val students = COUNTS.joinToString(" + ") { "coalesce(${it}_count, 0)" }
    val listings = mutableListOf<LatestListing>()
    db.query(
      "WITH latest AS (SELECT course_id, max(term_code) AS term_code FROM course_offerings " +
        "GROUP BY course_id), " +
        "listings AS (SELECT DISTINCT co.course_id, o.subject_code FROM latest l " +
        "JOIN course_offerings co ON co.course_id = l.course_id AND co.term_code = l.term_code " +
        "JOIN offerings o ON o.course_offering_id = co.course_offering_id), " +
        "students AS (SELECT co.course_id, g.subject_code, " +
        "sum(CASE WHEN co.term_code = l.term_code THEN g.n END) AS latest, sum(g.n) AS total " +
        "FROM (SELECT course_offering_id, subject_code, $students AS n FROM grades " +
        "WHERE course_offering_id IS NOT NULL) g " +
        "JOIN course_offerings co USING (course_offering_id) JOIN latest l USING (course_id) " +
        "GROUP BY co.course_id, g.subject_code) " +
        "SELECT li.course_id, li.subject_code, coalesce(s.abbreviation, li.subject_code), " +
        "coalesce(st.latest, 0), coalesce(st.total, 0) FROM listings li " +
        "LEFT JOIN (SELECT DISTINCT subject_code, abbreviation FROM subjects) s " +
        "USING (subject_code) LEFT JOIN students st USING (course_id, subject_code)"
    ) { r ->
      listings.add(
        LatestListing(r.getString(1), r.getString(2), r.getString(3), r.getLong(4), r.getLong(5))
      )
    }
    db.execute(
      "CREATE TABLE course_listings (course_id TEXT NOT NULL REFERENCES courses, " +
        "position INTEGER NOT NULL, " +
        "subject_code TEXT NOT NULL REFERENCES subjects (subject_code), " +
        "PRIMARY KEY (course_id, position)) WITHOUT ROWID"
    )
    db.batch(
      "INSERT INTO course_listings VALUES (?, ?, ?)",
      order(listings).flatMap { (course, subjects) ->
        subjects.mapIndexed { i, subject -> Triple(course, i, subject) }
      },
    ) { (course, position, subject) ->
      listOf(course, position, subject)
    }
  }

  private val COUNTS =
    listOf("a", "ab", "b", "bc", "c", "d", "f", "s", "u", "cr", "n", "p", "i", "nw", "nr", "other")
}
