package com.madgrades.coursedb

import java.nio.file.Path
import java.util.UUID
import kotlin.io.path.extension
import kotlin.io.path.listDirectoryEntries

/** A subject's listing of a course number, such as E C E 561. */
data class Listing(val subjectCode: String, val courseNumber: Int)

/** A course in one term, under all of its cross-listed subjects. */
data class Offering(
  val termCode: Int,
  val courseNumber: Int,
  val subjectCodes: List<String>,
  val title: String,
) {
  val id: UUID = LegacyIds.offering(termCode, courseNumber, subjectCodes)
  val listings: List<Listing>
    get() = subjectCodes.map { Listing(it, courseNumber) }
}

object Offerings {
  /**
   * Reads course-data's `offerings` tables from [tables], one offering per term and cross-listing.
   * An offering's title is its first listing's, in the order cross-listings are named.
   */
  fun read(tables: Path): List<Offering> {
    val files = tables.resolve("offerings").listDirectoryEntries().filter { it.extension == "csv" }
    require(files.isNotEmpty()) { "${tables.resolve("offerings")}: no tables" }
    return files.sorted().flatMap { file ->
      readCsv(file, "term_code", "subject_code", "course_number", "title", "cross_listing")
        .groupBy { r ->
          r["cross_listing"].ifEmpty { r["subject_code"] + "-" + r["course_number"] } to
            r["course_number"]
        }
        .map { (key, rows) ->
          val subjects = rows.map { it["subject_code"] }.distinct().sorted()
          val named = rows.firstOrNull {
            it["subject_code"] + "-" + it["course_number"] == key.first
          }
          Offering(
            termCode = rows.first()["term_code"].toInt(),
            courseNumber = key.second.toInt(),
            subjectCodes = subjects,
            title = (named ?: rows.first())["title"],
          )
        }
    }
  }
}
