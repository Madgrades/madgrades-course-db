package com.madgrades.coursedb

import java.nio.file.Path
import java.sql.DriverManager
import java.util.concurrent.Callable
import kotlin.system.exitProcess
import picocli.CommandLine
import picocli.CommandLine.Command
import picocli.CommandLine.Mixin
import picocli.CommandLine.Option

@Command(
  name = "madgrades-course-db",
  mixinStandardHelpOptions = true,
  description = ["Builds the Madgrades database from madgrades-course-data."],
  version = ["1.0.0"],
  subcommands = [BuildCommand::class, ReportCommand::class],
)
class MadgradesCourseDb {
  companion object {
    @JvmStatic
    fun main(args: Array<String>) {
      exitProcess(CommandLine(MadgradesCourseDb()).execute(*args))
    }
  }
}

/** Options both commands take. */
class Inputs {
  @Option(
    names = ["--database"],
    required = true,
    description = ["course-data's madgrades.sqlite, as its export writes it."],
  )
  lateinit var database: Path

  @Option(names = ["--legacy-ids"], description = ["Default: \${DEFAULT-VALUE}."])
  var legacyIds: Path = Path.of("legacy_ids/offerings.csv")

  @Option(names = ["--splits"], description = ["Default: \${DEFAULT-VALUE}."])
  var splits: Path = Path.of("corrections/splits.csv")
}

@Command(
  name = "build",
  mixinStandardHelpOptions = true,
  description = ["Builds Madgrades' database from course-data's, and reports on it."],
)
class BuildCommand : Callable<Int> {
  @Mixin lateinit var inputs: Inputs

  @Option(names = ["-o", "--output"], description = ["Default: \${DEFAULT-VALUE}."])
  var output: Path = Path.of("madgrades.sqlite")

  override fun call(): Int {
    print(
      Build.run(
        inputs.database,
        output,
        LegacyOfferings.read(inputs.legacyIds),
        Splits.read(inputs.splits),
      )
    )
    return 0
  }
}

@Command(
  name = "report",
  mixinStandardHelpOptions = true,
  description =
    ["Groups course-data's offerings into courses and compares their IDs with the legacy ones."],
)
class ReportCommand : Callable<Int> {
  @Mixin lateinit var inputs: Inputs

  override fun call(): Int {
    val splits = Splits.read(inputs.splits)
    val offerings =
      DriverManager.getConnection("jdbc:sqlite:file:${inputs.database}?mode=ro").use {
        Offerings.read(it)
      }
    print(
      Report.render(
        Courses.group(offerings, splits),
        LegacyOfferings.read(inputs.legacyIds),
        splits,
      )
    )
    return 0
  }
}
