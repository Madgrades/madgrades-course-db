package com.madgrades.coursedb

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class TitlesTest {
  private fun course(vararg offerings: Offering) = Courses.group(offerings.toList()).single()

  private fun fullTitle(course: Course, vararg titles: Pair<Listing, String>) =
    Titles.fullTitle(course, titles.toMap())

  private val math222 = Listing("600", 222)

  @Test
  fun `takes the catalog title the report's title abbreviates`() {
    val c = course(offering(1252, 222, "600", title = "Calculus&Analytic Geometry 2"))

    assertThat(fullTitle(c, math222 to "Calculus and Analytic Geometry 2"))
      .isEqualTo("Calculus and Analytic Geometry 2")
  }

  @Test
  fun `allows dropped words, shortened words and numbers as words`() {
    assertThat(
        Titles.abbreviates("Calc--Functns of Variables", "Calculus--Functions of Several Variables")
      )
      .isTrue()
    assertThat(Titles.abbreviates("Principles-Microeconomics", "Principles of Microeconomics"))
      .isTrue()
    assertThat(Titles.abbreviates("3rd Semester Spanish", "Third Semester Spanish")).isTrue()
    assertThat(Titles.abbreviates("Physics II", "Physics 2")).isTrue()
  }

  @Test
  fun `reads an apostrophe inside a word as part of it, and plurals as shortening singulars`() {
    assertThat(
        Titles.abbreviates(
          "European Arch:19th Century",
          "European Architecture: The Nineteenth Century",
        )
      )
      .isTrue()
    // The report runs words together, or writes a name with a capital inside.
    assertThat(
        Titles.abbreviates("UniverCity Year Experience", "UniverCity Year Guided Experience")
      )
      .isTrue()
    assertThat(
        Titles.abbreviates("InterSocPsych-Group", "Intermediate Social Psychology: Group Processes")
      )
      .isTrue()
    assertThat(
        Titles.abbreviates("IP Simulation Immersion", "InterProfessional Simulation Immersion")
      )
      .isTrue()
    assertThat(Titles.abbreviates("Finc'l Life Skills", "Financial Life Skills")).isTrue()
    assertThat(
        Titles.abbreviates(
          "Intro-Artificl Neural Ntwrks",
          "Introduction to Artificial Neural Network and Fuzzy Systems",
        )
      )
      .isTrue()
    assertThat(Titles.abbreviates("Ntwrks", "Networks")).isTrue()
    assertThat(Titles.abbreviates("Sets", "Seminar")).isFalse()
  }

  @Test
  fun `prefers the Guide's current title, in the case UW's titles write its words`() {
    val law862 = Listing("528", 862)
    val c =
      course(
        offering(1182, 862, "528", title = "Legl Assist Institutionalized"),
        offering(1264, 862, "528", title = "Legl Assist Incarcerated Ppl"),
      )
    val catalog =
      Catalog(
        courseTitles =
          mapOf(
            law862 to "Legal Assistance to Institutionalized Persons",
            Listing("528", 900) to "Law and People",
          ),
        guideCourseTitles =
          mapOf(GuideListing("LAW", 862) to "LEGAL ASSISTANCE TO INCARCERATED PEOPLE"),
      )

    assertThat(Titles.fullTitles(listOf(c), catalog, mapOf("528" to "LAW")).values)
      .containsExactly("Legal Assistance to Incarcerated People")
    // Without the Guide's listing, the 2018 title is from before the rename.
    assertThat(Titles.fullTitles(listOf(c), catalog).values).isEmpty()
  }

  @Test
  fun `falls back to the export when a Guide title has a word no title writes`() {
    val c = course(offering(1264, 222, "600", title = "Calc&Analytic Geom 2"))
    val catalog =
      Catalog(
        courseTitles = mapOf(math222 to "Calculus and Analytic Geometry 2"),
        guideCourseTitles = mapOf(GuideListing("MATH", 222) to "CALCULUS AND ZORPTIC GEOMETRY 2"),
      )

    assertThat(Titles.fullTitles(listOf(c), catalog, mapOf("600" to "MATH")).values)
      .containsExactly("Calculus and Analytic Geometry 2")
  }

  @Test
  fun `doesn't match words out of order or with other first letters`() {
    assertThat(Titles.abbreviates("Organic Chemistry I", "Introductory Organic Chemistry"))
      .isFalse()
    assertThat(Titles.abbreviates("Geology Intro", "Introductory Geology")).isFalse()
    assertThat(Titles.abbreviates("Physics II", "Physics 3")).isFalse()
  }

  @Test
  fun `leaves a course renamed since the export without a full title`() {
    val c =
      course(
        offering(1182, 343, "220", title = "Intro Organic Chemistry"),
        offering(1252, 343, "220", title = "Organic Chemistry I"),
      )

    assertThat(fullTitle(c, Listing("220", 343) to "Introductory Organic Chemistry")).isNull()
  }

  @Test
  fun `accepts a looser match for a course titled the same around the export`() {
    val title = "Neural Base Comm"
    val catalog = Listing("315", 240) to "Neural Basis of Communication"

    assertThat(
        fullTitle(
          course(
            offering(1184, 240, "315", title = title),
            offering(1252, 240, "315", title = title),
          ),
          catalog,
        )
      )
      .isEqualTo("Neural Basis of Communication")
    assertThat(fullTitle(course(offering(1252, 240, "315", title = title)), catalog)).isNull()
  }

  @Test
  fun `needs most of the words for the looser match`() {
    assertThat(Titles.resembles("Neural Base Comm", "Neural Basis of Communication")).isTrue()
    assertThat(Titles.resembles("Voice1 Effective Communication", "Voice Training")).isFalse()
    assertThat(Titles.resembles("and of", "Anything")).isFalse()
  }

  @Test
  fun `matches a course's number reused for another course by title, not number`() {
    val ece561 = Listing("320", 561)
    val courses =
      Courses.group(
        listOf(
          offering(1084, 561, "320", title = "Charged Particl Acceleratrs"),
          offering(1222, 561, "320", title = "Prob& InfoTheory in Mach Learn"),
        ),
        listOf(Split(ece561, 1222, "reused")),
      )

    assertThat(
        Titles.fullTitles(
            courses,
            Catalog(courseTitles = mapOf(ece561 to "Charged Particle Accelerators")),
          )
          .values
      )
      .containsExactly("Charged Particle Accelerators")
    assertThat(fullTitle(courses.last(), ece561 to "Charged Particle Accelerators")).isNull()
  }

  @Test
  fun `takes a cross-listed course's title from whichever listing the catalog has`() {
    val c = course(offering(1252, 370, "448", "960", title = "Amer Environmental History"))

    assertThat(fullTitle(c, Listing("960", 370) to "American Environmental History"))
      .isEqualTo("American Environmental History")
  }

  @Test
  fun `picks the title spelled out word for word when cross-listings differ`() {
    val c = course(offering(1252, 699, "220", "600", title = "Reading & Research"))

    assertThat(
        fullTitle(
          c,
          Listing("220", 699) to "Reading and Research in Chemistry",
          Listing("600", 699) to "Reading and Research",
        )
      )
      .isEqualTo("Reading and Research")
    assertThat(
        fullTitle(
          c,
          Listing("220", 699) to "Reading and Research in Chemistry",
          Listing("600", 699) to "Reading and Research in Mathematics",
        )
      )
      .isNull()
  }

  @Test
  fun `titles an untitled course only from a catalog of when it was offered`() {
    assertThat(fullTitle(course(offering(1252, 222, "600")), math222 to "Calculus")).isNull()
    assertThat(fullTitle(course(offering(1182, 222, "600")), math222 to "Calculus"))
      .isEqualTo("Calculus")
    assertThat(fullTitle(course(offering(1252, 222, "600", title = "Calculus")))).isNull()
  }

  @Test
  fun `names a subject from the Guide, then the old list, then by its name in other capitals`() {
    val catalog =
      Catalog(
        subjectNamesByAbbreviation = mapOf("MATH" to "Mathematics", "ENGL" to "English"),
        subjectNamesByCode = mapOf("600" to "Math (old)", "476" to "Horticulture"),
      )

    assertThat(Titles.displayName("600", "MATH", "MATHEMATICS", catalog)).isEqualTo("Mathematics")
    assertThat(Titles.displayName("476", "HORT", "HORTICULTURE", catalog)).isEqualTo("Horticulture")
    assertThat(Titles.displayName("350", "ENGLISH", "ENGLISH ", catalog)).isEqualTo("English")
    assertThat(Titles.displayName("295", "E ASIAN", "EAST ASIAN LANGUAGES", catalog)).isNull()
    assertThat(Titles.displayName("943", null, null, catalog)).isNull()
  }
}
