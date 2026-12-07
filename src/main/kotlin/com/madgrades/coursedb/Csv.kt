package com.madgrades.coursedb

import java.nio.file.Files
import java.nio.file.Path
import org.apache.commons.csv.CSVFormat
import org.apache.commons.csv.CSVRecord

/** Reads a CSV file with a header row, failing if any of [columns] is missing. */
internal fun readCsv(path: Path, vararg columns: String): List<CSVRecord> =
  Files.newBufferedReader(path).use { reader ->
    val parser =
      CSVFormat.DEFAULT.builder().setHeader().setSkipHeaderRecord(true).build().parse(reader)
    val missing = columns.filterNot { it in parser.headerNames }
    require(missing.isEmpty()) { "$path: missing columns $missing" }
    parser.records
  }
