package com.madgrades.coursedb

import java.nio.file.Files
import java.nio.file.Path
import java.sql.Connection
import java.text.Normalizer

/**
 * What one Guide edition prints about a program, other than where: its name and kind, its
 * requirement groups, their course items and course ranges, and its CIP code. Two editions that
 * print equal ones print the same program, so it gets no new version.
 */
data class ProgramFacts(
  val program: List<Any?>,
  val groups: List<List<Any?>>,
  val items: List<List<Any?>>,
  val ranges: List<List<Any?>>,
)

/**
 * Where one Guide edition prints a program: its page, and each group's and item's page and column.
 */
data class ProgramPlaces(
  val page: Int?,
  val groups: List<List<Int?>>,
  val items: List<List<Int?>>,
)

/**
 * The Guide's undergraduate programs (majors, options, certificates and minors) with their
 * requirements and CIP codes (on the program's row), from course-data's `program`,
 * `program_requirement_group`, `program_requirement_item`, `program_requirement_range` and
 * `program_cip` tables, at the academic year of the edition that printed them (docs/DATA-HISTORY.md
 * in madgrades.com). They come from the same Guide editions as the catalog, so the policy is the
 * catalog's: the current tables hold the newest year's latest edition, and a program's earlier
 * versions, all its rows together, go to the `_history` tables.
 *
 * A program's key is its name, folded to a slug, with its degree and qualifier for an option (the
 * Guide prints an option's name once for each degree), and `-2`, `-3` for the second and third
 * program of an edition with the same slug, in the order the edition prints them.
 */
object Programs {
  const val SOURCE = CatalogFacts.SOURCE

  private const val KEYS = "program_key TEXT NOT NULL, period_id TEXT NOT NULL REFERENCES period"
  private const val PROVENANCE =
    "recorded_seq INTEGER NOT NULL REFERENCES source_edition(seq), " +
      "source_file_id INTEGER NOT NULL REFERENCES source_file"

  /** Each table's columns between the keys and the provenance, and its primary key's rest. */
  /** Each current table's foreign keys; the history file has no current rows to refer to. */
  private val CURRENT_KEYS =
    mapOf(
      // A parent and its options are written in one statement, so the check waits for the commit.
      "program" to
        "FOREIGN KEY (parent_key) REFERENCES current_program (program_key) " +
          "DEFERRABLE INITIALLY DEFERRED, ",
      "program_requirement_group" to
        "FOREIGN KEY (program_key) REFERENCES current_program (program_key), ",
      "program_requirement_item" to
        "FOREIGN KEY (program_key, group_number) " +
          "REFERENCES current_program_requirement_group (program_key, group_number), ",
      "program_requirement_range" to
        "FOREIGN KEY (program_key, group_number) " +
          "REFERENCES current_program_requirement_group (program_key, group_number), ",
    )

  private val TABLES =
    listOf(
      Triple(
        "program",
        "name TEXT NOT NULL, kind TEXT NOT NULL, degree TEXT, qualifier TEXT, " +
          "parent_key TEXT, option_name TEXT, found INTEGER NOT NULL, " +
          "cdr_edition_id TEXT, cip_code TEXT, major_code TEXT, cip_status TEXT, " +
          "cip_reason TEXT, source_page INTEGER",
        "",
      ),
      Triple(
        "program_requirement_group",
        "group_number INTEGER NOT NULL, section TEXT NOT NULL, label TEXT, " +
          "rule TEXT CHECK (rule IN ('all', 'courses', 'credits')), " +
          "rule_count INTEGER CHECK (CASE WHEN rule IN ('courses', 'credits') " +
          "THEN rule_count > 0 ELSE rule_count IS NULL END), " +
          "credits_min INTEGER, credits_max INTEGER, source_page INTEGER, source_column INTEGER",
        ", group_number",
      ),
      Triple(
        "program_requirement_item",
        "group_number INTEGER NOT NULL, item_number INTEGER NOT NULL, " +
          "alternative INTEGER NOT NULL, " +
          "courses TEXT NOT NULL CHECK (json_valid(courses)), title TEXT, " +
          "credits_min INTEGER, credits_max INTEGER, source_page INTEGER, source_column INTEGER",
        ", group_number, item_number, alternative",
      ),
      Triple(
        "program_requirement_range",
        "group_number INTEGER NOT NULL, range_number INTEGER NOT NULL, subject TEXT NOT NULL, " +
          "from_number INTEGER NOT NULL, to_number INTEGER",
        ", group_number, range_number",
      ),
    )

