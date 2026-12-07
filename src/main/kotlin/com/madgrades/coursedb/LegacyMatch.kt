package com.madgrades.coursedb

import java.util.UUID

/** Legacy IDs mapped to current ones. IDs that are still current aren't included. */
data class LegacyMatch(
  val offerings: Map<UUID, UUID>,
  val courses: Map<UUID, UUID>,
  /** Legacy offerings with no current offering of the same number in the same term. */
  val unmatched: List<LegacyOffering>,
)

object LegacyMatches {
  /**
   * Matches each legacy offering to the current offering in the same term with the same number that
   * shares the most subjects, and each legacy course to the current course that most of its
   * offerings matched. Ties go to the lower ID, so the result doesn't depend on order.
   */
  fun match(legacy: List<LegacyOffering>, courses: List<Course>): LegacyMatch {
    val courseOf = HashMap<UUID, UUID>()
    val byTermAndNumber = HashMap<Pair<Int, Int>, MutableList<Offering>>()
    for (c in courses) {
      for (o in c.offerings) {
        courseOf[o.id] = c.id
        byTermAndNumber.getOrPut(o.termCode to o.courseNumber) { mutableListOf() }.add(o)
      }
    }

    val offeringMatches = HashMap<UUID, UUID>()
    val unmatched = mutableListOf<LegacyOffering>()
    for (l in legacy) {
      val match =
        byTermAndNumber[l.termCode to l.courseNumber]
          .orEmpty()
          .map { it to it.subjectCodes.count { s -> s in l.subjectCodes } }
          .filter { it.second > 0 }
          .minWithOrNull(compareBy({ -it.second }, { it.first.id.toString() }))
          ?.first
      if (match == null) unmatched.add(l) else offeringMatches[l.offeringId] = match.id
    }

    val courseMatches =
      legacy
        .filter { it.offeringId in offeringMatches }
        .groupBy({ it.courseId }, { courseOf.getValue(offeringMatches.getValue(it.offeringId)) })
        .mapValues { (_, matched) ->
          matched
            .groupingBy { it }
            .eachCount()
            .entries
            .minWith(compareBy({ -it.value }, { it.key.toString() }))
            .key
        }

    return LegacyMatch(
      offerings = offeringMatches.filter { it.key != it.value },
      courses = courseMatches.filter { it.key != it.value },
      unmatched = unmatched,
    )
  }
}
