package com.madgrades.coursedb

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.Callable
import kotlin.system.exitProcess
import picocli.CommandLine
import picocli.CommandLine.Command
import picocli.CommandLine.Mixin
import picocli.CommandLine.Option
import picocli.CommandLine.Parameters

@Command(
  name = "madgrades-course-db",
  mixinStandardHelpOptions = true,
  description = ["Builds the Madgrades database from madgrades-course-data."],
  version = ["1.0.0"],
  subcommands =
    [
      BuildCommand::class,
      ReportCommand::class,
      RetireCommand::class,
      AssignCodesCommand::class,
      SearchCommand::class,
      FixtureCommand::class,
    ],
)
class MadgradesCourseDb {
  companion object {
    @JvmStatic
    fun main(args: Array<String>) {
      exitProcess(CommandLine(MadgradesCourseDb()).execute(*args))
    }
  }
}

/** Options the commands that read course-data take. */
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
  var splits: Path = Path.of("config/splits.textproto")

  @Option(names = ["--course-codes"], description = ["Default: \${DEFAULT-VALUE}."])
  var courseCodes: Path = Path.of("codes/courses.csv")

  @Option(names = ["--instructor-codes"], description = ["Default: \${DEFAULT-VALUE}."])
  var instructorCodes: Path = Path.of("codes/instructors.csv")

  @Option(names = ["--short-codes"], description = ["Default: \${DEFAULT-VALUE}."])
  var shortCodes: Path = Path.of("config/short_codes.textproto")

  /** The code ledgers, empty where a ledger file doesn't exist yet. */
  fun codes(): CodeLedgers {
    fun rows(path: Path) = if (Files.exists(path)) CodeLedger.read(path) else emptyList()
    return CodeLedgers(ShortCodes.read(shortCodes), rows(courseCodes), rows(instructorCodes))
  }
}

/** The config and catalog files `build` and `fixture` read besides [Inputs]. */
class BuildOptions {
  @Option(names = ["--course-synonyms"], description = ["Default: \${DEFAULT-VALUE}."])
  var courseSynonyms: Path = Path.of("config/course_synonyms.textproto")

  @Option(names = ["--nicknames"], description = ["Default: \${DEFAULT-VALUE}."])
  var nicknames: Path = Path.of("config/nicknames.textproto")

  @Option(names = ["--aefis-courses"], description = ["Default: \${DEFAULT-VALUE}."])
  var aefisCourses: Path = Path.of("catalog/aefis_courses.csv")

  @Option(names = ["--guide-courses"], description = ["Default: \${DEFAULT-VALUE}."])
  var guideCourses: Path = Path.of("catalog/guide_courses.csv")

  @Option(names = ["--subject-areas"], description = ["Default: \${DEFAULT-VALUE}."])
  var subjectAreas: Path = Path.of("catalog/subject_areas.csv")

  @Option(names = ["--guide-subjects"], description = ["Default: \${DEFAULT-VALUE}."])
  var guideSubjects: Path = Path.of("catalog/guide_subjects.csv")

  @Option(
    names = ["--clean-grades"],
    description =
      [
        "Directory of clean/grades/<term>.csv for fallback provenance, beside clean/dir for the " +
          "sections'. Default: \${DEFAULT-VALUE}."
      ],
  )
  var cleanGrades: Path = Path.of("course-data/clean/grades")

  @Option(
    names = ["--archive"],
    description =
      [
        "A copy of madgrades-pdf-archive's sources.textproto, manifest/ and each catalog " +
          "folder's files.tsv at the commit course-data's pdf-archive.rev pins. Without it the " +
          "provenance tables are empty."
      ],
  )
  var archive: Path? = null

  @Option(names = ["--archive-commit"], description = ["The commit --archive is a copy of."])
  var archiveCommit: String = ""

  /**
   * The catalog snapshots, with the Guide's titles from the newest archived catalog edition in
   * [sourceTables] superseding `guide_courses.csv` where it has them.
   */
  fun catalog(): Catalog {
    val newest = archive().chains(CatalogFacts.SOURCE).values.lastOrNull()?.lastOrNull()
    val edition =
      newest
        ?.let { sourceTables.resolve("catalog_course/${CatalogFacts.fileName(it)}.csv") }
        ?.takeIf { Files.exists(it) }
    return Catalog.read(aefisCourses, guideCourses, subjectAreas, guideSubjects, edition)
  }