  /**
   * [text] folded to lowercase letters and digits between hyphens: `Biology, B.S.` is `biology-bs`.
   */
  fun slug(text: String): String =
    Normalizer.normalize(text, Normalizer.Form.NFKD)
      .replace(Regex("\\p{M}"), "")
      .lowercase()
      .replace(".", "")
      .replace(Regex("[^a-z0-9]+"), "-")
      .trim('-')

  /**
   * One edition's programs by key, from [tables], or null when the edition printed none. A course
   * row whose codes [check] finds no real course for is served as text, its codes and title as read
   * joined, with no courses, and [flagged] gets the text and the reason. A row with real codes and
   * a title [check] finds wrong keeps its courses and loses the title, and [untitled] gets its
   * codes and the reason.
   */
  fun read(
    tables: Path,
    edition: Edition,
    check: ProgramItemCheck? = null,
    flagged: MutableMap<String, String> = HashMap(),
    untitled: MutableMap<String, String> = HashMap(),
  ): Map<String, Pair<ProgramFacts, ProgramPlaces>>? {
    val name = CatalogFacts.fileName(edition)
    fun table(table: String): List<Map<String, String>>? {
      val file = tables.resolve(table).resolve("$name.csv")
      if (!Files.exists(file)) return null
      return readCsv(file).onEach {
        require(it.getValue("edition_id") == edition.editionId) {
          "$file: a row of ${it.getValue("edition_id")}, not ${edition.editionId}"
        }
      }
    }
    val programs = table("program") ?: return null
    fun byProgram(table: String) =
      (table(table) ?: error("${edition.editionId}: no $table/$name.csv")).groupBy {
        it.getValue("program")
      }
    val groups = byProgram("program_requirement_group")
    val items = byProgram("program_requirement_item")
    val ranges = byProgram("program_requirement_range")
    val cips = byProgram("program_cip")

    val keys = HashMap<String, String>()
    val seen = HashMap<String, Int>()
    val majors = mutableListOf<Map<String, String>>()
    val result = LinkedHashMap<String, Pair<ProgramFacts, ProgramPlaces>>()
    for (p in programs) {
      val number = p.getValue("program")
      val kind = p.getValue("kind")
      val base =
        if (kind == "option")
          slug("${p.getValue("name")} ${p.getValue("degree")} ${p.getValue("qualifier")}")
        else slug(p.getValue("name"))
      val n = seen.merge(base, 1, Int::plus)!!
      val key = if (n == 1) base else "$base-$n"
      keys[number] = key
      val parent =
        p.getValue("parent")
          .ifEmpty { null }
          ?.let { name ->
            majors
              .lastOrNull {
                it.getValue("name").startsWith("$name, ") &&
                  it.getValue("degree") == p.getValue("degree") &&
                  it.getValue("qualifier") == p.getValue("qualifier")
              }
              ?.let { keys.getValue(it.getValue("program")) }
          }
      if (kind == "major") majors += p
      val cip = cips[number]?.single()
      val programGroups = groups[number].orEmpty()
      val programItems = items[number].orEmpty()
      val facts =
        ProgramFacts(
          listOf(
            p.getValue("name"),
            kind,
            p.getValue("degree").ifEmpty { null },
            p.getValue("qualifier").ifEmpty { null },
            parent,
            p.getValue("option").ifEmpty { null },
            if (p.getValue("found") == "true") 1 else 0,
            cip?.getValue("cdr_edition_id")?.ifEmpty { null },
            cip?.getValue("cip_code")?.ifEmpty { null },
            cip?.getValue("major_code")?.ifEmpty { null },
            cip?.getValue("status")?.ifEmpty { null },
            cip?.getValue("reason")?.ifEmpty { null },
          ),
          programGroups.map {
            listOf(
              it.getValue("group").toInt(),
              it.getValue("section"),
              it.getValue("label").ifEmpty { null },
              it.getValue("rule").ifEmpty { null },
              it.getValue("rule_count").toIntOrNull(),
              it.getValue("credits_min").toIntOrNull(),
              it.getValue("credits_max").toIntOrNull(),
            )
          },
          programItems.map {
            val codes = courses(it.getValue("courses"))
            val title = it.getValue("title").ifEmpty { null }
            val joined = codes.joinToString(" & ")
            val text = "$joined ${title.orEmpty()}".trim()
            val plain = check?.codes(codes)?.also { reason -> flagged[text] = reason } != null
            // By the row's place, as the current table has it; a later edition's row there
            // replaces an earlier one's.
            val place =
              "$key group ${it.getValue("group")} item ${it.getValue("item")}." +
                it.getValue("alternative")
            val why = if (plain) null else check?.title(codes, title)
            if (why != null) untitled[place] = "$joined, \"$title\": $why"
            else untitled.remove(place)
            val dropTitle = why != null
            listOf(
              it.getValue("group").toInt(),
              it.getValue("item").toInt(),
              it.getValue("alternative").toInt(),
              jsonArray(if (plain) emptyList() else codes),
              if (plain) text else if (dropTitle) null else title,
              it.getValue("credits_min").toIntOrNull(),
              it.getValue("credits_max").toIntOrNull(),
            )
          },
          ranges[number].orEmpty().mapIndexed { i, it ->
            listOf(
              it.getValue("group").toInt(),
              i + 1,
              it.getValue("subject"),
              it.getValue("from").toInt(),
              it.getValue("to").toIntOrNull(),
            )
          },
        )
      val places =
        ProgramPlaces(
          p.getValue("page").toIntOrNull(),
          programGroups.map {
            listOf(it.getValue("page").toIntOrNull(), it.getValue("column").toIntOrNull())
          },
          programItems.map {
            listOf(it.getValue("page").toIntOrNull(), it.getValue("column").toIntOrNull())
          },
        )
      result[key] = facts to places
    }
    return result
  }

