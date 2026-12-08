package com.madgrades.coursedb

import java.nio.file.Files
import java.nio.file.Path

/**
 * Full, proper-case names from the catalog snapshots in `catalog/`, which the grade reports only
 * have abbreviated or in capitals.
 *
 * [courseTitles] are by listing, [subjectNamesByAbbreviation] from the Guide and
 * [subjectNamesByCode] from the old extractor's subject list.
 */
class Catalog(
  val courseTitles: Map<Listing, String> = emptyMap(),
  val subjectNamesByAbbreviation: Map<String, String> = emptyMap(),
  val subjectNamesByCode: Map<String, String> = emptyMap(),
) {
  companion object {
    /**
     * Reads the AEFIS course export, the old extractor's subject areas and the Guide's subjects. A
     * listing the export names differently in different rows has no title.
     */
    fun read(aefisCourses: Path, subjectAreas: Path, guideSubjects: Path): Catalog {
      val titles =
        readCsv(aefisCourses)
          .mapNotNull { row ->
            val number = row.getValue("Course Number").trim().toIntOrNull()
            val name = clean(row.getValue("Name"))
            if (number == null || name.isEmpty()) null
            else Listing(row.getValue("Dept Code").trim(), number) to name
          }
          .groupBy({ it.first }, { it.second })
          .mapNotNull { (listing, names) -> names.distinct().singleOrNull()?.let { listing to it } }
          .toMap()
      return Catalog(
        titles,
        readCsv(guideSubjects).associate {
          clean(it.getValue("abbreviation")) to clean(it.getValue("name"))
        },
        readCsv(subjectAreas).associate {
          it.getValue("Code").trim() to clean(it.getValue("Subject Area"))
        },
      )
    }

    private fun clean(text: String) = text.trim().replace(Regex("\\s+"), " ")
  }
}

/**
 * Reads the CSV file at [path] as one map per row from its header's column names. Fields may be
 * quoted, with `""` for a quote, and quoted fields may hold commas and line breaks.
 */
internal fun readCsv(path: Path): List<Map<String, String>> {
  val records = parseCsv(Files.readString(path))
  require(records.isNotEmpty()) { "$path: expected a header" }
  val header = records.first()
  return records.drop(1).mapIndexed { i, fields ->
    require(fields.size == header.size) {
      "$path: record ${i + 2} has ${fields.size} fields, expected ${header.size}"
    }
    header.zip(fields).toMap()
  }
}

internal fun parseCsv(text: String): List<List<String>> {
  val records = mutableListOf<List<String>>()
  var fields = mutableListOf<String>()
  val field = StringBuilder()
  var quoted = false
  var i = 0
  fun endRecord() {
    fields.add(field.toString())
    field.clear()
    if (fields.size > 1 || fields[0].isNotEmpty()) records.add(fields)
    fields = mutableListOf()
  }
  while (i < text.length) {
    val c = text[i]
    when {
      quoted && c == '"' && text.getOrNull(i + 1) == '"' -> field.append('"').also { i++ }
      c == '"' -> quoted = !quoted
      quoted -> field.append(c)
      c == ',' -> fields.add(field.toString()).also { field.clear() }
      c == '\r' && text.getOrNull(i + 1) == '\n' -> {}
      c == '\n' -> endRecord()
      else -> field.append(c)
    }
    i++
  }
  if (field.isNotEmpty() || fields.isNotEmpty()) endRecord()
  return records
}
