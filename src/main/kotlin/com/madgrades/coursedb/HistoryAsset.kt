package com.madgrades.coursedb

import java.nio.file.Files
import java.nio.file.Path
import java.sql.Connection

/**
 * The release's second asset, `course-history.sqlite`: the superseded versions of every fact
 * (docs/DATA-HISTORY.md in madgrades.com). The build writes the `_history` tables into the served
 * database with the current ones; this moves them out, with copies of the tables they reference, so
 * the served file holds only what visitors read.
 */
object HistoryAsset {
  /**
   * Tables the history file copies so its rows can be read on their own, and every foreign key of
   * the current tables it copies names a row: `courses` for the catalog facts and ranks.
   */
  private val SHARED =
    listOf(
      "source",
      "source_edition",
      "source_file",
      "release_info",
      "period",
      "period_member",
      "courses",
    )

  /**
   * Moves [db]'s `_history` tables to a new database at [history], with each fact's current table
   * and a `<fact>_all` view of both; without [history], drops them. Runs outside a transaction.
   */
  fun move(db: Connection, history: Path?) {
    val tables = buildList {
      db.query(
        "SELECT name FROM sqlite_master WHERE type = 'table' AND name LIKE '%\\_history' ESCAPE '\\' ORDER BY name"
      ) {
        add(it.getString(1))
      }
    }
    if (history != null) {
      Files.deleteIfExists(history)
      db.prepareStatement("ATTACH DATABASE ? AS h").use {
        it.setString(1, history.toString())
        it.execute()
      }
      try {
        val facts = tables.map { it.removeSuffix("_history") }
        for (table in SHARED + facts.map { "current_$it" } + tables) copy(db, table)
        for (fact in facts) {
          val columns = columns(db, "current_$fact").joinToString(", ")
          db.execute(
            "CREATE VIEW h.${fact}_all AS SELECT $columns, NULL AS superseded_seq " +
              "FROM current_$fact UNION ALL SELECT $columns, superseded_seq FROM ${fact}_history"
          )
        }
      } finally {
        db.execute("DETACH DATABASE h")
      }
    }
    for (table in tables) db.execute("DROP TABLE $table")
  }

  private fun copy(db: Connection, table: String) {
    var sql = ""
    db.query("SELECT sql FROM main.sqlite_master WHERE name = '$table'") { sql = it.getString(1) }
    db.execute(sql.replaceFirst("CREATE TABLE $table", "CREATE TABLE h.$table"))
    db.execute("INSERT INTO h.$table SELECT * FROM main.$table")
  }

  private fun columns(db: Connection, table: String): List<String> = buildList {
    db.query("SELECT name FROM pragma_table_info('$table')") { add(it.getString(1)) }
  }
}
