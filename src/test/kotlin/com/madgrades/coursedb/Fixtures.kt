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
          "CREATE TABLE teachings (term_code INTEGER, subject_code TEXT, course_number TEXT, " +
            "offer INTEGER, session TEXT, component TEXT, section TEXT, instructor_id TEXT)"
        )
        s.execute(
          "CREATE TABLE grades (term_code INTEGER, subject_code TEXT, course_number TEXT, " +
            "section TEXT, a_count INTEGER, ab_count INTEGER, b_count INTEGER, bc_count INTEGER, " +
            "c_count INTEGER, d_count INTEGER, f_count INTEGER, s_count INTEGER, u_count INTEGER, " +
            "cr_count INTEGER, n_count INTEGER, p_count INTEGER, i_count INTEGER, " +
            "nw_count INTEGER, nr_count INTEGER, other_count INTEGER)"
        )
        s.execute(
          "CREATE TABLE subjects (subject_code TEXT, abbreviation TEXT, name TEXT, " +
            "short_description TEXT)"
        )
        s.execute("CREATE TABLE instructors (instructor_id TEXT, name TEXT)")
      }
    }
  }

  fun offerings(vararg rows: String) = insert("offerings", 7, rows)

  fun sections(vararg rows: String) = insert("sections", 7, rows)

  fun teachings(vararg rows: String) = insert("teachings", 8, rows)

  /**
   * Grade rows: term, subject, number, section, then A, AB, B, BC, C, D and F counts, and
   * optionally S, U, CR, N, P, I, NW, NR and other counts, which are otherwise 0 (NULL when the A
   * count is, as in a redacted row).
   */
  fun grades(vararg rows: String) =
    insert(
      "grades",
      20,
      rows
        .map { row ->
          if (row.split(',').size != 11) row
          else row + (if (row.split(',')[4].isEmpty()) ",,,,,,,,," else ",0,0,0,0,0,0,0,0,0")
        }
        .toTypedArray(),
    )

  fun subjects(vararg rows: String) = insert("subjects", 4, rows)

  fun instructors(vararg rows: String) = insert("instructors", 2, rows)

  fun connect(): Connection = open(path)

  companion object {
    fun open(path: Path): Connection = DriverManager.getConnection("jdbc:sqlite:$path")
  }

  private fun insert(table: String, columns: Int, rows: Array<out String>): CourseDataDb {
    connect().use { db ->
      db
        .prepareStatement("INSERT INTO $table VALUES (${List(columns) { "?" }.joinToString()})")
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

internal fun offering(term: Int, number: Int, vararg subjects: String, title: String = "") =
  Offering(term, number, subjects.toList().sorted(), title)

/** Runs [sql] against [db], returning each row's columns as strings. */
internal fun rows(db: Connection, sql: String): List<List<String?>> =
  db.createStatement().use { s ->
    s.executeQuery(sql).use { r ->
      buildList { while (r.next()) add((1..r.metaData.columnCount).map { r.getString(it) }) }
    }
  }