  /**
   * Writes the current and `_history` tables of [archive]'s programs from [tables], or empty ones
   * without [tables], so every build has the same schema. A course row whose codes [check] finds no
   * real course for is served as text, and the build fails when more than [maxPercent] of the
   * current rows are; see [read]. Returns the report's lines.
   */
  fun write(
    db: Connection,
    tables: Path?,
    archive: Archive,
    check: ProgramItemCheck,
    maxPercent: Double = ProgramItemCheck.MAX_FLAGGED_PERCENT,
  ): String {
    for ((name, columns, key) in TABLES) {
      val all = "$KEYS, $columns, $PROVENANCE"
      db.execute(
        "CREATE TABLE current_$name ($all, ${CURRENT_KEYS.getValue(name)}" +
          "PRIMARY KEY (program_key$key)) STRICT",
        "CREATE TABLE ${name}_history ($all, " +
          "superseded_seq INTEGER NOT NULL REFERENCES source_edition(seq), " +
          "CHECK (superseded_seq > recorded_seq), " +
          "PRIMARY KEY (program_key$key, period_id, recorded_seq)) STRICT",
      )
    }
    if (tables == null) return ""
    val report = StringBuilder()
    val editions = mutableListOf<EditionFacts<String, ProgramFacts, ProgramPlaces>>()
    val flagged = HashMap<String, String>()
    val untitled = HashMap<String, String>()
    for (edition in archive.chains(SOURCE).values.flatten()) {
      val programs = read(tables, edition, check, flagged, untitled)
      if (programs == null) {
        report.append("${edition.editionId}: no programs\n")
        continue
      }
      editions += EditionFacts(edition, programs)
      val found = programs.values.count { it.first.program[6] == 1 }
      report.append(
        "${edition.editionId}: ${programs.size} programs, ${found} found in the text " +
          "(${"%.1f".format(100.0 * found / programs.size.coerceAtLeast(1))}%)\n"
      )
    }
    val files = HashMap<Int, Long>()
    val rows = TABLES.associate { it.first to mutableListOf<List<Any?>>() }
    val history = TABLES.associate { it.first to mutableListOf<List<Any?>>() }
    for (v in latestVersions(editions)) {
      val file =
        files.getOrPut(v.printedIn.seq) {
          Editions.fileId(db, v.printedIn, v.printedIn.path + "undergrad.pdf")
        }
      val head = listOf(v.key, v.periodId)
      val tail = listOf(v.recordedSeq, file) + listOfNotNull(v.supersededSeq)
      val target = if (v.supersededSeq == null) rows else history
      target.getValue("program") += head + v.value.program + v.location.page + tail
      v.value.groups.zip(v.location.groups).forEach { (g, at) ->
        target.getValue("program_requirement_group") += head + g + at + tail
      }
      v.value.items.zip(v.location.items).forEach { (i, at) ->
        target.getValue("program_requirement_item") += head + i + at + tail
      }
      v.value.ranges.forEach { target.getValue("program_requirement_range") += head + it + tail }
    }
    for ((target, prefix) in listOf(rows to "current_", history to "")) {
      for ((name, list) in target) {
        if (list.isEmpty()) continue
        val table = if (prefix.isEmpty()) "${name}_history" else "current_$name"
        val marks = List(list.first().size) { "?" }.joinToString(", ")
        db.batch("INSERT INTO $table VALUES ($marks)", list) { it }
      }
    }
    return report.toString() + checkFlagged(db, flagged, untitled, maxPercent)
  }

