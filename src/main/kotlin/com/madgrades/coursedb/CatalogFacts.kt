package com.madgrades.coursedb

import java.nio.file.Files
import java.nio.file.Path
import java.sql.Connection
import java.util.UUID

/** A course as one Guide edition prints it, from course-data's `clean/guide-catalog/` tables. */
data class CatalogCourse(
  val code: String,
  val title: String,
  /** The fewest and most credits it can be taken for, as printed: 3 and 3 for "3 credits". */
  val creditsMin: Int,
  val creditsMax: Int,
  val description: String,
  val learningOutcomes: String,
  val requisites: String,
  val requisiteStatus: String,
  val tree: String?,
  val exclusions: String?,
  val page: Int? = null,
  val column: Int? = null,
  /** The term the catalog says it was last taught, or null when it says none. */
  val lastTaught: Int? = null,
)

/**
 * One label on a course's Course Designation line, as printed: its [category] ("Breadth") and
 * [value] ("Humanities"), and whether it holds for some sections only, such as Honors Optional.
 */
data class CatalogDesignation(
  val category: String,
  val value: String,
  val sectionSpecific: Boolean,
)

/** A course a requisite needs: `required`, `one_of` or `concurrent`, by catalog codes. */
data class CatalogEdge(val code: String, val requiredCode: String, val kind: String)

/** An edition on its key's chain and the courses it prints, with their listings. */
data class CatalogEdition(
  val edition: Edition,
  val courses: List<CatalogCourse>,
  val entries: List<CatalogEntry>,
  val edges: List<CatalogEdge> = emptyList(),
  val designations: Map<String, List<CatalogDesignation>> = emptyMap(),
) {
  val year: Int
    get() = Periods.yearStart(edition.key)!!

  /** The share of requisites read in full, of those that aren't only exclusions. */
  val requisiteCoverage: Double
    get() {
      val read = courses.filter { it.requisiteStatus in setOf("full", "partial", "unparsed") }
      return if (read.isEmpty()) 100.0
      else 100.0 * read.count { it.requisiteStatus == "full" } / read.size
    }
}

/**
 * The Guide catalog's facts: each course's description and learning outcomes, its credits, its
 * requisites and its designations, at the academic year of the edition that printed them
 * (docs/DATA-HISTORY.md in madgrades.com). The catalog is a latest-policy source, so the current
 * tables hold the newest year's latest edition, and every other version goes to the `_history`
 * tables, which the release keeps out of the served file.
 */
object CatalogFacts {
  const val SOURCE = "guide-catalog"

  /** How far requisite coverage may fall from one edition to the next, in points. */
  const val MAX_COVERAGE_DROP = 2.0

  /** An edition's file name in course-data's tables: `2025-26.1` for `ay:2025-26`, edition 1. */
  fun fileName(edition: Edition) = "${edition.key.removePrefix("ay:")}.${edition.n}"

  /**
   * The editions on [archive]'s chains, oldest key first, from course-data's `tables/`
   * (`catalog_course`, `catalog_listing`, `catalog_requisite`, `catalog_requisite_edge` and
   * `catalog_designation`, a file per edition).
   */
  fun read(tables: Path, archive: Archive): List<CatalogEdition> =
    archive.chains(SOURCE).values.flatten().map { edition ->
      fun table(name: String): List<Map<String, String>> {
        val file = tables.resolve(name).resolve("${fileName(edition)}.csv")
        require(Files.exists(file)) { "${edition.editionId}: no $file" }
        return readCsv(file).onEach {
          require(it.getValue("edition_id") == edition.editionId) {
            "$file: a row of ${it.getValue("edition_id")}, not ${edition.editionId}"
          }
        }
      }
      val listings =
        table("catalog_listing")
          .groupBy(
            { it.getValue("code") },
            { GuideListing(it.getValue("subject"), it.getValue("number").toInt()) },
          )
      val requisites = table("catalog_requisite").associateBy { it.getValue("code") }
      val courses =
        table("catalog_course").map {
          val code = it.getValue("code")
          val requisite = requisites[code]
          CatalogCourse(
            code,
            it.getValue("title"),
            it.getValue("credits_min").toInt(),
            it.getValue("credits_max").toInt(),
            it.getValue("description"),
            it.getValue("learning_outcomes"),
            it.getValue("requisites"),
            it.getValue("requisite_status"),
            requisite?.getValue("tree")?.ifEmpty { null },
            requisite?.getValue("exclusions")?.ifEmpty { null },
            it["page"]?.toIntOrNull(),
            it["column"]?.toIntOrNull(),
            it["last_taught_term"]?.toIntOrNull(),
          )
        }
      CatalogEdition(
        edition,
        courses,
        courses.map {
          CatalogEntry(it.code, listings[it.code].orEmpty(), it.title, it.lastTaught)
        },
        table("catalog_requisite_edge").map {
          CatalogEdge(it.getValue("code"), it.getValue("required_code"), it.getValue("kind"))
        },
        // Rows come in printed order, which the served table keeps as each label's position.
        table("catalog_designation")
          .groupBy(
            { it.getValue("code") },
            {
              CatalogDesignation(
                it.getValue("category"),
                it.getValue("value"),
                when (val flag = it.getValue("section_specific")) {
                  "true" -> true
                  "false" -> false
                  else -> error("${edition.editionId}: section_specific is \"$flag\"")
                },
              )
            },
          ),
      )
    }

