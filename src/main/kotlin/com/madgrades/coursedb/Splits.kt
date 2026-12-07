package com.madgrades.coursedb

import java.nio.file.Path

/** A correction: [listing]'s offerings from [termCode] on are a different course. */
data class Split(val listing: Listing, val termCode: Int, val reason: String)

object Splits {
  /** Reads `corrections/splits.csv`. */
  fun read(path: Path): List<Split> =
    readCsv(path, "subject_code", "course_number", "term_code", "reason").map {
      Split(
        Listing(it["subject_code"], it["course_number"].toInt()),
        it["term_code"].toInt(),
        it["reason"],
      )
    }
}
