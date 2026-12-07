package com.madgrades.coursedb

import java.nio.file.Path
import java.util.concurrent.Callable
import kotlin.system.exitProcess
import picocli.CommandLine
import picocli.CommandLine.Command
import picocli.CommandLine.Option

@Command(
  name = "madgrades-course-db",
  mixinStandardHelpOptions = true,
  description = ["Builds the Madgrades database from madgrades-course-data."],
  version = ["1.0.0"],
  subcommands = [ReportCommand::class],
)
class MadgradesCourseDb {
  companion object {
    @JvmStatic
    fun main(args: Array<String>) {
      exitProcess(CommandLine(MadgradesCourseDb()).execute(*args))
    }
  }
}

@Command(
  name = "report",
  mixinStandardHelpOptions = true,
  description =
    ["Groups course-data's offerings into courses and compares their IDs with the legacy ones."],
)
class ReportCommand : Callable<Int> {
  @Option(names = ["--tables"], required = true, description = ["course-data's tables directory."])
  lateinit var tables: Path

  @Option(names = ["--legacy-ids"], description = ["Default: \${DEFAULT-VALUE}."])
  var legacyIds: Path = Path.of("legacy_ids/offerings.csv")

  @Option(names = ["--splits"], description = ["Default: \${DEFAULT-VALUE}."])
  var splits: Path = Path.of("corrections/splits.csv")

  override fun call(): Int {
    val splits = Splits.read(splits)
    val courses = Courses.group(Offerings.read(tables), splits)
    print(Report.render(courses, LegacyOfferings.read(legacyIds), splits))
    return 0
  }
}
