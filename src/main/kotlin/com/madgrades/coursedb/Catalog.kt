package com.madgrades.coursedb

import java.nio.file.Files
import java.nio.file.Path

/** A course's listing as the Guide names it, by subject abbreviation such as `COMP SCI`. */
data class GuideListing(val abbreviation: String, val courseNumber: Int)

/**
 * Full, proper-case names from the catalog snapshots in `catalog/`, which the grade reports only
 * have abbreviated or in capitals.
 *
 * [courseTitles] are the AEFIS export's of 2018 by listing, and [courseDescriptions] its
 * descriptions, [guideCourseTitles] the Guide's titles in the capitals it prints them in, from the
 * newest archived catalog edition and, for listings it lacks, the `guide_courses.csv` snapshot,
 * [subjectNamesByAbbreviation] from the Guide and [subjectNamesByCode] from the old extractor's
 * subject list.
 */
class Catalog(
  val courseTitles: Map<Listing, String> = emptyMap(),
  val courseDescriptions: List<String> = emptyList(),
  val guideCourseTitles: Map<GuideListing, String> = emptyMap(),
  val subjectNamesByAbbreviation: Map<String, String> = emptyMap(),
  val subjectNamesByCode: Map<String, String> = emptyMap(),
) {
  companion object {
    /**
     * Reads the AEFIS course export, the Guide's courses, the old extractor's subject areas and the
     * Guide's subjects. A listing a snapshot names differently in different rows has no title.
     */
    fun read(
      aefisCourses: Path,
      guideCourses: Path,
      subjectAreas: Path,
      guideSubjects: Path,
      guideEdition: Path? = null,
    ): Catalog {
      val aefis = readCsv(aefisCourses)
      val titles = aefis.mapNotNull { row ->
        val number = row.getValue("Course Number").trim().toIntOrNull()
        val name = clean(row.getValue("Name"))
        if (number == null || name.isEmpty()) null
        else Listing(row.getValue("Dept Code").trim(), number) to name
      }
      // A course's code lists its cross-listed subjects and then its number: "COMP SCI/L I S 102".
      fun guideTitles(path: Path, column: String) =
        readCsv(path).flatMap { row ->
          val code = clean(row.getValue(column))
          val number = code.substringAfterLast(' ').toIntOrNull()
          val title = clean(row.getValue("title"))
          if (number == null || title.isEmpty()) emptyList()
          else
            code.substringBeforeLast(' ').split('/').map {
              GuideListing(clean(it), number) to title
            }
        }
      // The archived edition supersedes the December 2026 snapshot, which still names the listings
      // the edition doesn't.
      val editionTitles = guideEdition?.let { unambiguous(guideTitles(it, "code")) }.orEmpty()
      return Catalog(
        unambiguous(titles),
        aefis.map { it.getValue("Description") }.filter { it.isNotBlank() },
        unambiguous(guideTitles(guideCourses, "course")) + editionTitles,
        readCsv(guideSubjects).associate {
          clean(it.getValue("abbreviation")) to clean(it.getValue("name"))
        },
        readCsv(subjectAreas).associate {
          it.getValue("Code").trim() to clean(it.getValue("Subject Area"))
        },
      )
    }

    /** Each key's value, leaving out keys with several. */
    private fun <K> unambiguous(pairs: List<Pair<K, String>>): Map<K, String> =
      pairs
        .groupBy({ it.first }, { it.second })
        .mapNotNull { (key, values) -> values.distinct().singleOrNull()?.let { key to it } }
        .toMap()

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
