package com.madgrades.coursedb

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class CatalogMatchTest {
  private fun course(number: Int, vararg offerings: Pair<Int, List<String>>) =
    Courses.group(
        offerings.map { (term, subjects) -> offering(term, number, *subjects.toTypedArray()) }
      )
      .single()

  private val abbreviations =
    mapOf(
      "266" to "COMP SCI",
      "600" to "MATH",
      "320" to "E C E",
      "224" to "CHEM",
      "544" to "L I S",
      "325" to "GEN&WS",
      "999" to "MED MICR",
    )

  private val compSci200 = course(200, 1252 to listOf("266"))
  private val crossListed = course(240, 1222 to listOf("266", "600"))
  private val oldMl = course(561, 1084 to listOf("320"))
  private val newMl = course(561, 1222 to listOf("320"))
  private val physChem = course(561, 1222 to listOf("224"))

  private val womensStudies = course(101, 1252 to listOf("325"))
  private val immunology = course(410, 1252 to listOf("224", "999"))
  private val immunologyLab = course(411, 1252 to listOf("999"))
  private val courses =
    listOf(
      compSci200,
      crossListed,
      oldMl,
      newMl,
      physChem,
      womensStudies,
      immunology,
      immunologyLab,
    )

  private val matcher = CatalogMatcher(courses, abbreviations)

  private fun match(code: String, vararg listings: Pair<String, Int>, year: Int = 2025) =
    matcher.match(CatalogEntry(code, listings.map { (s, n) -> GuideListing(s, n) }), year)

  @Test
  fun `matches a listing to the course taught under it`() {
    assertThat(match("COMP SCI 200", "COMP SCI" to 200)).isEqualTo(CatalogMatch(compSci200.id))
  }

  @Test
  fun `a cross-listing matches through any of its listings`() {
    // L I S 240 is a new cross-listing no grade report has yet; MATH 240 decides.
    assertThat(match("COMP SCI/L I S/MATH 240", "COMP SCI" to 240, "L I S" to 240, "MATH" to 240))
      .isEqualTo(CatalogMatch(crossListed.id))
    assertThat(match("L I S 240", "L I S" to 240).courseId).isNull()
  }

  @Test
  fun `a reused number matches the course taught under it by the catalog's year`() {
    assertThat(match("E C E 561", "E C E" to 561, year = 2008).courseId).isEqualTo(oldMl.id)
    assertThat(match("E C E 561", "E C E" to 561, year = 2023).courseId).isEqualTo(newMl.id)
    // Listed before it was first taught: the first course taught under it after.
    assertThat(match("E C E 561", "E C E" to 561, year = 2005).courseId).isEqualTo(oldMl.id)
  }

  /** Whether the only course ever COMP SCI 550, taught as [offerings], is the catalog's. */
  private fun matches550(
    title: String,
    lastTaught: Int?,
    vararg offerings: Pair<Int, String>,
    year: Int = 2026,
  ): Boolean {
    val course =
      Courses.group(offerings.map { (term, t) -> Offering(term, 550, listOf("266"), t) }).single()
    // Another course, so the data covers Spring 2026 and not Summer 2025.
    val other = course(200, 1264 to listOf("266"))
    val entry = CatalogEntry("550", listOf(GuideListing("COMP SCI", 550)), title, lastTaught)
    val match =
      CatalogMatcher(listOf(course, other), abbreviations)
        .matchAll(listOf(entry), year)
        .getValue("550")
    if (match.courseId == null) assertThat(match.reason).contains("a new course under the number")
    return match.courseId != null
  }

  @Test
  fun `a new course under a number another course used matches none`() {
    val society = 1024 to "Computers and Society"
    assertThat(matches550("ALGORITHMIC GAME THEORY", null, society)).isFalse()
    assertThat(matches550("ALGORITHMIC GAME THEORY", 1264, society)).isFalse()
    // The catalog knows the course's own last term, so this is a new title for the same course.
    assertThat(matches550("ETHICS OF COMPUTING", 1024, society)).isTrue()
    // No last term, but the same course by its title.
    assertThat(matches550("COMPUTERS & SOCIETY", null, society)).isTrue()
    // Listed before the course was first taught.
    assertThat(matches550("ETHICS OF COMPUTING", null, society, year = 2000)).isTrue()
    // Taught in the catalog's own year, which it can't say yet.
    assertThat(matches550("ETHICS OF COMPUTING", null, society, year = 2001)).isTrue()
  }

  @Test
  fun `a later term no grade report covers asks less of the titles`() {
    val history = 1244 to "The US Since 1945"
    assertThat(matches550("THE UNITED STATES SINCE 1945", 1256, history)).isTrue()
    assertThat(matches550("THE UNITED STATES SINCE 1945", 1264, history)).isFalse()
    assertThat(matches550("OUTDOORS FOR ALL", 1256, history)).isFalse()
  }

  @Test
  fun `a course scheduled again after a long break is the old one only by its title`() {
    val biostats = 1114 to "Intro to Biostats for Pharmacy"
    val scheduled = 1272 to ""
    assertThat(matches550("ADVANCED SPORTS ANALYTICS", null, biostats, scheduled)).isFalse()
    assertThat(matches550("INTRODUCTION TO BIOSTATISTICS FOR PHARMACY", 1114, biostats, scheduled))
      .isTrue()
    assertThat(matches550("ADVANCED SPORTS ANALYTICS", null, 1242 to "Biostatistics", scheduled))
      .isFalse()
    // A break of 2 years, as for a course taught every other year.
    assertThat(matches550("ADVANCED SPORTS ANALYTICS", null, 1252 to "Biostatistics", scheduled))
      .isTrue()
    // Taught all along, so a new title is a renaming.
    val recent = 1244 to "Intro to Biostats for Pharmacy"
    assertThat(matches550("ADVANCED SPORTS ANALYTICS", null, recent, 1262 to "", scheduled))
      .isTrue()
  }

  @Test
  fun `a title shortened, or with a word dropped, is the same course's`() {
    val scheduled = 1272 to ""
    fun same(old: String, now: String) = matches550(now, null, 1192 to old, scheduled)
    assertThat(
        same("Stats and Progrmg-BusAnalytics", "STATISTICS AND PROGRAMMING FOR BUSINESS ANALYTICS")
      )
      .isTrue()
    assertThat(
        same(
          "Lit of 18th & 19th Century",
          "LITERATURE OF THE EIGHTEENTH AND NINETEENTH CENTURIES",
        )
      )
      .isTrue()
    assertThat(same("Physical Agents in Rehab", "PHYSICAL AGENTS")).isTrue()
    // One word says too little.
    assertThat(same("Seminar in Organic Agriculture", "SEMINAR")).isFalse()
    assertThat(same("Physical Agents in Rehab", "PHYSICAL THERAPY")).isFalse()
  }

  @Test
  fun `leaving out a new course doesn't hand the old one to another entry`() {
    val course =
      Courses.group(listOf(Offering(1024, 550, listOf("266", "600"), "Computers and Society")))
        .single()
    val results =
      CatalogMatcher(listOf(course), abbreviations, mapOf(course.id to Listing("266", 550)))
        .matchAll(
          listOf(
            CatalogEntry("CS", listOf(GuideListing("COMP SCI", 550)), "GAME THEORY", null),
            CatalogEntry("MATH", listOf(GuideListing("MATH", 550)), "COMPUTERS & SOCIETY", null),
          ),
          2026,
        )
    assertThat(results.getValue("CS").reason).contains("a new course under the number")
    assertThat(results.getValue("MATH").reason).isEqualTo("CS has the course's main listing")
  }

  @Test
  fun `a merged course's title under another listing doesn't count`() {
    val course =
      Courses.group(
          listOf(
            Offering(1014, 550, listOf("266"), "Computers and Society"),
            Offering(1022, 550, listOf("266", "600"), ""),
            Offering(1024, 550, listOf("600"), "Number Theory"),
          )
        )
        .single()
    val entry =
      CatalogEntry("550", listOf(GuideListing("COMP SCI", 550)), "COMPUTERS & SOCIETY", null)
    assertThat(
        CatalogMatcher(listOf(course), abbreviations).matchAll(listOf(entry), 2026)["550"]?.courseId
      )
      .isEqualTo(course.id)
  }

  @Test
  fun `listings naming different courses match none`() {
    val result = match("CHEM/E C E 561", "CHEM" to 561, "E C E" to 561, year = 2023)
    assertThat(result.courseId).isNull()
    assertThat(result.reason).contains("different courses")
  }

  @Test
  fun `says why a code matched nothing`() {
    assertThat(match("COMP SCI 999", "COMP SCI" to 999).reason)
      .isEqualTo("no course taught as COMP SCI 999")
    assertThat(match("ZOOLOGY 101", "ZOOLOGY" to 101).reason).isEqualTo("no subject ZOOLOGY")
  }

  @Test
  fun `reads an ampersand in a subject as nothing`() {
    assertThat(match("GENWS 101", "GENWS" to 101).courseId).isEqualTo(womensStudies.id)
  }

  @Test
  fun `learns a renamed subject from the cross-listings it shares with a known one`() {
    val immunologyEntry =
      CatalogEntry("CHEM/M M I 410", listOf(GuideListing("CHEM", 410), GuideListing("M M I", 410)))
    val learned =
      CatalogMatcher.learn(courses, abbreviations, listOf(listOf(immunologyEntry) to 2025))
    assertThat(learned.aliases).containsExactly("M M I", "999")
    assertThat(
        learned.match(CatalogEntry("M M I 411", listOf(GuideListing("M M I", 411))), 2025).courseId
      )
      .isEqualTo(immunologyLab.id)
  }

  @Test
  fun `an alias cross-listings disagree on is not learned`() {
    val entries =
      listOf(
        CatalogEntry(
          "CHEM/M M I 410",
          listOf(GuideListing("CHEM", 410), GuideListing("M M I", 410)),
        ),
        CatalogEntry(
          "COMP SCI/M M I 240",
          listOf(GuideListing("COMP SCI", 240), GuideListing("M M I", 240)),
        ),
      )
    assertThat(CatalogMatcher.learn(courses, abbreviations, listOf(entries to 2025)).aliases)
      .isEmpty()
  }

  @Test
  fun `of several catalog courses matching one course, the one with its main listing keeps it`() {
    val results =
      CatalogMatcher(courses, abbreviations, mapOf(crossListed.id to Listing("600", 240)))
        .matchAll(
          listOf(
            CatalogEntry("COMP SCI 240", listOf(GuideListing("COMP SCI", 240))),
            CatalogEntry("MATH 240", listOf(GuideListing("MATH", 240))),
          ),
          2025,
        )
    assertThat(results.getValue("MATH 240").courseId).isEqualTo(crossListed.id)
    assertThat(results.getValue("COMP SCI 240").reason)
      .isEqualTo("MATH 240 has the course's main listing")
  }

  @Test
  fun `two catalog courses matching one course both stay unmatched`() {
    val results =
      matcher.matchAll(
        listOf(
          CatalogEntry("COMP SCI 200", listOf(GuideListing("COMP SCI", 200))),
          CatalogEntry("COMP SCI/MATH 240", listOf(GuideListing("COMP SCI", 240))),
          CatalogEntry("MATH 240", listOf(GuideListing("MATH", 240))),
        ),
        2025,
      )
    assertThat(results.getValue("COMP SCI 200").courseId).isEqualTo(compSci200.id)
    assertThat(results.getValue("MATH 240").courseId).isNull()
    assertThat(results.getValue("MATH 240").reason)
      .isEqualTo("COMP SCI/MATH 240 and MATH 240 match the same course")
    assertThat(results.getValue("COMP SCI/MATH 240").courseId).isNull()
  }
}
