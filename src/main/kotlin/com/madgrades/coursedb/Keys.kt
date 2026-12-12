package com.madgrades.coursedb

import java.sql.Connection

/**
 * Keys for course-data's tables, which its export writes without any: an integer surrogate key on
 * `offerings`, `sections`, `meetings`, `teachings` and `grades`, and foreign keys for every join
 * the API makes between them and course-db's own tables. A natural key won't do: `offer` is null
 * for the terms before schedules have offer numbers, and SQLite matches no foreign key through a
 * null column, so a section points at its offering's `offering_id` instead.
 */
object Keys {
  /** A section's listing and offer, the columns that name its offering. */
  private const val OFFERING = "term_code, subject_code, course_number, offer"

  /** A meeting's or teaching's section. */
  private const val SECTION = "$OFFERING, session, component, section"

  /**
   * Rebuilds course-data's tables with their keys. Runs after [Build] links offerings and grades to
   * course offerings and before anything else refers to subjects or instructors.
   */
  fun write(db: Connection) {
    db.execute(
      "CREATE UNIQUE INDEX subjects_key ON subjects (subject_code)",
      "CREATE UNIQUE INDEX instructors_key ON instructors (instructor_id)",
    )
    rebuild(
      db,
      "offerings",
      "offering_id INTEGER PRIMARY KEY",
      "FOREIGN KEY (subject_code) REFERENCES subjects (subject_code), " +
        "FOREIGN KEY (course_offering_id) REFERENCES course_offerings",
      "SELECT rowid, t.* FROM offerings t",
    )
    rebuild(
      db,
      "sections",
      "section_id INTEGER PRIMARY KEY, offering_id INTEGER NOT NULL REFERENCES offerings",
      "",
      "SELECT t.rowid, " +
        "(SELECT o.offering_id FROM offerings o WHERE ${matching("o", "t", OFFERING)}), t.* " +
        "FROM sections t",
    )
    for (child in listOf("meetings", "teachings")) {
      rebuild(
        db,
        child,
        "${child.removeSuffix("s")}_id INTEGER PRIMARY KEY, " +
          "section_id INTEGER NOT NULL REFERENCES sections",
        if (child == "teachings")
          "FOREIGN KEY (instructor_id) REFERENCES instructors (instructor_id)"
        else "",
        "SELECT t.rowid, " +
          "(SELECT s.section_id FROM sections s WHERE ${matching("s", "t", SECTION)}), t.* " +
          "FROM $child t",
      )
    }
    // Provenance and the materialized views refer to a grade by its rowid, which grade_id keeps.
    rebuild(
      db,
      "grades",
      "grade_id INTEGER PRIMARY KEY",
      "FOREIGN KEY (subject_code) REFERENCES subjects (subject_code), " +
        "FOREIGN KEY (course_offering_id) REFERENCES course_offerings",
      "SELECT rowid, t.* FROM grades t",
    )
  }

  /**
   * Fails with every row whose foreign key names nothing, as `PRAGMA foreign_key_check` lists them:
   * the table, the row and the table it should refer to.
   */
  fun check(db: Connection) {
    val broken = mutableListOf<String>()
    db.query("PRAGMA foreign_key_check") { r ->
      broken += "${r.getString(1)} row ${r.getLong(2)} refers to a missing ${r.getString(3)} row"
    }
    check(broken.isEmpty()) {
      "${broken.size} rows refer to rows that don't exist, such as:\n" +
        broken.take(20).joinToString("\n")
    }
  }

  /** Columns `a.c = b.c` for each of [columns], null matching null. */
  private fun matching(a: String, b: String, columns: String) =
    columns.split(", ").joinToString(" AND ") { "$a.$it IS $b.$it" }

  /**
   * Replaces [table] with a copy whose first column is [key] and that ends with [constraints],
   * filled by [select], keeping its columns and indexes.
   */
  private fun rebuild(
    db: Connection,
    table: String,
    key: String,
    constraints: String,
    select: String,
  ) {
    val columns = mutableListOf<String>()
    db.query("PRAGMA table_info($table)") { columns += "${it.getString(2)} ${it.getString(3)}" }
    val indexes = mutableListOf<String>()
    db.query("SELECT sql FROM sqlite_master WHERE type = 'index' AND tbl_name = '$table'") {
      it.getString(1)?.let { sql -> indexes += sql }
    }
    val body = (listOf(key) + columns + listOfNotNull(constraints.ifEmpty { null }))
    db.execute(
      "CREATE TABLE ${table}_keyed (${body.joinToString(", ")})",
      "INSERT INTO ${table}_keyed $select",
      "DROP TABLE $table",
      "ALTER TABLE ${table}_keyed RENAME TO $table",
      *indexes.toTypedArray(),
    )
  }
}
