package com.madgrades.coursedb

/**
 * Where each code in a ledger leads. [targets] maps every code, current or retired, to the current
 * ID it resolves to, and [canonical] maps each current ID to its own code.
 */
data class Codebook(
  val rows: List<CodeRow>,
  val targets: Map<String, String>,
  val canonical: Map<String, String>,
)

/**
 * A build's current IDs that have no code yet. It's the one build failure `assign-codes` fixes, so
 * `build` exits with [EXIT_CODE] for it and CI can tell it from the others.
 */
class MissingCodes(message: String) : IllegalStateException(message) {
  companion object {
    const val EXIT_CODE = 3
  }
}

/**
 * Gives courses and instructors permanent numbers and resolves their codes. A number is given once
 * and never changes or goes away: when a course's ID is replaced, its old row's code leads to the
 * course that replaced it, through the legacy IDs.
 */
object Codebooks {
  /**
   * The rows to append to [rows] so each of [ids] has a code, numbered on from the last row in
   * [ids]' order. An ID has a code already when it has a row, or when a legacy ID that now leads to
   * it (in [legacy]) has one.
   */
  fun assign(
    rows: List<CodeRow>,
    ids: List<String>,
    legacy: Map<String, String>,
    codes: ShortCodes,
  ): List<CodeRow> {
    val coded = rows.mapTo(HashSet()) { legacy[it.id] ?: it.id }
    var next = (rows.maxOfOrNull { it.number } ?: 0) + 1
    return ids.distinct().filter { it !in coded }.map { CodeRow(next, it, codes.encode(next++)) }
  }

  /**
   * Resolves [rows] against the current [ids] and the [legacy] IDs that lead to them. An ID's own
   * row gives its code; an ID without one takes the lowest-numbered code of the legacy IDs that
   * lead to it. With [subset], for a [Fixture] of a few courses, rows whose ID is neither current
   * nor legacy are left out rather than failing.
   *
   * @throws IllegalStateException when a row's code isn't its number's, the rows aren't numbered 1,
   *   2, 3 and so on, an ID has two rows, or, unless [subset], a row's ID is neither current nor
   *   legacy.
   * @throws MissingCodes when a current ID has no code: `assign-codes` adds them.
   */
  fun resolve(
    rows: List<CodeRow>,
    ids: Set<String>,
    legacy: Map<String, String>,
    codes: ShortCodes,
    subset: Boolean = false,
  ): Codebook {
    rows.forEachIndexed { i, row ->
      check(row.number == i + 1) { "Code ledger row ${i + 1} has number ${row.number}." }
      val code = codes.encode(row.number)
      check(row.code == code) {
        "Code ${row.code} of number ${row.number} would now be $code. Codes never change."
      }
    }
    rows
      .groupBy { it.id }
      .values
      .firstOrNull { it.size > 1 }
      ?.let { error("${it.first().id} has several codes: ${it.map { r -> r.code }}") }

    val targets = LinkedHashMap<String, String>()
    val kept = mutableListOf<CodeRow>()
    for (row in rows) {
      val target = if (row.id in ids) row.id else legacy[row.id]
      if (target == null && subset) continue
      checkNotNull(target) {
        "Code ${row.code}'s ${row.id} is neither current nor a legacy ID. Codes never go away."
      }
      targets[row.code] = target
      kept.add(row)
    }
    val canonical = HashMap<String, String>()
    for (row in kept.sortedBy { if (it.id in ids) 0 else 1 }) {
      canonical.putIfAbsent(targets.getValue(row.code), row.code)
    }
    val uncoded = ids.filter { it !in canonical }
    if (uncoded.isNotEmpty()) {
      throw MissingCodes(
        "${uncoded.size} IDs have no code, such as ${uncoded.first()}. Run assign-codes to add them."
      )
    }
    return Codebook(kept, targets, canonical)
  }

  /** The rows of a published ledger that [rows] no longer has as they were. */
  fun changed(published: List<CodeRow>, rows: List<CodeRow>): List<CodeRow> {
    val current = rows.toSet()
    return published.filter { it !in current }
  }
}
