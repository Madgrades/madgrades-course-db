package com.madgrades.coursedb

import com.madgrades.coursedb.config.Synonyms as SynonymsConfig
import java.nio.file.Path
import java.sql.Connection

/**
 * Full-text search tables for courses, subjects and instructors, which [Search] queries, and for
 * course descriptions, which the API searches. Each but the descriptions' is an FTS5 table whose
 * `aliases` column holds the synonyms of the words in its other columns, so a query for "ii" finds
 * "Calculus 2" and one for "jim" finds "James" without expanding the query.
 */
object SearchIndex {
  /** The tokenizer every search table uses, which [Search] splits queries like. */
  const val TOKENIZER = "unicode61 remove_diacritics 2"

  /**
   * Writes the search tables. [courseSynonyms] expand course titles and subject names, [nicknames]
   * expand instructor names.
   */
  fun write(db: Connection, courseSynonyms: Synonyms, nicknames: Synonyms) {
    db.createStatement().use { s ->
      s.execute(
        "CREATE VIRTUAL TABLE course_search USING fts5(course_id UNINDEXED, number, subjects, " +
          "titles, aliases, tokenize = '$TOKENIZER')"
      )
      s.execute(
        "CREATE VIRTUAL TABLE course_description_search USING fts5(course_id UNINDEXED, " +
          "description, tokenize = '$TOKENIZER')"
      )
      s.execute(
        "CREATE VIRTUAL TABLE subject_search USING fts5(subject_code UNINDEXED, abbreviation, " +
          "name, aliases, tokenize = '$TOKENIZER')"
      )
      s.execute(
        "CREATE VIRTUAL TABLE instructor_search USING fts5(instructor_id UNINDEXED, name, " +
          "aliases, tokenize = '$TOKENIZER')"
      )
    }
    writeCourses(db, courseSynonyms)
    writeDescriptions(db)
    writeSubjects(db, courseSynonyms)
    writeInstructors(db, nicknames)
  }

  private fun writeCourses(db: Connection, synonyms: Synonyms) {
    val subjects = HashMap<String, MutableSet<String>>()
    val titles = HashMap<String, MutableSet<String>>()
    val numbers = sortedMapOf<String, String>()
    db.query("SELECT course_id, course_number FROM courses") {
      numbers[it.getString(1)] = it.getString(2)
    }
    db.query(
      "SELECT DISTINCT co.course_id, s.abbreviation, s.name, s.display_name " +
        "FROM course_offerings co JOIN offerings o USING (course_offering_id) " +
        "JOIN subjects s USING (subject_code)"
    ) { r ->
      subjects
        .getOrPut(r.getString(1)) { sortedSetOf() }
        .addAll(subjectWords(r.getString(2), r.getString(3), r.getString(4)))
    }
    // Every report title and the full title, so a course is found by either's words.
    db.query(
      "SELECT DISTINCT course_id, title FROM course_offerings WHERE title != '' " +
        "UNION SELECT course_id, full_title FROM courses WHERE full_title IS NOT NULL"
    ) { r ->
      titles.getOrPut(r.getString(1)) { sortedSetOf() }.add(r.getString(2))
    }
    // Each course's row has its course_grades row's rowid, so the API joins a search's matches to
    // their totals by rowid, to rank them, without reading each one's course ID from the FTS5
    // table's content, which costs about as much as ranking it. Every course has a totals row.
    db.batch(
      "INSERT INTO course_search (rowid, course_id, number, subjects, titles, aliases) " +
        "SELECT rowid, course_id, ?, ?, ?, ? FROM course_grades WHERE course_id = ?",
      numbers.keys.toList(),
    ) { id ->
      val subjectText = distinctWords(subjects[id].orEmpty())
      val titleText = distinctWords(titles[id].orEmpty())
      listOf(numbers[id], subjectText, titleText, synonyms.aliases("$subjectText $titleText"), id)
    }
  }