  /**
   * Lists the current course rows served as text, with why, and those that lost their title, and
   * fails when more than [maxPercent] of the current rows are served as text.
   */
  private fun checkFlagged(
    db: Connection,
    reasons: Map<String, String>,
    untitled: Map<String, String>,
    maxPercent: Double,
  ): String {
    val plain = mutableListOf<String>()
    val dropped = mutableListOf<String>()
    var total = 0
    db.query(
      "SELECT program_key, group_number, item_number, alternative, courses, title " +
        "FROM current_program_requirement_item " +
        "ORDER BY program_key, group_number, item_number, alternative"
    ) {
      total++
      val place = "${it.getString(1)} group ${it.getInt(2)} item ${it.getInt(3)}.${it.getInt(4)}"
      val title = it.getString(6)
      val reason = title?.let { text -> reasons[text] }
      if (it.getString(5) == "[]" && reason != null) plain += "  $place: $title ($reason)\n"
      else if (title == null) untitled[place]?.let { why -> dropped += "  $place: $why\n" }
    }
    if (total == 0) return ""
    val percent = 100.0 * plain.size / total
    val report =
      "Program course rows naming no real course, served as text: ${plain.size} of $total " +
        "(${"%.2f".format(percent)}%, limit $maxPercent%)\n" +
        plain.joinToString("") +
        "Program course rows whose title was dropped for the catalog's: ${dropped.size}\n" +
        dropped.joinToString("")
    check(percent <= maxPercent) {
      "${plain.size} of $total program course rows name no real course, more than " +
        "$maxPercent% (ProgramItemCheck.MAX_FLAGGED_PERCENT):\n$report"
    }
    return report
  }

  /**
   * A row's codes, which course-data joins with " & ". A subject can hold that joiner itself, as `M
   * M & I/MICROBIO 528` does, so a piece that doesn't end in its number runs on into the next.
   */
  internal fun courses(cell: String): List<String> =
    cell.split(" & ").fold(mutableListOf()) { codes, piece ->
      val last = codes.lastOrNull()
      if (last != null && !last.last().isDigit()) codes[codes.size - 1] = "$last & $piece"
      else if (piece.isNotEmpty()) codes += piece
      codes
    }

  private fun jsonArray(values: List<String>) =
    values.joinToString(",", "[", "]") {
      "\"" + it.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
    }
}