  /** One problem per edition whose requisite coverage fell more than [MAX_COVERAGE_DROP]. */
  fun coverageDrops(editions: List<CatalogEdition>): List<String> =
    editions.zipWithNext().mapNotNull { (before, after) ->
      if (before.requisiteCoverage - after.requisiteCoverage <= MAX_COVERAGE_DROP) null
      else
        "${after.edition.editionId} reads ${"%.1f".format(after.requisiteCoverage)}% of " +
          "requisites in full, down from ${"%.1f".format(before.requisiteCoverage)}% in " +
          before.edition.editionId
    }

  /**
   * Writes the current and `_history` tables of the catalog's facts for [editions], each course
   * matched by [matcher]. Returns the report's lines; [unmatched], when given, gets every unmatched
   * code of every edition.
   */
  fun write(
    db: Connection,
    editions: List<CatalogEdition>,
    matcher: CatalogMatcher,
    unmatched: Path?,
  ): String {
    val drops = coverageDrops(editions)
    check(drops.isEmpty()) { "Requisite coverage fell:\n" + drops.joinToString("\n") }
    val report = StringBuilder()
    val misses = mutableListOf<String>()
    val descriptions = mutableListOf<EditionFacts<UUID, List<String?>, List<Int?>>>()
    val credits = mutableListOf<EditionFacts<UUID, List<Int>, List<Int?>>>()
    val requisites = mutableListOf<EditionFacts<UUID, List<String?>, List<Int?>>>()
    val designations = mutableListOf<EditionFacts<UUID, List<CatalogDesignation>, List<Int?>>>()
    var edges = emptyList<List<String>>()
    var disagreeing = emptyList<String>()
    var disagreeingCredits = emptyList<String>()
    for (edition in editions) {
      val matches = matcher.matchAll(edition.entries, edition.year)
      val unlabelled = disagreeingCourses(edition, matcher) { it.labels }
      val uncounted = disagreeingCourses(edition, matcher) { it.credits }
      // The newest edition's requisites are the current ones, so its edges are too.
      if (edition === editions.last()) {
        // Only courses an entry was kept for had designations or credits to leave out.
        val kept = matches.values.mapNotNull { it.courseId }.toSet()
        disagreeing = unlabelled.filterKeys { it in kept }.values.sorted()
        disagreeingCredits = uncounted.filterKeys { it in kept }.values.sorted()
        val resolved =
          edition.edges.map { e ->
            Triple(matches[e.code]?.courseId, matches[e.requiredCode]?.courseId, e.kind)
          }
        edges =
          resolved
            .mapNotNull { (from, to, kind) ->
              if (from == null || to == null) null else listOf(from.toString(), to.toString(), kind)
            }
            .distinct()
        report.append(
          "${edition.edition.editionId}: ${resolved.count { it.first != null && it.second != null }} " +
            "of ${resolved.size} requisite edges resolved to two courses\n"
        )
      }
      val matched = edition.courses.mapNotNull { c -> matches[c.code]?.courseId?.let { it to c } }
      for ((code, match) in matches) {
        if (match.courseId == null)
          misses.add(csvLine(edition.edition.editionId, code, match.reason))
      }
      val id = edition.edition.editionId
      report.append(
        "$id: ${matched.size} of ${edition.courses.size} courses matched " +
          "(${"%.1f".format(100.0 * matched.size / edition.courses.size.coerceAtLeast(1))}%); " +
          "$id: requisites read in full for ${"%.1f".format(edition.requisiteCoverage)}%\n"
      )
      descriptions.add(
        EditionFacts(
          edition.edition,
          matched.associate { (courseId, c) ->
            courseId to
              (listOf(
                c.code,
                c.title,
                c.description.ifEmpty { null },
                c.learningOutcomes.ifEmpty { null },
              ) to listOf(c.page, c.column))
          },
        )
      )
      requisites.add(
        EditionFacts(
          edition.edition,
          matched
            .filter { it.second.requisites.isNotEmpty() }
            .associate { (courseId, c) ->
              courseId to
                (listOf(c.requisites, c.tree, c.requisiteStatus, c.exclusions) to
                  listOf(c.page, c.column))
            },
        )
      )
      // Like designations, credits are left out where a course's listings' entries print
      // different ones, since the page can't tell which listing a student came through.
      credits.add(
        EditionFacts(
          edition.edition,
          matched
            .filter { (courseId, _) -> courseId !in uncounted }
            .associate { (courseId, c) ->
              courseId to (listOf(c.creditsMin, c.creditsMax) to listOf(c.page, c.column))
            },
        )
      )
      designations.add(
        EditionFacts(
          edition.edition,
          matched
            .filter { (courseId, _) -> courseId !in unlabelled }
            .mapNotNull { (courseId, c) ->
              edition.designations[c.code]?.let { courseId to (it to listOf(c.page, c.column)) }
            }
            .toMap(),
        )
      )
    }
    if (unmatched != null) Files.write(unmatched, listOf("edition_id,code,reason") + misses)
    if (editions.isNotEmpty())
      report.append(
        "Courses without designations because their listings' catalog entries disagree: " +
          "${disagreeing.size}" +
          (if (disagreeing.isEmpty()) "" else " (${disagreeing.joinToString(", ")})") +
          "\n" +
          "Courses without credits because their listings' catalog entries disagree: " +
          "${disagreeingCredits.size}" +
          (if (disagreeingCredits.isEmpty()) ""
          else " (${disagreeingCredits.joinToString(", ")})") +
          "\n"
      )
    if (matcher.aliases.isNotEmpty()) {
      report.append(
        "Subject abbreviations learned from cross-listings: " +
          matcher.aliases.entries.joinToString(", ") { "${it.key} = ${it.value}" } +
          "\n"
      )
    }

    val keys = "course_id TEXT NOT NULL, period_id TEXT NOT NULL REFERENCES period"
    val provenance =
      "source_page INTEGER, source_column INTEGER, " +
        "recorded_seq INTEGER NOT NULL REFERENCES source_edition(seq), " +
        "source_file_id INTEGER NOT NULL REFERENCES source_file"
    val description =
      "catalog_code TEXT NOT NULL, title TEXT NOT NULL, text TEXT, learning_outcomes TEXT"
    val requisite =
      "text TEXT NOT NULL, tree TEXT CHECK (tree IS NULL OR json_valid(tree)), " +
        "status TEXT NOT NULL, exclusions TEXT CHECK (exclusions IS NULL OR json_valid(exclusions))"
    writeFact(db, "course_description", "$keys, $description, $provenance", 4, descriptions)
    val credit =
      "credits_min INTEGER NOT NULL CHECK (credits_min >= 0), " +
        "credits_max INTEGER NOT NULL CHECK (credits_max >= credits_min)"
    writeFact(db, "course_credits", "$keys, $credit, $provenance", 2, credits)
    val since = "tree_since_seq INTEGER NOT NULL REFERENCES source_edition(seq)"
    writeFact(db, "course_requisite", "$keys, $requisite, $since, $provenance", 5, requisites) {
      treeSince(it)
    }
    writeDesignations(db, keys, provenance, designations)
    val offPage = offPageCitations(db, editions, matcher)
    check(offPage.isEmpty()) {
      "Catalog entries cited for a course none of whose listings they print:\n" +
        offPage.joinToString("\n")
    }
    db.execute(
      "CREATE TABLE current_course_requisite_edge (" +
        "course_id TEXT NOT NULL REFERENCES current_course_requisite(course_id), " +
        "required_course_id TEXT NOT NULL REFERENCES courses, " +
        "kind TEXT NOT NULL CHECK (kind IN ('required', 'one_of', 'concurrent')), " +
        "PRIMARY KEY (course_id, required_course_id, kind)) STRICT"
    )
    val current =
      db.prepareStatement("SELECT course_id FROM current_course_requisite").use { st ->
        st.executeQuery().use { rs -> buildSet { while (rs.next()) add(rs.getString(1)) } }
      }
    db.batch(
      "INSERT INTO current_course_requisite_edge VALUES (?, ?, ?)",
      edges.filter { it[0] in current },
    ) {
      it
    }
    return report.toString()
  }

