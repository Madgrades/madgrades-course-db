package com.madgrades.coursedb

import java.sql.Connection

/**
 * A row of the `period` table: a term, or an academic year of a fall, the spring after it and the
 * summer after that, as UW's term codes count them (docs/DATA-HISTORY.md in madgrades.com). Dates
 * are approximate.
 */
data class Period(
  val id: String,
  val kind: String,
  val label: String,
  val startsOn: String,
  val endsOn: String,
  val termCode: Int?,
  val academicYearId: String?,
)

/** The shared calendar that every fact keys to, generated from rules, never by hand. */
object Periods {
  private val ACADEMIC_YEAR = Regex("""ay:(\d{4})-(\d{2})""")
  private val TERM = Regex("""term:(\d{4})""")

  fun termId(termCode: Int) = "term:$termCode"

  /** The id of the academic year starting in the fall of [start]: `ay:2024-25` for 2024. */
  fun academicYearId(start: Int) = "ay:$start-${"%02d".format((start + 1) % 100)}"

  /** The academic year of a term: the year its code names, which ends with its summer. */
  fun academicYearOf(termCode: Int) = academicYearId(yearStartOf(termCode))

  private fun yearStartOf(termCode: Int) = 1900 + termCode / 10 - 1

  /**
   * The fall, spring and summer term codes of the academic year starting in the fall of [start].
   */
  fun termCodes(start: Int): List<Int> =
    (start - 1900 + 1).let { listOf(2, 4, 6).map { s -> it * 10 + s } }

  /** The year an academic year id starts in, or null for another kind of period. */
  fun yearStart(periodId: String): Int? {
    val match = ACADEMIC_YEAR.matchEntire(periodId) ?: return null
    val start = match.groupValues[1].toInt()
    require((start + 1) % 100 == match.groupValues[2].toInt()) { "$periodId is not one year" }
    return start
  }

  /** The academic years that [periodIds], academic years and terms, fall in. */
  fun yearsOf(periodIds: Iterable<String>): Set<Int> =
    periodIds.mapNotNullTo(LinkedHashSet()) { id ->
      yearStart(id) ?: TERM.matchEntire(id)?.let { yearStartOf(it.groupValues[1].toInt()) }
    }

  /** Each academic year starting in [starts], then its terms, in order. */
  fun forYears(starts: Set<Int>): List<Period> =
    starts.sorted().flatMap { start ->
      val year = academicYearId(start)
      val end = start + 1
      val (fall, spring, summer) = termCodes(start)
      listOf(
        Period(
          year,
          "academic_year",
          year.removePrefix("ay:"),
          "$start-09-01",
          "$end-08-31",
          null,
          null,
        ),
        Period(termId(fall), "term", "Fall $start", "$start-09-01", "$start-12-31", fall, year),
        Period(termId(spring), "term", "Spring $end", "$end-01-01", "$end-05-31", spring, year),
        Period(termId(summer), "term", "Summer $end", "$end-06-01", "$end-08-31", summer, year),
      )
    }

  /** Writes `period` with [periods], and an empty `period_member` for pooled ranges to come. */
  fun write(db: Connection, periods: List<Period>) {
    db.execute(
      "CREATE TABLE period (period_id TEXT PRIMARY KEY, " +
        "kind TEXT NOT NULL CHECK (kind IN " +
        "('term', 'academic_year', 'award_year', 'calendar_year', 'pooled')), " +
        "label TEXT NOT NULL, starts_on TEXT NOT NULL, ends_on TEXT NOT NULL, " +
        "term_code INTEGER UNIQUE, academic_year_id TEXT REFERENCES period(period_id), " +
        "CHECK ((kind = 'term') = (term_code IS NOT NULL)), " +
        "CHECK ((kind = 'term') = (academic_year_id IS NOT NULL)), " +
        "CHECK (starts_on <= ends_on)) STRICT",
      "CREATE TABLE period_member (pooled_id TEXT NOT NULL REFERENCES period(period_id), " +
        "member_id TEXT NOT NULL REFERENCES period(period_id), " +
        "PRIMARY KEY (pooled_id, member_id)) STRICT",
    )
    db.batch("INSERT INTO period VALUES (?, ?, ?, ?, ?, ?, ?)", periods) {
      listOf(it.id, it.kind, it.label, it.startsOn, it.endsOn, it.termCode, it.academicYearId)
    }
  }
}
