package com.madgrades.coursedb

import com.google.common.truth.Truth.assertThat
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir

class CatalogTest {
  @TempDir lateinit var dir: Path

  private fun write(name: String, text: String) =
    dir.resolve(name).also { Files.writeString(it, text) }

  @Test
  fun `parses quoted fields with commas, quotes and line breaks`() {
    assertThat(parseCsv("a,\"b, \"\"c\"\"\nd\",e\r\nf,,g\n\n"))
      .containsExactly(listOf("a", "b, \"c\"\nd", "e"), listOf("f", "", "g"))
      .inOrder()
    assertThat(parseCsv("a,b")).containsExactly(listOf("a", "b"))
  }

  @Test
  fun `reads rows by their header's names, and rejects rows of another length`() {
    assertThat(readCsv(write("ok.csv", "x,y\n1,2\n")))
      .containsExactly(mapOf("x" to "1", "y" to "2"))
    assertThrows<IllegalArgumentException> { readCsv(write("bad.csv", "x,y\n1\n")) }
    assertThrows<IllegalArgumentException> { readCsv(write("empty.csv", "")) }
  }

  @Test
  fun `reads course titles by subject code, leaving out listings named two ways`() {
    val catalog =
      Catalog.read(
        write(
          "aefis.csv",
          "Subject Code,Course Number,Name,Description,Dept Code,Dept Description\n" +
            "ISyE,191,\"The Practice of  Industrial Engineering \",\"About, it\",490,ISYE\n" +
            "MATH,222,Calculus 2,,600,MATH\n" +
            "MATH,222,Calculus 2,,600,MATH\n" +
            "MATH,699,Reading,,600,MATH\n" +
            "MATH,699,Research,,600,MATH\n" +
            "MATH,x,Nothing,,600,MATH\n" +
            "MATH,1,,,600,MATH\n",
        ),
        write(
          "guide-courses.csv",
          "course,title\n" +
            "COMP SCI/L I S 102,INTRODUCTION TO  COMPUTING\n" +
            "L I S/COMP SCI 102,INTRODUCTION TO COMPUTING\n" +
            "MATH 699,READING\n" +
            "MATH 699,RESEARCH\n" +
            "MATH,NO NUMBER\n",
        ),
        write("areas.csv", "Code,Abbreviation,Subject Area\r\n476,HORT,Horticulture\r\n"),
        write("guide.csv", "abbreviation,name\nL I S,Library and Information Studies\n"),
      )

    assertThat(catalog.courseTitles)
      .containsExactly(
        Listing("490", 191),
        "The Practice of Industrial Engineering",
        Listing("600", 222),
        "Calculus 2",
      )
    assertThat(catalog.courseDescriptions).containsExactly("About, it")
    assertThat(catalog.guideCourseTitles)
      .containsExactly(
        GuideListing("COMP SCI", 102),
        "INTRODUCTION TO COMPUTING",
        GuideListing("L I S", 102),
        "INTRODUCTION TO COMPUTING",
      )
    assertThat(catalog.subjectNamesByCode).containsExactly("476", "Horticulture")
    assertThat(catalog.subjectNamesByAbbreviation)
      .containsExactly("L I S", "Library and Information Studies")
  }

  @Test
  fun `the newest archived edition's titles supersede the snapshot's`() {
    val catalog =
      Catalog.read(
        write(
          "aefis.csv",
          "Subject Code,Course Number,Name,Description,Dept Code,Dept Description\n",
        ),
        write("guide-courses.csv", "course,title\nCOMP SCI 200,OLD TITLE\nMATH 221,CALCULUS\n"),
        write("areas.csv", "Code,Abbreviation,Subject Area\n"),
        write("guide.csv", "abbreviation,name\n"),
        write(
          "catalog_course.csv",
          "edition_id,period_id,code,title\nguide-catalog:ay:2026-27:2,ay:2026-27,COMP SCI 200,PROGRAMMING I\n",
        ),
      )
    assertThat(catalog.guideCourseTitles)
      .containsExactly(
        GuideListing("COMP SCI", 200),
        "PROGRAMMING I",
        GuideListing("MATH", 221),
        "CALCULUS",
      )
  }
}