  /**
   * Writes `current_course_designation` and its history: a row per label of each version of a
   * course's Course Designation line, numbered from 0 in printed order. The whole line is one
   * version, so a label added or dropped versions every label beside it.
   */
  private fun writeDesignations(
    db: Connection,
    keys: String,
    provenance: String,
    editions: List<EditionFacts<UUID, List<CatalogDesignation>, List<Int?>>>,
  ) {
    val columns =
      "$keys, position INTEGER NOT NULL CHECK (position >= 0), category TEXT NOT NULL, " +
        "value TEXT NOT NULL, " +
        "section_specific INTEGER NOT NULL CHECK (section_specific IN (0, 1)), $provenance"
    db.execute(
      "CREATE TABLE current_course_designation ($columns, PRIMARY KEY (course_id, position)) STRICT",
      "CREATE TABLE course_designation_history ($columns, " +
        "superseded_seq INTEGER NOT NULL REFERENCES source_edition(seq), " +
        "CHECK (superseded_seq > recorded_seq), " +
        "PRIMARY KEY (course_id, period_id, recorded_seq, position)) STRICT",
    )
    val files = HashMap<Int, Long>()
    fun rows(v: Version<UUID, List<CatalogDesignation>, List<Int?>>): List<List<Any?>> {
      val file =
        files.getOrPut(v.printedIn.seq) {
          Editions.fileId(db, v.printedIn, v.printedIn.path + "courses.pdf")
        }
      return v.value.mapIndexed { position, d ->
        listOf(
          v.key.toString(),
          v.periodId,
          position,
          d.category,
          d.value,
          if (d.sectionSpecific) 1 else 0,
        ) + v.location + listOf(v.recordedSeq, file) + listOfNotNull(v.supersededSeq)
      }
    }
    val (current, history) = latestVersions(editions).partition { it.supersededSeq == null }
    val marks = List(10) { "?" }.joinToString(", ")
    db.batch("INSERT INTO current_course_designation VALUES ($marks)", current.flatMap(::rows)) {
      it
    }
    db.batch(
      "INSERT INTO course_designation_history VALUES ($marks, ?)",
      history.flatMap(::rows),
    ) {
      it
    }
  }

