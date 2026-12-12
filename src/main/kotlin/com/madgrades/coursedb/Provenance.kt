package com.madgrades.coursedb

import java.nio.file.Files
import java.nio.file.Path
import java.sql.Connection

/**
 * Parsed provenance from a cleaned grade row's `source` column, e.g. `1264-PDGR.csv:2 (page 1)`.
 */
internal data class SourceLocation(val rawCsvLine: Int?, val pdfPage: Int?)

private val RAW_LINE_PATTERN = Regex("""^[^:]+:(\d+)(?:\s|$)""")
private val PDF_PAGE_PATTERN = Regex("""\(page\s+(\d+)\)""")

internal fun parseSource(source: String?): SourceLocation {
  if (source.isNullOrBlank()) return SourceLocation(null, null)
  val rawLine = RAW_LINE_PATTERN.find(source)?.groupValues?.get(1)?.toIntOrNull()
  val pdfPage = PDF_PAGE_PATTERN.find(source)?.groupValues?.get(1)?.toIntOrNull()
  return SourceLocation(rawLine, pdfPage)
}

/** Parses one RFC-4180 CSV line into fields, handling quoted commas and escaped quotes. */
internal fun parseCsvLine(line: String): List<String> {
  val trimmed = line.trimEnd('\r')
  val fields = mutableListOf<String>()
  val current = StringBuilder()
  var inQuotes = false
  var i = 0
  while (i < trimmed.length) {
    val c = trimmed[i]
    when {
      inQuotes && c == '"' && i + 1 < trimmed.length && trimmed[i + 1] == '"' -> {
        current.append('"')
        i++
      }
      c == '"' -> inQuotes = !inQuotes
      c == ',' && !inQuotes -> {
        fields.add(current.toString())
        current.setLength(0)
      }
      else -> current.append(c)
    }
    i++
  }
  fields.add(current.toString())
  return fields
}

/**
 * Ensures `grades` carries `pdf_page`, `raw_csv_line` and `clean_csv_line`, preserving values
 * already exported by `madgrades-extractor` and falling back to parsing `clean/grades/<term>.csv`
 * when the input database predates those columns.
 */
object Provenance {
  val GRADE_COLUMNS = listOf("pdf_page", "raw_csv_line", "clean_csv_line")

  private data class GradeKey(
    val subjectCode: String,
    val courseNumber: String,
    val section: String,
    val sectionExtra: String,
    val occurrence: Int,
  )

  private data class RowUpdate(
    val rowid: Long,
    val pdfPage: Int?,
    val rawCsvLine: Int?,
    val cleanCsvLine: Int,
  )

  fun ensureAndPopulate(db: Connection, cleanGradesDir: Path?): Int {
    val existing = mutableSetOf<String>()
    db.query("SELECT name FROM pragma_table_info('grades')") { existing.add(it.getString(1)) }
    for (column in GRADE_COLUMNS) {
      if (column !in existing) {
        db.execute("ALTER TABLE grades ADD COLUMN $column INTEGER")
      }
    }
    if (cleanGradesDir == null || !Files.isDirectory(cleanGradesDir)) return 0

    val neededByTerm = HashMap<Int, HashMap<GradeKey, Long>>()
    db.query(
      "SELECT rowid, term_code, subject_code, course_number, section, " +
        "coalesce(section_extra, ''), coalesce(occurrence, 1) FROM grades " +
        "WHERE pdf_page IS NULL AND raw_csv_line IS NULL AND clean_csv_line IS NULL"
    ) { r ->
      val key =
        GradeKey(
          subjectCode = r.getString(3),
          courseNumber = r.getString(4),
          section = r.getString(5),
          sectionExtra = r.getString(6),
          occurrence = r.getInt(7),
        )
      neededByTerm.getOrPut(r.getInt(2)) { HashMap() }[key] = r.getLong(1)
    }
    if (neededByTerm.isEmpty()) return 0

    val updates = mutableListOf<RowUpdate>()
    for ((term, needed) in neededByTerm.entries.sortedBy { it.key }) {
      val file = cleanGradesDir.resolve("$term.csv")
      if (!Files.isRegularFile(file)) continue
      readTermProvenance(file, needed, updates)
    }
    if (updates.isEmpty()) return 0

    db.batch(
      "UPDATE grades SET pdf_page = ?, raw_csv_line = ?, clean_csv_line = ? WHERE rowid = ?",
      updates,
    ) { u ->
      listOf(u.pdfPage, u.rawCsvLine, u.cleanCsvLine, u.rowid)
    }
    return updates.size
  }

