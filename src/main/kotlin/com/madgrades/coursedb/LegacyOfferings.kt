package com.madgrades.coursedb

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.util.UUID

/** An offering whose ID was published and later replaced, from `legacy_ids/offerings.csv`. */
data class LegacyOffering(
  val termCode: Int,
  val courseNumber: Int,
  val subjectCodes: List<String>,
  val offeringId: UUID,
  val courseId: UUID,
)

object LegacyOfferings {
  private const val HEADER = "term_code,course_number,subject_codes,offering_id,course_id"

  /** Reads a legacy offerings file. Subject codes are separated by spaces. */
  fun read(path: Path): List<LegacyOffering> {
    val lines = Files.readAllLines(path)
    require(lines.firstOrNull() == HEADER) { "$path: expected header $HEADER" }
    return lines.drop(1).mapIndexed { i, line ->
      val fields = line.split(',')
      require(fields.size == 5) { "$path:${i + 2}: expected 5 fields, found ${fields.size}" }
      LegacyOffering(
        termCode = fields[0].toInt(),
        courseNumber = fields[1].toInt(),
        subjectCodes = fields[2].split(' '),
        offeringId = UUID.fromString(fields[3]),
        courseId = UUID.fromString(fields[4]),
      )
    }
  }

  /** Appends [offerings] to a legacy offerings file. */
  fun append(path: Path, offerings: List<LegacyOffering>) {
    Files.write(
      path,
      offerings.map {
        "${it.termCode},${it.courseNumber},${it.subjectCodes.joinToString(" ")},${it.offeringId},${it.courseId}"
      },
      StandardOpenOption.APPEND,
    )
  }
}
