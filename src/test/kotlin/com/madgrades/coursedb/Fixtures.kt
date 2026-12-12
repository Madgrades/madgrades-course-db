package com.madgrades.coursedb

import java.nio.file.Path
import java.sql.Connection
import java.sql.DriverManager

/**
 * A course-data database at [path] with the columns course-db reads. Rows are comma-separated, with
 * empty fields as NULL.
 */
internal class CourseDataDb(val path: Path) {
  init {
    connect().use { db ->
      db.createStatement().use { s ->
        s.execute(
          "CREATE TABLE offerings (term_code INTEGER, subject_code TEXT, course_number TEXT, " +
            "offer INTEGER, title TEXT, cross_listing TEXT, cross_listing_basis TEXT)"
        )
        s.execute(
          "CREATE TABLE sections (term_code INTEGER, subject_code TEXT, course_number TEXT, " +
            "offer INTEGER, session TEXT, component TEXT, section TEXT)"
        )
        s.execute(
          "CREATE TABLE meetings (term_code INTEGER, subject_code TEXT, course_number TEXT, " +
            "offer INTEGER, session TEXT, component TEXT, section TEXT, start_time TEXT)"
        )
        s.execute(
          "CREATE TABLE teachings (term_code INTEGER, subject_code TEXT, course_number TEXT, " +
            "offer INTEGER, session TEXT, component TEXT, section TEXT, instructor_id TEXT)"
        )
        s.execute(
          "CREATE TABLE grades (term_code INTEGER, subject_code TEXT, course_number TEXT, " +
            "section TEXT, a_count INTEGER, ab_count INTEGER, b_count INTEGER, bc_count INTEGER, " +
            "c_count INTEGER, d_count INTEGER, f_count INTEGER, s_count INTEGER, u_count INTEGER, " +
            "cr_count INTEGER, n_count INTEGER, p_count INTEGER, i_count INTEGER, " +
            "nw_count INTEGER, nr_count INTEGER, other_count INTEGER, section_extra TEXT, " +
            "occurrence INTEGER)"
        )
        s.execute(
          "CREATE TABLE subjects (subject_code TEXT, abbreviation TEXT, name TEXT, " +
            "short_description TEXT)"
        )
        s.execute("CREATE TABLE instructors (instructor_id TEXT, name TEXT)")
      }
    }
  }

  /** Offerings, and a bare row for each subject not in `subjects` yet, as course-data has. */
  fun offerings(vararg rows: String) = apply {
    for (row in rows) {
      val subject = row.split(',')[1]
      if (!exists("subjects", "subject_code", listOf(subject)))
        insert("subjects", 1, arrayOf(subject))
      insert("offerings", 7, arrayOf(row))
    }
  }

  fun sections(vararg rows: String) = insert("sections", 7, rows)

  /** Teachings, and the section of each that isn't already there. */
  fun teachings(vararg rows: String) = apply {
    for (row in rows) {
      val section = row.split(',').take(7)
      if (
        !exists(
          "sections",
          "term_code, subject_code, course_number, offer, session, component, section",
          section,
        )
      )
        sections(section.joinToString(","))
      insert("teachings", 8, arrayOf(row))
    }
  }

  private fun exists(table: String, columns: String, values: List<String>): Boolean =
    connect().use { db ->
      db
        .prepareStatement(
          "SELECT 1 FROM $table WHERE " + columns.split(", ").joinToString(" AND ") { "$it IS ?" }
        )
        .use { s ->
          values.forEachIndexed { i, f -> s.setObject(i + 1, f.ifEmpty { null }) }
          s.executeQuery().use { it.next() }
        }
    }

  /**
   * Grade rows: term, subject, number, section, then A, AB, B, BC, C, D and F counts, and
   * optionally S, U, CR, N, P, I, NW, NR and other counts, which are otherwise 0 (NULL when the A
   * count is, as in a redacted row), then optionally the extra section number and occurrence. A row
   * of A to F counts and the section fields leaves out the other grades' counts.
   */
  fun grades(vararg rows: String) = apply {
    for (row in rows) {
      val fields = row.split(',')
      val full =
        if (fields.size != 11 && fields.size != 13) fields
        else {
          val others = List(9) { if (fields[4].isEmpty()) "" else "0" }
          fields.take(11) + others + fields.drop(11)
        }
      insert("grades", full.size, arrayOf(full.joinToString(",")))
    }
  }

  /** Subjects, filling in a bare row [offerings] added. */
  fun subjects(vararg rows: String) = apply {
    connect().use { db ->
      db.prepareStatement("DELETE FROM subjects WHERE subject_code = ? AND name IS NULL").use { s ->
        for (row in rows) {
          s.setString(1, row.split(',')[0])
          s.executeUpdate()
        }
      }
    }
    insert("subjects", 4, rows)
  }

  fun instructors(vararg rows: String) = insert("instructors", 2, rows)

  fun instructors(vararg rows: Pair<String, String?>) = apply {
    connect().use { db ->
      db.prepareStatement("INSERT INTO instructors (instructor_id, name) VALUES (?, ?)").use { s ->
        for ((id, name) in rows) {
          s.setString(1, id)
          s.setObject(2, name)
          s.executeUpdate()
        }
      }
    }
  }

  fun connect(): Connection = open(path)

  companion object {
    fun open(path: Path): Connection = DriverManager.getConnection("jdbc:sqlite:$path")
  }

  private fun insert(table: String, columns: Int, rows: Array<out String>): CourseDataDb {
    connect().use { db ->
      db
        .prepareStatement(
          "INSERT INTO $table (${columnNames(db, table).take(columns).joinToString()}) " +
            "VALUES (${List(columns) { "?" }.joinToString()})"
        )
        .use { s ->
          for (row in rows) {
            val fields = row.split(',')
            require(fields.size == columns) { "$table row has ${fields.size} fields: $row" }
            fields.forEachIndexed { i, f -> s.setObject(i + 1, f.ifEmpty { null }) }
            s.executeUpdate()
          }
        }
    }
    return this
  }
}

private fun columnNames(db: Connection, table: String): List<String> =
  rows(db, "SELECT name FROM pragma_table_info('$table') ORDER BY cid").map { it.single()!! }

internal fun offering(term: Int, number: Int, vararg subjects: String, title: String = "") =
  Offering(term, number, subjects.toList().sorted(), title)

/** Runs [sql] against [db], returning each row's columns as strings. */
internal fun rows(db: Connection, sql: String): List<List<String?>> =
  db.createStatement().use { s ->
    s.executeQuery(sql).use { r ->
      buildList { while (r.next()) add((1..r.metaData.columnCount).map { r.getString(it) }) }
    }
  }

/** The short codes config/short_codes.textproto sets up. */
internal val SHORT_CODES = ShortCodes.read(Path.of("config/short_codes.textproto"))

/** Code ledgers giving every course and instructor in course-data's database at [input] a code. */
internal fun codesFor(
  input: Path,
  legacy: List<LegacyOffering> = emptyList(),
  splits: List<Split> = emptyList(),
): CodeLedgers {
  val (courses, instructors) =
    Build.assignCodes(input, legacy, splits, CodeLedgers(SHORT_CODES, emptyList(), emptyList()))
  return CodeLedgers(SHORT_CODES, courses, instructors)
}