  private fun readTermProvenance(
    file: Path,
    needed: Map<GradeKey, Long>,
    updates: MutableList<RowUpdate>,
  ) {
    Files.newBufferedReader(file).use { reader ->
      val headerLine = reader.readLine() ?: return
      val header = parseCsvLine(headerLine).withIndex().associate { (i, name) -> name to i }
      val subjectIdx = header["subject_code"] ?: return
      val numberIdx = header["course_number"] ?: return
      val sectionIdx = header["section"] ?: return
      val sectionExtraIdx = header["section_extra"]
      val sourceIdx = header["source"]

      val seen = HashMap<List<String>, Int>()
      var lineNumber = 1
      while (true) {
        val line = reader.readLine() ?: break
        lineNumber++
        if (line.isEmpty()) continue
        val fields = parseCsvLine(line)
        val subject = fields.getOrElse(subjectIdx) { "" }
        val number = fields.getOrElse(numberIdx) { "" }
        val section = fields.getOrElse(sectionIdx) { "" }
        val sectionExtra = sectionExtraIdx?.let { fields.getOrElse(it) { "" } } ?: ""
        val occurrence = seen.merge(listOf(subject, number, section, sectionExtra), 1, Int::plus)!!
        val rowid = needed[GradeKey(subject, number, section, sectionExtra, occurrence)] ?: continue
        val location = parseSource(sourceIdx?.let { fields.getOrNull(it) })
        updates.add(RowUpdate(rowid, location.pdfPage, location.rawCsvLine, lineNumber))
      }
    }
  }

  /** The columns `sections` cites its first DIR line with, as `grades` cites its line. */
  val SECTION_COLUMNS = GRADE_COLUMNS

  /** A section's key in a cleaned DIR CSV, every value as text and blank for none. */
  private val SECTION_KEY =
    listOf("subject_code", "course_number", "offer", "session", "component", "section")

  /**
   * Ensures `sections` carries [SECTION_COLUMNS], preserving values already exported by
   * `madgrades-extractor` and falling back to each section's first line in `clean/dir/<term>.csv`
   * in [cleanDirDir] when the input database predates them. Returns how many sections it filled.
   */
  fun ensureSections(db: Connection, cleanDirDir: Path?): Int {
    val existing = mutableSetOf<String>()
    db.query("SELECT name FROM pragma_table_info('sections')") { existing.add(it.getString(1)) }
    for (column in SECTION_COLUMNS) {
      if (column !in existing) db.execute("ALTER TABLE sections ADD COLUMN $column INTEGER")
    }
    if (cleanDirDir == null || !Files.isDirectory(cleanDirDir)) return 0

    val neededByTerm = HashMap<Int, HashMap<List<String>, Long>>()
    val key = SECTION_KEY.joinToString(", ") { "coalesce(CAST($it AS TEXT), '')" }
    db.query(
      "SELECT rowid, term_code, $key FROM sections " +
        "WHERE pdf_page IS NULL AND raw_csv_line IS NULL AND clean_csv_line IS NULL"
    ) { r ->
      neededByTerm
        .getOrPut(r.getInt(2)) { HashMap() }[SECTION_KEY.indices.map { r.getString(it + 3) }] =
        r.getLong(1)
    }
    val updates = mutableListOf<RowUpdate>()
    for ((term, needed) in neededByTerm.entries.sortedBy { it.key }) {
      val file = cleanDirDir.resolve("$term.csv")
      if (Files.isRegularFile(file)) readSectionProvenance(file, needed, updates)
    }
    db.batch(
      "UPDATE sections SET pdf_page = ?, raw_csv_line = ?, clean_csv_line = ? WHERE rowid = ?",
      updates,
    ) { u ->
      listOf(u.pdfPage, u.rawCsvLine, u.cleanCsvLine, u.rowid)
    }
    return updates.size
  }

  /** Adds an update for each section in [needed] at its first line in the DIR CSV [file]. */
  private fun readSectionProvenance(
    file: Path,
    needed: MutableMap<List<String>, Long>,
    updates: MutableList<RowUpdate>,
  ) {
    Files.newBufferedReader(file).use { reader ->
      val header =
        parseCsvLine(reader.readLine() ?: return).withIndex().associate { it.value to it.index }
      val indexes = SECTION_KEY.map { header[it] ?: return }
      val sourceIdx = header["source"]
      var lineNumber = 1
      while (needed.isNotEmpty()) {
        val line = reader.readLine() ?: break
        lineNumber++
        if (line.isEmpty()) continue
        val fields = parseCsvLine(line)
        val rowid = needed.remove(indexes.map { fields.getOrElse(it) { "" } }) ?: continue
        val location = parseSource(sourceIdx?.let { fields.getOrNull(it) })
        updates.add(RowUpdate(rowid, location.pdfPage, location.rawCsvLine, lineNumber))
      }
    }
  }
}