  fun archive(): Archive = archive?.let { Archive.read(it, archiveCommit) } ?: Archive.EMPTY

  @Option(
    names = ["--source-tables"],
    description =
      [
        "course-data's tables/, for the Guide catalog's tables (catalog_course and the rest). " +
          "Default: \${DEFAULT-VALUE}."
      ],
  )
  var sourceTables: Path = Path.of("course-data/tables")
}

@Command(
  name = "build",
  mixinStandardHelpOptions = true,
  description = ["Builds Madgrades' database from course-data's, and reports on it."],
)
class BuildCommand : Callable<Int> {
  @Mixin lateinit var inputs: Inputs

  @Option(names = ["-o", "--output"], description = ["Default: \${DEFAULT-VALUE}."])
  var output: Path = Path.of("course-db.sqlite")

  @Option(
    names = ["--published"],
    description =
      ["The last published course-db.sqlite. Fails if any of its IDs would stop working."],
  )
  var published: Path? = null

  @Mixin lateinit var options: BuildOptions

  @Option(
    names = ["--history"],
    description = ["Where to write the superseded versions. Default: \${DEFAULT-VALUE}."],
  )
  var history: Path = Path.of("course-history.sqlite")

  @Option(
    names = ["--catalog-unmatched"],
    description = ["Where to list catalog courses matching no course. Default: \${DEFAULT-VALUE}."],
  )
  var catalogUnmatched: Path = Path.of("catalog-unmatched.csv")

  @Option(names = ["--release-tag"], description = ["The release the database is built for."])
  var releaseTag: String = ""

  @Option(names = ["--course-data-commit"], description = ["The course-data commit built from."])
  var courseDataCommit: String = ""

  @Option(
    names = ["--extractor-digest"],
    description = ["The digest of the extractor image course-data pins."],
  )
  var extractorDigest: String = ""

  override fun call(): Int {
    val report =
      try {
        Build.run(
          inputs.database,
          output,
          LegacyOfferings.read(inputs.legacyIds),
          Splits.read(inputs.splits),
          inputs.codes(),
          Synonyms.read(options.courseSynonyms),
          Synonyms.read(options.nicknames),
          published,
          options.catalog(),
          cleanGrades = options.cleanGrades,
          archive = options.archive(),
          release = ReleaseInfo(releaseTag, courseDataCommit, extractorDigest),
          sourceTables = options.sourceTables,
          history = history,
          catalogUnmatched = catalogUnmatched,
        )
      } catch (e: MissingCodes) {
        System.err.println(e.message)
        return MissingCodes.EXIT_CODE
      }
    print(report)
    return 0
  }
}

@Command(
  name = "fixture",
  mixinStandardHelpOptions = true,
  description =
    [
      "Builds a small database of a few courses for end-to-end tests, with every table a release " +
        "has: course-data's database cut down to the listed courses, then built as a release is."
    ],
)
class FixtureCommand : Callable<Int> {
  @Mixin lateinit var inputs: Inputs

  @Mixin lateinit var options: BuildOptions

  @Option(names = ["--courses"], description = ["Default: \${DEFAULT-VALUE}."])
  var courses: Path = Path.of("fixture/courses.txt")

  @Option(names = ["-o", "--output"], description = ["Default: \${DEFAULT-VALUE}."])
  var output: Path = Path.of("course-db-fixture.sqlite")