  /**
   * The courses of [edition] whose listings are printed by catalog entries that differ in [fact],
   * such as their designation lines or credits, each with those entries' codes. A course page can
   * span several entries, as when once cross-listed courses are now separate ones (ILS 201, a
   * Natural Science, and HIST SCI 201, a Humanities). [CatalogMatcher.matchAll] keeps the entry of
   * the course's main listing, but its labels would be wrong for a student who came through another
   * listing, and the page can't tell which listing that was, so such a course gets none of that
   * fact.
   */
  internal fun disagreeingCourses(
    edition: CatalogEdition,
    matcher: CatalogMatcher,
    fact: (EntryFacts) -> Any?,
  ): Map<UUID, String> {
    val courses = edition.courses.associateBy { it.code }
    return edition.entries
      .mapNotNull { e -> matcher.match(e, edition.year).courseId?.let { it to e.code } }
      .groupBy({ it.first }, { it.second })
      .filterValues { codes ->
        codes
          .map { code ->
            fact(
              EntryFacts(
                edition.designations[code].orEmpty().toSet(),
                courses[code]?.let { it.creditsMin to it.creditsMax },
              )
            )
          }
          .distinct()
          .size > 1
      }
      .mapValues { (_, codes) -> codes.sorted().joinToString(" and ") }
  }

  /** What one catalog entry prints that a cross-listed course's entries must agree on. */
  internal data class EntryFacts(
    val labels: Set<CatalogDesignation>,
    val credits: Pair<Int, Int>?,
  )

