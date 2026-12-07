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
          "CREATE TABLE grades (term_code INTEGER, subject_code TEXT, course_number TEXT, " +
            "section TEXT, num_grades INTEGER)"
        )
      }
    }
  }

  fun offerings(vararg rows: String) = insert("offerings", 7, rows)

  fun sections(vararg rows: String) = insert("sections", 7, rows)

  fun grades(vararg rows: String) = insert("grades", 5, rows)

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
