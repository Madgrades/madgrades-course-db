package com.madgrades.coursedb

/** How a build's IDs compare with the legacy ones. */
object Report {
  fun render(courses: List<Course>, legacy: List<LegacyOffering>, splits: List<Split>): String {
    val match = LegacyMatches.match(legacy, courses)
    val offerings = courses.flatMap { it.offerings }
    val legacyOfferingIds = legacy.map { it.offeringId }.toSet()
    val legacyCourseIds = legacy.map { it.courseId }.toSet()
    val keptOfferings = offerings.count { it.id in legacyOfferingIds }
    val keptCourses = courses.count { it.id in legacyCourseIds }
    val split = splits.map { it.listing }.toSet()
    val splitCourses = courses.count { c ->
      c.offerings.any { o -> o.listings.any { it in split } }
    }
    return """
      |Offerings: ${offerings.size}, $keptOfferings with a legacy ID
      |Courses: ${courses.size}, $keptCourses with a legacy ID
      |Legacy offerings: ${legacy.size}, ${match.offerings.size} replaced, ${match.unmatched.size} with no current offering
      |Legacy courses: ${legacyCourseIds.size}, ${match.courses.size} replaced
      |Splits: ${splits.size}, across $splitCourses courses
      |"""
      .trimMargin()
  }
}