  /**
   * Indexes each course's current Guide description in a table of its own, numbered as its
   * course_search row, so a search can rank description matches apart from, and below, matches of
   * its number, subjects and titles.
   */
  private fun writeDescriptions(db: Connection) {
    db.createStatement().use { s ->
      s.execute(
        "INSERT INTO course_description_search (rowid, course_id, description) " +
          "SELECT g.rowid, d.course_id, d.text FROM current_course_description d " +
          "JOIN course_grades g USING (course_id) WHERE d.text IS NOT NULL"
      )
    }
  }

  private fun writeSubjects(db: Connection, synonyms: Synonyms) {
    val rows = mutableListOf<List<String>>()
    db.query(
      "SELECT subject_code, abbreviation, name, display_name FROM subjects ORDER BY subject_code"
    ) { r ->
      val abbreviation = r.getString(2).orEmpty()
      val names = listOfNotNull(r.getString(3), r.getString(4))
      val name = distinctWords(names)
      rows.add(
        listOf(
          r.getString(1),
          "$abbreviation ${compact(abbreviation)}",
          name,
          synonyms.aliases(name) + " " + names.map(::initials).distinct().joinToString(" "),
        )
      )
    }
    db.batch("INSERT INTO subject_search VALUES (?, ?, ?, ?)", rows) { it }
  }

  private fun writeInstructors(db: Connection, nicknames: Synonyms) {
    val rows = mutableListOf<List<String>>()
    db.query("SELECT instructor_id, name FROM instructors ORDER BY instructor_id") { r ->
      val name = r.getString(2).orEmpty()
      rows.add(listOf(r.getString(1), name, nicknames.aliases(name)))
    }
    db.batch("INSERT INTO instructor_search VALUES (?, ?, ?)", rows) { it }
  }

  /**
   * The words a subject is searched by: its abbreviation, also without spaces ("COMP SCI" and
   * "compsci"), its names, and their initials ("cs" for Computer Sciences).
   */
  private fun subjectWords(
    abbreviation: String?,
    name: String?,
    displayName: String?,
  ): List<String> =
    (listOfNotNull(abbreviation, abbreviation?.let(::compact)) +
        listOfNotNull(name, displayName).flatMap { listOf(it, initials(it)) })
      .filter { it.isNotBlank() }

  /**
   * The words of [texts], each once, so a course renamed several times doesn't rank higher for the
   * words its titles share.
   */
  private fun distinctWords(texts: Collection<String>) =
    texts.flatMap(::words).distinct().joinToString(" ")

  private fun compact(abbreviation: String) =
    if (' ' in abbreviation) abbreviation.filter { it.isLetterOrDigit() } else ""

  private fun initials(name: String) =
    words(name).filter { it != "and" && it != "of" }.joinToString("") { it.take(1) }
}

/**
 * Groups of words that mean the same, such as "ii", "2", "two" and "second". A word in several
 * groups has the words of all of them as synonyms.
 */
class Synonyms(groups: List<List<String>>) {
  private val synonyms: Map<String, Set<String>> =
    buildMap<String, MutableSet<String>> {
      for (group in groups.map { g -> g.map { it.trim().lowercase() } }) {
        for (word in group) getOrPut(word) { sortedSetOf() }.addAll(group - word)
      }
    }

  /** The synonyms of [text]'s words that aren't in it, space-separated. */
  fun aliases(text: String): String {
    val words = words(text).toSet()
    return words
      .flatMap { synonyms[it].orEmpty() }
      .filter { it !in words }
      .distinct()
      .joinToString(" ")
  }

  companion object {
    /** Reads a `config/` synonyms file. */
    fun read(path: Path) =
      Synonyms(readTextproto(path, SynonymsConfig.newBuilder()).groupsList.map { it.wordsList })
  }
}

/** [text]'s words as [SearchIndex.TOKENIZER] splits them, lowercase. */
internal fun words(text: String): List<String> =
  text.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
