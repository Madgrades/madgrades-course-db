package com.madgrades.coursedb

import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import picocli.CommandLine

class MainTest {

  @Test
  fun `report summarizes IDs against the legacy ones`(@TempDir dir: Path) {
    val tables =
      writeOfferings(
        dir.resolve("tables"),
        "1222,320,561,1,ML,320-561,",
        "1084,320,561,1,Accel,320-561,",
      )
    val legacy = dir.resolve("legacy.csv")
    val first = offering(1084, 561, "320")
    Files.writeString(
      legacy,
      "term_code,course_number,subject_codes,offering_id,course_id\n" +
        "1084,561,320,${first.id},${LegacyIds.course(561, first.id)}\n",
    )
    val splits = dir.resolve("splits.csv")
    Files.writeString(splits, "subject_code,course_number,term_code,reason\n320,561,1222,reused\n")

    val out = ByteArrayOutputStream()
    val stdout = System.out
    System.setOut(PrintStream(out))
    val code =
      try {
        CommandLine(MadgradesCourseDb())
          .execute(
            "report",
            "--tables",
            "$tables",
            "--legacy-ids",
            "$legacy",
            "--splits",
            "$splits",
          )
      } finally {
        System.setOut(stdout)
      }

    assertThat(code).isEqualTo(0)
    assertThat(out.toString())
      .isEqualTo(
        """
        Offerings: 2, 1 with a legacy ID
        Courses: 2, 1 with a legacy ID
        Legacy offerings: 1, 0 replaced, 0 with no current offering
        Legacy courses: 1, 0 replaced
        Splits: 1, across 2 courses

        """
          .trimIndent()
      )
  }
}
