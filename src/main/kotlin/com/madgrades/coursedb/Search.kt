package com.madgrades.coursedb

import java.sql.Connection

/**
 * Searches the tables [SearchIndex] writes, returning IDs best match first.
 *
 * Words match the start of indexed words ("calc" finds "Calculus"), whole words ranking higher,
 * except numbers and words of one or two letters, which match whole words, so "cs" finds Computer
 * Sciences' initials and not every word starting with "cs". A word attached to a number is split
 * from it: "math340" is "math 340".
 *
 * When a query finds fewer than [FEW] results, each word of four or more letters also matches the
 * indexed words one typo away, a letter added, removed, changed or two swapped.
 */
class Search(private val db: Connection) {
  private val vocabularies = HashMap<String, Set<String>>()

  /** Courses whose number, subjects or titles match any of [query]'s words, more matches first. */
  fun courses(query: String, limit: Int = 10) = search(COURSES, query, " OR ", limit)

  /** Subjects whose abbreviation or name match all of [query]'s words. */
  fun subjects(query: String, limit: Int = 10) = search(SUBJECTS, query, " AND ", limit)

  /** Instructors whose names, or their nicknames, match all of [query]'s words. */
  fun instructors(query: String, limit: Int = 10) = search(INSTRUCTORS, query, " AND ", limit)

  /**
   * A search table, ranked by BM25 with each indexed column's [weights], and boosted by how many
   * graded students its `grades` table counts.
   */
  private class Index(
    val table: String,
    val id: String,
    val grades: String,
    weights: List<Double>,
  ) {
    val rank =
      "bm25($table, 0, ${weights.joinToString()}) * " +
        "(1 + $POPULARITY * ln(1 + coalesce(g.graded, 0)))"
  }

  private fun search(index: Index, query: String, operator: String, limit: Int): List<String> {
    val words = queryWords(query)
    if (words.isEmpty()) return emptyList()
    val found = run(index, words.joinToString(operator) { term(it) }, limit)
    if (found.size >= minOf(FEW, limit)) return found
    val vocabulary = vocabularies.getOrPut(index.table) { vocabulary(index.table) }
    val corrected =
      words.joinToString(operator) { word ->
        val typos =
          if (word.length < 4 || word.all { it.isDigit() }) emptyList()
          else vocabulary.filter { oneTypoApart(word, it) }
        (listOf(term(word)) + typos.map { "\"$it\"" }).joinToString(" OR ", "(", ")")
      }
    return run(index, corrected, limit)
  }

  private fun run(index: Index, match: String, limit: Int) =
    db
      .prepareStatement(
        "SELECT s.${index.id} FROM ${index.table} s LEFT JOIN ${index.grades} g " +
          "USING (${index.id}) WHERE ${index.table} MATCH ? ORDER BY ${index.rank}, s.${index.id} " +
          "LIMIT ?"
      )
      .use { s ->
        s.setString(1, match)
        s.setInt(2, limit)
        s.executeQuery().use { r -> buildList { while (r.next()) add(r.getString(1)) } }
      }

  private fun vocabulary(table: String): Set<String> {
    db.createStatement().use {
      it.execute(
        "CREATE VIRTUAL TABLE IF NOT EXISTS temp.${table}_vocabulary USING fts5vocab(main, $table, row)"
      )
    }
    return buildSet {
      db.query("SELECT term FROM temp.${table}_vocabulary") { add(it.getString(1)) }
    }
  }

  companion object {
    /** Below this many results, a query is retried with typos corrected. */
    const val FEW = 5

    /**
     * How much popularity boosts a match: a course with 10,000 graded students ranks as if it
     * matched about 50% better than one with none.
     */
    private const val POPULARITY = 0.05

    // A match in a course's number counts most, then in its subjects, then its titles. Synonyms
    // count least, so "Calculus 2" ranks above "Calculus II" for "calculus 2".
    private val COURSES =
      Index("course_search", "course_id", "course_grades", listOf(4.0, 2.0, 1.0, 0.5))
    private val SUBJECTS =
      Index("subject_search", "subject_code", "subject_grades", listOf(2.0, 1.0, 0.5))
    private val INSTRUCTORS =
      Index("instructor_search", "instructor_id", "instructor_grades", listOf(1.0, 0.5))

    internal fun queryWords(query: String) =
      words(query.replace(Regex("(?<=\\p{L})(?=\\p{N})|(?<=\\p{N})(?=\\p{L})"), " "))

    /** A word as an FTS5 query. A whole-word match counts twice, so it ranks above a prefix. */
    private fun term(word: String) =
      if (word.length < 3 || word.all { it.isDigit() }) "\"$word\"" else "(\"$word\" OR \"$word\"*)"

    /**
     * Whether [a] becomes [b] with one letter added, removed or changed, or two adjacent letters
     * swapped.
     */
    internal fun oneTypoApart(a: String, b: String): Boolean {
      if (a == b || kotlin.math.abs(a.length - b.length) > 1) return false
      val prefix = a.zip(b).takeWhile { (x, y) -> x == y }.size
      val x = a.substring(prefix)
      val y = b.substring(prefix)
      return when {
        x.length == y.length ->
          x.drop(1) == y.drop(1) ||
            (x.length >= 2 && x[0] == y[1] && x[1] == y[0] && x.drop(2) == y.drop(2))
        x.length > y.length -> x.drop(1) == y
        else -> y.drop(1) == x
      }
    }
  }
}