  /**
   * One line per course whose current description cites a catalog entry that prints none of the
   * course's listings, such as a course now listed only as MATH 240 citing COMP SCI 240's entry
   * because it was once cross-listed. The page shows the entry's labels and links its page in the
   * catalog, so the entry has to print one of the page's own listings.
   */
  internal fun offPageCitations(
    db: Connection,
    editions: List<CatalogEdition>,
    matcher: CatalogMatcher,
  ): List<String> {
    val printed = editions.flatMap { it.entries }.associate { it.code to it.listings }
    val listings = HashMap<String, MutableSet<Listing>>()
    // Each listing as a person reads it, such as "MATH 240", for the error.
    val names = HashMap<String, MutableList<String>>()
    db.query(
      "SELECT l.course_id, l.subject_code, c.course_number, " +
        "coalesce((SELECT max(abbreviation) FROM subjects s " +
        "WHERE s.subject_code = l.subject_code), l.subject_code) " +
        "FROM course_listings l JOIN courses c USING (course_id) ORDER BY l.position"
    ) {
      val number = it.getString(3).toInt()
      listings.getOrPut(it.getString(1)) { mutableSetOf() }.add(Listing(it.getString(2), number))
      names.getOrPut(it.getString(1)) { mutableListOf() }.add("${it.getString(4)} $number")
    }
    val problems = mutableListOf<String>()
    db.query(
      "SELECT course_id, catalog_code FROM current_course_description ORDER BY catalog_code"
    ) {
      val course = it.getString(1)
      val code = it.getString(2)
      val own = listings[course].orEmpty()
      val cited =
        printed[code].orEmpty().flatMap { l ->
          matcher.subjectCodes(l.abbreviation).orEmpty().map { Listing(it, l.courseNumber) }
        }
      if (cited.none { it in own })
        problems.add("$code cited for the course listed as ${names[course].orEmpty()} ($course)")
    }
    return problems
  }

  /** A requisite tree without its `printed` spellings, which a rewording alone changes. */
  internal fun parsedTree(tree: String?): String? = tree?.replace(PRINTED, "")

  private val PRINTED = Regex(""","printed":"(?:[^"\\]|\\.)*"""")

  /**
   * For each version of a course's requisite, the seq of the first version since which its parsed
   * tree has stayed the same: its own seq when the requirement really changed, an earlier one when
   * only the wording did. Versions are compared to the course's previous version across periods.
   */
  internal fun treeSince(
    versions: List<Version<UUID, List<String?>, List<Int?>>>
  ): (Version<UUID, List<String?>, List<Int?>>) -> List<Any?> {
    val since = java.util.IdentityHashMap<Any, Int>()
    for (chain in versions.groupBy { it.key }.values) {
      var previous: Version<UUID, List<String?>, List<Int?>>? = null
      for (v in chain.sortedBy { it.recordedSeq }) {
        val same = previous != null && parsedTree(previous.value[1]) == parsedTree(v.value[1])
        since[v] = if (same) since.getValue(previous) else v.recordedSeq
        previous = v
      }
    }
    return { v -> listOf(since.getValue(v)) }
  }

  private fun <V : List<Any?>> writeFact(
    db: Connection,
    name: String,
    columns: String,
    width: Int,
    editions: List<EditionFacts<UUID, V, List<Int?>>>,
    derived: (List<Version<UUID, V, List<Int?>>>) -> (Version<UUID, V, List<Int?>>) -> List<Any?> =
      {
        { emptyList() }
      },
  ) {
    db.execute(
      "CREATE TABLE current_$name ($columns, " +
        "FOREIGN KEY (course_id) REFERENCES courses, PRIMARY KEY (course_id)) STRICT",
      "CREATE TABLE ${name}_history ($columns, " +
        "superseded_seq INTEGER NOT NULL REFERENCES source_edition(seq), " +
        "CHECK (superseded_seq > recorded_seq), " +
        "PRIMARY KEY (course_id, period_id, recorded_seq)) STRICT",
    )
    val versions = latestVersions(editions)
    val extra = derived(versions)
    val files = HashMap<Int, Long>()
    val marks = List(width + 6) { "?" }.joinToString(", ")
    fun values(v: Version<UUID, V, List<Int?>>): List<Any?> {
      val file =
        files.getOrPut(v.printedIn.seq) {
          Editions.fileId(db, v.printedIn, v.printedIn.path + "courses.pdf")
        }
      return listOf(v.key.toString(), v.periodId) +
        v.value +
        extra(v) +
        v.location +
        listOf(v.recordedSeq, file)
    }
    db.batch(
      "INSERT INTO current_$name VALUES ($marks)",
      versions.filter { it.supersededSeq == null },
    ) {
      values(it)
    }
    db.batch(
      "INSERT INTO ${name}_history VALUES ($marks, ?)",
      versions.filter { it.supersededSeq != null },
    ) {
      values(it) + it.supersededSeq
    }
  }

  private fun csvLine(vararg fields: String) =
    fields.joinToString(",") {
      if (it.any { c -> c == ',' || c == '"' || c == '\n' }) "\"" + it.replace("\"", "\"\"") + "\""
      else it
    }
}
