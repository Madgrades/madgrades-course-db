package com.madgrades.coursedb

import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import picocli.CommandLine

class MainTest {
  @TempDir lateinit var dir: Path
  private lateinit var inputs: Array<String>
  private lateinit var catalog: Array<String>
  private lateinit var codes: Array<String>

  @BeforeEach
  fun writeInputs() {
    val db =
      CourseDataDb(dir.resolve("course-data.sqlite"))
        .offerings("1222,320,561,1,Machine Lrng,320-561,", "1084,320,561,1,Accel,320-561,")
    val first = offering(1084, 561, "320")
    val legacy = dir.resolve("legacy.csv")
    Files.writeString(
      legacy,
      "term_code,course_number,subject_codes,offering_id,course_id\n" +
        "1084,561,320,${first.id},${LegacyIds.course(561, first.id)}\n",
    )
    val splits = dir.resolve("splits.textproto")
    Files.writeString(
      splits,
      """splits { subject_code: "320" course_number: 561 term_code: 1222 reason: "reused" }""",
    )
    codes =
      arrayOf(
        "--course-codes",
        "${dir.resolve("courses.csv")}",
        "--instructor-codes",
        "${dir.resolve("instructors.csv")}",
      )
    inputs =
      arrayOf(
        "--database",
        "${db.path}",
        "--legacy-ids",
        "$legacy",
        "--splits",
        "$splits",
        *codes,
      )
    val aefis = dir.resolve("aefis.csv")
    Files.writeString(
      aefis,
      "Subject Code,Course Number,Name,Description,Dept Code,Dept Description\n" +
        "E C E,561,Machine Learning,,320,ELECTRICAL AND COMPUTER ENGINEERING\n",
    )
    val areas = dir.resolve("areas.csv")
    Files.writeString(areas, "Code,Abbreviation,Subject Area\n")
    val guide = dir.resolve("guide.csv")
    Files.writeString(guide, "abbreviation,name\n")
    catalog =
      arrayOf(
        "--aefis-courses",
        "$aefis",
        "--subject-areas",
        "$areas",
        "--guide-subjects",
        "$guide",
      )
  }

  private fun run(vararg args: String): String {
    val out = ByteArrayOutputStream()
    val stdout = System.out
    System.setOut(PrintStream(out))
    try {
      assertThat(CommandLine(MadgradesCourseDb()).execute(*args)).isEqualTo(0)
    } finally {
      System.setOut(stdout)
    }
    return out.toString()
  }

  private val summary =
    """
    Offerings: 2, 1 with a legacy ID
    Courses: 2, 1 with a legacy ID
    Legacy offerings: 1, 0 replaced, 0 with no current offering
    Legacy courses: 1, 0 replaced
    Splits: 1, across 2 courses

    """
      .trimIndent()

  @Test
  fun `report summarizes IDs against the legacy ones`() {
    assertThat(run("report", *inputs)).isEqualTo(summary)
  }

  @Test
  fun `build fails until assign-codes gives every course a code`() {
    val output = dir.resolve("madgrades.sqlite")

    // A distinct exit code, so CI knows assign-codes is the fix.
    assertThat(CommandLine(MadgradesCourseDb()).execute("build", *inputs, "-o", "$output"))
      .isEqualTo(MissingCodes.EXIT_CODE)
    assertThat(run("assign-codes", *inputs))
      .isEqualTo("Added 2 course codes to ${codes[1]} and 0 instructor codes to ${codes[3]}\n")
    assertThat(run("assign-codes", *inputs))
      .isEqualTo("Added 0 course codes to ${codes[1]} and 0 instructor codes to ${codes[3]}\n")
    run("build", *inputs, "-o", "$output")
  }

  @Test
  fun `build writes the database and reports on it`() {
    val output = dir.resolve("madgrades.sqlite")
    run("assign-codes", *inputs)

    assertThat(run("build", *inputs, *catalog, "-o", "$output"))
      .isEqualTo(
        summary +
          "Grades without a course offering: 0\n" +
          "Courses with a full title: 1 of 2\n" +
          "Subjects with a display name: 0 of 0\n" +
          "Codes: 2 of 4 to 4 characters for courses, 0 for instructors\n"
      )
    assertThat(Files.exists(output)).isTrue()
  }

  @Test
  fun `search prints the top results with their names`() {
    val output = dir.resolve("madgrades.sqlite")
    run("assign-codes", *inputs)
    run("build", *inputs, *catalog, "-o", "$output")

    assertThat(run("search", "--database", "$output", "courses", "learning"))
      .endsWith("\t320 561 Machine Learning\n")
    assertThat(run("search", "--database", "$output", "instructors", "nobody")).isEmpty()
  }

  @Test
  fun `retire adds the published IDs a build would lose, so build passes`() {
    val published = dir.resolve("published.sqlite")
    // Published when E C E 561 was cross-listed with COMP SCI, which course-data no longer has.
    val first =
      CourseDataDb(dir.resolve("first.sqlite"))
        .offerings("1222,266,561,2,ML,266-561,", "1222,320,561,1,ML,266-561,")
    val firstInputs = arrayOf("--database", "${first.path}", "--legacy-ids", inputs[3], *codes)
    run("assign-codes", *firstInputs)
    run("build", *firstInputs, "-o", "$published")
    val output = dir.resolve("madgrades.sqlite")

    assertThat(
        CommandLine(MadgradesCourseDb())
          .execute("build", *inputs, "-o", "$output", "--published", "$published")
      )
      .isEqualTo(1)
    assertThat(run("retire", *inputs, "--published", "$published"))
      .isEqualTo("Added 1 legacy offerings to ${inputs[3]}\n")
    // The published course's code now leads to the course that replaced it, which needs none.
    assertThat(run("assign-codes", *inputs))
      .isEqualTo("Added 1 course codes to ${codes[1]} and 0 instructor codes to ${codes[3]}\n")
    run("build", *inputs, "-o", "$output", "--published", "$published")
  }
}
