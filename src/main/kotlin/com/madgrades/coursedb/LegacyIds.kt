package com.madgrades.coursedb

import java.util.Objects
import java.util.UUID

/**
 * The IDs madgrades-extractor-legacy gave course offerings and courses, which the Madgrades site
 * and API still use. Reproducing them keeps existing links working.
 */
object LegacyIds {
  /**
   * A course offering's ID: the name-based UUID of its term code, course number and sorted subject
   * codes, concatenated, e.g. `1222561266320` for COMP SCI and E C E 561 in fall 2021.
   */
  fun offering(termCode: Int, courseNumber: Int, subjectCodes: Collection<String>): UUID =
    UUID.nameUUIDFromBytes(
      "$termCode$courseNumber${subjectCodes.sorted().joinToString("")}".toByteArray()
    )

  /**
   * A course's ID, from its number and its first offering's ID. Legacy hashed the two with
   * [Objects.hash] and used the hash's decimal string as the name.
   */
  fun course(courseNumber: Int, firstOffering: UUID): UUID =
    UUID.nameUUIDFromBytes(Objects.hash(courseNumber, firstOffering).toString().toByteArray())
}
