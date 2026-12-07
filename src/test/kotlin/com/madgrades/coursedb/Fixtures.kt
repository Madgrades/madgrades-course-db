package com.madgrades.coursedb

import java.nio.file.Files
import java.nio.file.Path

/** Writes course-data's offerings tables, one file per term, from rows without the header. */
internal fun writeOfferings(tables: Path, vararg rows: String): Path {
  val dir = Files.createDirectories(tables.resolve("offerings"))
  rows
    .groupBy { it.substringBefore(',') }
    .forEach { (term, termRows) ->
      Files.writeString(
        dir.resolve("$term.csv"),
        (listOf(
            "term_code,subject_code,course_number,offer,title,cross_listing,cross_listing_basis"
          ) + termRows)
          .joinToString("\n", postfix = "\n"),
      )
    }
  return tables
}

internal fun offering(term: Int, number: Int, vararg subjects: String, title: String = "") =
  Offering(term, number, subjects.toList().sorted(), title)
