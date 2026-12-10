package com.madgrades.coursedb

import com.google.common.truth.Truth.assertThat
import java.nio.file.Path
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class InstructorNamesTest {
  @TempDir lateinit var dir: Path

  @Test
  fun `reorders LAST,FIRST names without space after comma`() {
    assertThat(InstructorNames.normalize("SWANSON,SONA Z")).isEqualTo("SONA Z SWANSON")
    assertThat(InstructorNames.normalize("WENG,Z KEVIN")).isEqualTo("Z KEVIN WENG")
    assertThat(InstructorNames.normalize("CAMPBELL,JOHN")).isEqualTo("JOHN CAMPBELL")
  }

  @Test
  fun `reorders LAST, FIRST names with space after comma and middle initials`() {
    assertThat(InstructorNames.normalize("SMITH, JOHN")).isEqualTo("JOHN SMITH")
    assertThat(InstructorNames.normalize("SADLER, ANTHONY M.")).isEqualTo("ANTHONY M SADLER")
    assertThat(InstructorNames.normalize("DE PABLO, MARINA GALLIN"))
      .isEqualTo("MARINA GALLIN DE PABLO")
    assertThat(InstructorNames.normalize("GIL DE ZUNIGA,HOMERO")).isEqualTo("HOMERO GIL DE ZUNIGA")
  }

  @Test
  fun `keeps generational suffixes on the surname at the end`() {
    assertThat(InstructorNames.normalize("CARPENTER JR,T P")).isEqualTo("T P CARPENTER JR")
    assertThat(InstructorNames.normalize("POWELL II,JAMES KENNETH"))
      .isEqualTo("JAMES KENNETH POWELL II")
    assertThat(InstructorNames.normalize("DOTSON JR.,JEROME KERN"))
      .isEqualTo("JEROME KERN DOTSON JR")
    assertThat(InstructorNames.normalize("HARTWIG SR,KARL THEODORE"))
      .isEqualTo("KARL THEODORE HARTWIG SR")
  }

  @Test
  fun `moves trailing generational suffix from given-name part to the end`() {
    assertThat(InstructorNames.normalize("DITZLER,CHARLES ELMER IV"))
      .isEqualTo("CHARLES ELMER DITZLER IV")
    assertThat(InstructorNames.normalize("SMITH, JOHN III")).isEqualTo("JOHN SMITH III")
    assertThat(InstructorNames.normalize("JONES, ROBERT JR.")).isEqualTo("ROBERT JONES JR")
  }

  @Test
  fun `does not mistake middle initial V for a Roman numeral suffix`() {
    assertThat(InstructorNames.normalize("CREYTS,KATRINA V")).isEqualTo("KATRINA V CREYTS")
  }

  @Test
  fun `preserves FIRST LAST ordering when comma only separates suffix or credential`() {
    assertThat(InstructorNames.normalize("JAMES BROWN, JR.")).isEqualTo("JAMES BROWN JR")
    assertThat(InstructorNames.normalize("ELIZABETH A JACOBS, M.D."))
      .isEqualTo("ELIZABETH A JACOBS M.D.")
    assertThat(InstructorNames.normalize("JANE DOE, PH.D.")).isEqualTo("JANE DOE PH.D.")
  }

  @Test
  fun `handles three-part comma names with trailing suffix or extra parts`() {
    assertThat(InstructorNames.normalize("SMITH, JOHN, JR.")).isEqualTo("JOHN SMITH JR")
    assertThat(InstructorNames.normalize("SMITH, JANE A, III, M.D."))
      .isEqualTo("JANE A SMITH III M.D.")
    assertThat(InstructorNames.normalize("VAN DER BERG, ANNA, MARIA"))
      .isEqualTo("ANNA MARIA VAN DER BERG")
  }

  @Test
  fun `strips trailing periods from single-letter initials and generational suffixes`() {
    assertThat(InstructorNames.normalize("JOHN A. SMITH")).isEqualTo("JOHN A SMITH")
    assertThat(InstructorNames.normalize("J. R. SMITH")).isEqualTo("J R SMITH")
    assertThat(InstructorNames.normalize("COTTRELL,M. PATRICK")).isEqualTo("M PATRICK COTTRELL")
    assertThat(InstructorNames.normalize("LARRY BROWN JR.")).isEqualTo("LARRY BROWN JR")
    assertThat(InstructorNames.normalize("ROBERT JONES SR.")).isEqualTo("ROBERT JONES SR")
  }

  @Test
  fun `preserves periods in multi-letter abbreviations, credentials, and joined initials`() {
    assertThat(InstructorNames.normalize("DENISE ST. CLAIR")).isEqualTo("DENISE ST. CLAIR")
    assertThat(InstructorNames.normalize("MD. TAREQ MAHMOOD")).isEqualTo("MD. TAREQ MAHMOOD")
    assertThat(InstructorNames.normalize("MA. TERESA MELGAR")).isEqualTo("MA. TERESA MELGAR")
    assertThat(InstructorNames.normalize("J.R. SCHMIDT")).isEqualTo("J.R. SCHMIDT")
    assertThat(InstructorNames.normalize("ELIZABETH A JACOBS, M.D."))
      .isEqualTo("ELIZABETH A JACOBS M.D.")
  }

  @Test
  fun `collapses multiple internal spaces and trims outer whitespace`() {
    assertThat(InstructorNames.normalize("CRISTINA DE  MIGUEL")).isEqualTo("CRISTINA DE MIGUEL")
    assertThat(InstructorNames.normalize("CARRIE VAN  HALLGREN")).isEqualTo("CARRIE VAN HALLGREN")
    assertThat(InstructorNames.normalize("  JOHN   Q.   SMITH  ")).isEqualTo("JOHN Q SMITH")
    assertThat(InstructorNames.normalize("SMITH,   JOHN\t  A.")).isEqualTo("JOHN A SMITH")
  }

  @Test
  fun `leaves already-normalized FIRST LAST names untouched`() {
    assertThat(InstructorNames.normalize("MARC RENAULT")).isEqualTo("MARC RENAULT")
    assertThat(InstructorNames.normalize("STANLEY JOHNSON IV")).isEqualTo("STANLEY JOHNSON IV")
    assertThat(InstructorNames.normalize("REMY FERNÁNDEZ-O'BRIEN"))
      .isEqualTo("REMY FERNÁNDEZ-O'BRIEN")
  }

  @Test
  fun `handles edge cases with blank, punctuation-only, or missing parts around commas`() {
    assertThat(InstructorNames.normalize("")).isEqualTo("")
    assertThat(InstructorNames.normalize("   ")).isEqualTo("")
    assertThat(InstructorNames.normalize(",")).isEqualTo("")
    assertThat(InstructorNames.normalize(".")).isEqualTo("")
    assertThat(InstructorNames.normalize(". NEHARIKA")).isEqualTo("NEHARIKA")
    assertThat(InstructorNames.normalize("NIXON .")).isEqualTo("NIXON")
    assertThat(InstructorNames.normalize("RAJSHEKHAR,.")).isEqualTo("RAJSHEKHAR")
    assertThat(InstructorNames.normalize("SMITH,")).isEqualTo("SMITH")
    assertThat(InstructorNames.normalize(",JOHN")).isEqualTo("JOHN")
  }

  @Test
  fun `updates instructors table in place while preserving IDs and NULL names`() {
    val db =
      CourseDataDb(dir.resolve("course-data.sqlite"))
        .instructors(
          "0000000001" to "SWANSON,SONA Z",
          "0000000002" to "CRISTINA DE  MIGUEL",
          "0000000003" to "MARC RENAULT",
          "0000000004" to null,
        )

    val updated = db.connect().use { InstructorNames.normalizeTable(it) }

    assertThat(updated).isEqualTo(2)
    db.connect().use { conn ->
      assertThat(rows(conn, "SELECT instructor_id, name FROM instructors ORDER BY instructor_id"))
        .containsExactly(
          listOf("0000000001", "SONA Z SWANSON"),
          listOf("0000000002", "CRISTINA DE MIGUEL"),
          listOf("0000000003", "MARC RENAULT"),
          listOf("0000000004", null),
        )
        .inOrder()
    }
  }
}
