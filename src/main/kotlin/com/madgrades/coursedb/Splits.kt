package com.madgrades.coursedb

import com.madgrades.coursedb.config.Splits as SplitsConfig
import java.nio.file.Path

/** A correction: [listing]'s offerings from [termCode] on are a different course. */
data class Split(val listing: Listing, val termCode: Int, val reason: String)

object Splits {
  /** Reads `config/splits.textproto`, failing on a split missing a field. */
  fun read(path: Path): List<Split> =
    readTextproto(path, SplitsConfig.newBuilder()).splitsList.map {
      require(
        it.subjectCode.isNotEmpty() &&
          it.courseNumber > 0 &&
          it.termCode > 0 &&
          it.reason.isNotEmpty()
      ) {
        "$path: a split needs a subject_code, course_number, term_code and reason: $it"
      }
      Split(Listing(it.subjectCode, it.courseNumber), it.termCode, it.reason)
    }
}
