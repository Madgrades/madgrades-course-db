package com.madgrades.coursedb

import java.sql.Connection

/**
 * Normalizes instructor names from course-data into consistent `FIRST [MIDDLE] LAST [SUFFIX]`
 * ordering with single internal spaces.
 *
 * Historical UW DIR reports stored instructor names as `LAST,FIRST` (for example `SWANSON,SONA Z`
 * or `CARPENTER JR,T P`), while newer reports use `FIRST LAST`. A few rows also contain doubled
 * internal spaces or `FIRST LAST, SUFFIX` forms (for example `JAMES BROWN, JR.`).
 */
object InstructorNames {
  private val WHITESPACE = Regex("\\s+")

  /** Generational suffixes that may appear after a comma or at the end of the given-name part. */
  private val GENERATIONAL_SUFFIXES = setOf("JR", "SR", "II", "III", "IV")

  /** Credentials that may appear after a comma in `FIRST LAST, CREDENTIAL` names. */
  private val CREDENTIALS = setOf("MD", "PHD", "DO", "ESQ", "JD", "RN", "DDS", "DVM")

  /**
   * Normalizes [name] by trimming and collapsing internal whitespace, reordering `LAST,FIRST` (or
   * `LAST, FIRST`) names into `FIRST LAST`, dropping standalone punctuation placeholders (such as
   * `.`), and stripping trailing periods from single-letter initials and generational suffixes
   * (`JR.`, `SR.`).
   */
  fun normalize(name: String): String {
    val collapsed = name.trim().replace(WHITESPACE, " ")
    if (collapsed.isEmpty()) return ""
    if (',' !in collapsed) return cleanTokens(collapsed)

    val parts =
      collapsed.split(',').map { it.trim() }.filter { part -> part.any { it.isLetterOrDigit() } }

    val reordered =
      when (parts.size) {
        0 -> ""
        1 -> parts[0]
        2 -> reorderTwoParts(parts[0], parts[1])
        else -> reorderManyParts(parts)
      }
    return cleanTokens(reordered)
  }

  /**
   * Updates `instructors.name` in [db] in place for every row whose normalized name differs,
   * preserving `instructor_id`, `NULL` names, and all other columns. Returns the number of rows
   * updated.
   */
  fun normalizeTable(db: Connection): Int {
    val updates = mutableListOf<Pair<Long, String>>()
    db.query("SELECT rowid, name FROM instructors WHERE name IS NOT NULL") { r ->
      val rowid = r.getLong(1)
      val original = r.getString(2)
      val normalized = normalize(original)
      if (normalized != original) {
        updates.add(rowid to normalized)
      }
    }
    if (updates.isNotEmpty()) {
      db.batch("UPDATE instructors SET name = ? WHERE rowid = ?", updates) { (rowid, name) ->
        listOf(name, rowid)
      }
    }
    return updates.size
  }

  private fun reorderTwoParts(left: String, right: String): String {
    // Already `FIRST LAST, SUFFIX` or `FIRST LAST, CREDENTIAL` (e.g. `JAMES BROWN, JR.`).
    if (' ' in left && isSuffixOrCredential(right)) {
      return "$left $right"
    }
    // `LAST, FIRST MIDDLE SUFFIX` (e.g. `DITZLER,CHARLES ELMER IV`) moves the trailing suffix
    // after the surname rather than leaving it between the given name and surname.
    val rightTokens = right.split(' ')
    if (rightTokens.size >= 2 && isGenerationalSuffix(rightTokens.last())) {
      val given = rightTokens.dropLast(1).joinToString(" ")
      val suffix = rightTokens.last()
      return "$given $left $suffix"
    }
    return "$right $left"
  }

  private fun reorderManyParts(parts: List<String>): String {
    val surname = parts[0]
    val given = parts[1]
    val rest = parts.drop(2)
    return if (rest.all(::isSuffixOrCredential)) {
      "$given $surname ${rest.joinToString(" ")}"
    } else {
      "${parts.drop(1).joinToString(" ")} $surname"
    }
  }

  private fun cleanTokens(text: String): String {
    if (text.isEmpty()) return ""
    return text
      .split(' ')
      .mapNotNull { token ->
        when {
          // Drop standalone punctuation-only placeholders (e.g. `. NEHARIKA`, `NIXON .`).
          token.none { it.isLetterOrDigit() } -> null
          // Strip trailing period from single-letter initials (e.g. `A.` -> `A`).
          token.length == 2 && token[0].isLetter() && token[1] == '.' -> token.substring(0, 1)
          // Strip trailing period from generational suffixes (e.g. `JR.` -> `JR`, `SR.` -> `SR`).
          token.endsWith('.') && isGenerationalSuffix(token) -> token.dropLast(1)
          else -> token
        }
      }
      .joinToString(" ")
  }

  private fun isGenerationalSuffix(token: String): Boolean =
    token.removeSuffix(".").uppercase() in GENERATIONAL_SUFFIXES

  private fun isSuffixOrCredential(text: String): Boolean =
    isGenerationalSuffix(text) || stripPeriods(text) in CREDENTIALS

  private fun stripPeriods(text: String): String = text.replace(".", "").uppercase()
}
