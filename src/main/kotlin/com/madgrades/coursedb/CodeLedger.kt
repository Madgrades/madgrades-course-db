package com.madgrades.coursedb

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption

/**
 * A permanent number given to a course or instructor, and its short code: a row of
 * `codes/courses.csv` or `codes/instructors.csv`. [id] is the course's or instructor's ID when the
 * number was given, which for a course may since have become a legacy ID.
 */
data class CodeRow(val number: Int, val id: String, val code: String)

/** The code ledgers in `codes/`, which are only ever appended to. */
object CodeLedger {
  private const val HEADER = "number,id,code"

  /** Reads a code ledger. */
  fun read(path: Path): List<CodeRow> {
    val lines = Files.readAllLines(path)
    require(lines.firstOrNull() == HEADER) { "$path: expected header $HEADER" }
    return lines.drop(1).mapIndexed { i, line ->
      val fields = line.split(',')
      require(fields.size == 3) { "$path:${i + 2}: expected 3 fields, found ${fields.size}" }
      CodeRow(fields[0].toInt(), fields[1], fields[2])
    }
  }

  /** Appends [rows] to a code ledger, writing its header when it doesn't exist yet. */
  fun append(path: Path, rows: List<CodeRow>) {
    if (!Files.exists(path)) Files.writeString(path, "$HEADER\n")
    Files.write(path, rows.map { "${it.number},${it.id},${it.code}" }, StandardOpenOption.APPEND)
  }
}

/** What a build reads from `codes/` and `config/short_codes.textproto`. */
data class CodeLedgers(
  val codes: ShortCodes,
  val courses: List<CodeRow>,
  val instructors: List<CodeRow>,
)