  override fun call(): Int {
    val splits = Splits.read(inputs.splits)
    val subset = Files.createTempFile("course-data-subset", ".sqlite")
    try {
      Fixture.subset(inputs.database, subset, Fixture.readSelection(courses), splits)
      print(
        Build.run(
          subset,
          output,
          LegacyOfferings.read(inputs.legacyIds),
          splits,
          inputs.codes(),
          Synonyms.read(options.courseSynonyms),
          Synonyms.read(options.nicknames),
          catalog = options.catalog(),
          subset = true,
          cleanGrades = options.cleanGrades,
          archive = options.archive(),
          sourceTables = options.sourceTables,
        )
      )
    } finally {
      Files.deleteIfExists(subset)
    }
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
    val offerings = readOnly(inputs.database).use { Offerings.read(it) }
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

@Command(
  name = "retire",
  mixinStandardHelpOptions = true,
  description =
    [
      "Adds the IDs of the last published database that would stop working to the legacy IDs, " +
        "so links to them keep working."
    ],
)
class RetireCommand : Callable<Int> {
  @Mixin lateinit var inputs: Inputs

  @Option(
    names = ["--published"],
    required = true,
    description = ["The last published course-db.sqlite."],
  )
  lateinit var published: Path

  override fun call(): Int {
    val legacy = LegacyOfferings.read(inputs.legacyIds)
    val courses =
      Courses.group(
        readOnly(inputs.database).use { Offerings.read(it) },
        Splits.read(inputs.splits),
      )
    val missing =
      readOnly(published).use {
        PublishedIds.missing(it, courses, LegacyMatches.match(legacy, courses))
      }
    LegacyOfferings.append(inputs.legacyIds, missing)
    println("Added ${missing.size} legacy offerings to ${inputs.legacyIds}")
    return 0
  }
}

@Command(
  name = "assign-codes",
  mixinStandardHelpOptions = true,
  description =
    [
      "Gives each course and instructor without a code the next permanent number, appending them " +
        "to the code ledgers."
    ],
)
class AssignCodesCommand : Callable<Int> {
  @Mixin lateinit var inputs: Inputs

  override fun call(): Int {
    val (courses, instructors) =
      Build.assignCodes(
        inputs.database,
        LegacyOfferings.read(inputs.legacyIds),
        Splits.read(inputs.splits),
        inputs.codes(),
      )
    CodeLedger.append(inputs.courseCodes, courses)
    CodeLedger.append(inputs.instructorCodes, instructors)
    println(
      "Added ${courses.size} course codes to ${inputs.courseCodes} and ${instructors.size} " +
        "instructor codes to ${inputs.instructorCodes}"
    )
    return 0
  }
}

@Command(
  name = "search",
  mixinStandardHelpOptions = true,
  description = ["Searches a database that build wrote, printing the top results."],
)
class SearchCommand : Callable<Int> {
  enum class Kind {
    courses,
    subjects,
    instructors,
  }

  @Option(names = ["--database"], description = ["Default: \${DEFAULT-VALUE}."])
  var database: Path = Path.of("course-db.sqlite")

  @Option(names = ["--limit"], description = ["Default: \${DEFAULT-VALUE}."]) var limit: Int = 10

  @Parameters(index = "0", description = ["One of: \${COMPLETION-CANDIDATES}."])
  lateinit var kind: Kind

  @Parameters(index = "1..*", description = ["The query."]) lateinit var query: List<String>

  override fun call(): Int {
    readOnly(database).use { db ->
      val search = Search(db)
      val q = query.joinToString(" ")
      val (ids, describe) =
        when (kind) {
          Kind.courses -> search.courses(q, limit) to COURSE
          Kind.subjects -> search.subjects(q, limit) to SUBJECT
          Kind.instructors -> search.instructors(q, limit) to INSTRUCTOR
        }
      db.prepareStatement(describe).use { s ->
        for (id in ids) {
          s.setString(1, id)
          s.executeQuery().use { r -> if (r.next()) println("$id\t${r.getString(1)}") }
        }
      }
    }
    return 0
  }

  private companion object {
    const val COURSE =
      "SELECT (SELECT group_concat(subject, '/') FROM (SELECT DISTINCT " +
        "coalesce(s.abbreviation, o.subject_code) AS subject " +
        "FROM course_offerings co JOIN offerings o USING (course_offering_id) " +
        "LEFT JOIN subjects s USING (subject_code) WHERE co.course_id = c.course_id " +
        "ORDER BY subject)) || ' ' || course_number || ' ' || coalesce(full_title, title) " +
        "FROM courses c WHERE course_id = ?"
    const val SUBJECT =
      "SELECT abbreviation || ' ' || coalesce(display_name, name) FROM subjects WHERE subject_code = ?"
    const val INSTRUCTOR = "SELECT name FROM instructors WHERE instructor_id = ?"
  }
}
