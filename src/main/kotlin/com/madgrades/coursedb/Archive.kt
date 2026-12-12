package com.madgrades.coursedb

import com.google.protobuf.TextFormat
import com.madgrades.coursedb.archive.SourceRegistry
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.isRegularFile
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name

/** A source in madgrades-pdf-archive's `sources.textproto`. */
data class SourceEntry(
  val id: String,
  val publisher: String,
  val landingUrl: String,
  val policy: String,
)

/**
 * A row of one of the archive's `manifest/<source>.tsv` files: one edition of a source's data for a
 * period [key], such as `ay:2025-26`. [supersedes] is the edition id it replaces, if any.
 */
data class Edition(
  val seq: Int,
  val editionId: String,
  val sourceId: String,
  val key: String,
  val n: Int,
  val path: String,
  val url: String,
  val fetchedAt: String,
  val publishedOn: String?,
  val sha256: String,
  val supersedes: String?,
  val kind: String,
) {
  /** The last folder of a folder edition's path, such as `2025-26-fall`, or the file's name. */
  val folder: String
    get() = path.trimEnd('/').substringAfterLast('/')
}

/**
 * The editions madgrades-pdf-archive has archived, at the commit [commit] that course-data's
 * `pdf-archive.rev` pins. [assets] maps each file kept outside git, such as a catalog's
 * `catalog/2026-27-spring/courses.pdf`, to its asset in the `archive-assets` release, named by its
 * sha256, as the edition folder's `files.tsv` lists it.
 */
class Archive(
  val sources: List<SourceEntry>,
  val editions: List<Edition>,
  val commit: String,
  val assets: Map<String, String> = emptyMap(),
) {
  val maxSeq: Int
    get() = editions.maxOfOrNull { it.seq } ?: 0

  /**
   * Each key's editions of [sourceId] that follow its chain: the first, then each that supersedes
   * the one before, in seq order. These are the editions a fact's versions come from.
   */
  fun chains(sourceId: String): Map<String, List<Edition>> =
    editions
      .filter { it.sourceId == sourceId }
      .groupBy { it.key }
      .mapValues { (_, keyEditions) ->
        val byId = keyEditions.associateBy { it.editionId }
        val next = keyEditions.filter { it.supersedes != null }.associateBy { it.supersedes }
        generateSequence(keyEditions.firstOrNull { it.n == 1 }) { next[it.editionId] }
          .toList()
          .also { chain -> check(chain.all { byId.containsKey(it.editionId) }) }
      }
      .toSortedMap()

  /** [sourceId]'s editions on no chain, such as an earlier build found after its edition. */
  fun offChain(sourceId: String): List<Edition> {
    val onChain = chains(sourceId).values.flatten().toSet()
    return editions.filter { it.sourceId == sourceId && it !in onChain }
  }

  companion object {
    val EMPTY = Archive(emptyList(), emptyList(), "")

    /** Where the archive keeps its large files, each named by its sha256. */
    const val ASSETS_URL =
      "https://github.com/Madgrades/madgrades-pdf-archive/releases/download/archive-assets/"

    /**
     * Reads the archive's `sources.textproto`, each `manifest/<source>.tsv` and each folder
     * edition's `files.tsv` from [dir], a copy of those files at [commit]. Fields later added to
     * the registry are ignored.
     */
    fun read(dir: Path, commit: String): Archive {
      val registry = SourceRegistry.newBuilder()
      TextFormat.Parser.newBuilder()
        .setAllowUnknownFields(true)
        .build()
        .merge(Files.readString(dir.resolve("sources.textproto")), registry)
      val sources =
        registry.sourceList.map {
          require(it.policy == "series" || it.policy == "latest") {
            "source ${it.id}: policy must be series or latest"
          }
          SourceEntry(it.id, it.publisher, it.landingUrl, it.policy)
        }
      val editions =
        dir
          .resolve("manifest")
          .listDirectoryEntries("*.tsv")
          .sortedBy { it.name }
          .flatMap {
            readManifest(it, it.name.removeSuffix(".tsv"))
          }
      val known = sources.map { it.id }.toSet()
      editions.forEach {
        require(it.sourceId in known) { "${it.editionId}: no source ${it.sourceId}" }
      }
      require(editions.map { it.seq }.toSet().size == editions.size) { "a seq is used twice" }
      val assets =
        editions
          .filter { it.path.endsWith("/") }
          .map { it.path to dir.resolve(it.path).resolve("files.tsv") }
          .filter { (_, files) -> files.isRegularFile() }
          .flatMap { (folder, files) -> readFiles(files, folder) }
          .toMap()
      return Archive(sources, editions.sortedBy { it.seq }, commit, assets)
    }

    /** A `files.tsv`'s files kept as release assets, by their path under [folder]. */
    private fun readFiles(path: Path, folder: String): List<Pair<String, String>> {
      val lines = Files.readAllLines(path).filter { it.isNotEmpty() }
      val header = lines.first().split('\t')
      return lines.drop(1).mapIndexedNotNull { i, line ->
        val fields = line.split('\t')
        require(fields.size == header.size) { "$path:${i + 2}: expected ${header.size} fields" }
        val row = header.zip(fields).toMap()
        val asset = row.getValue("asset")
        require(asset.isEmpty() || asset == row.getValue("sha256") + ".pdf") {
          "$path:${i + 2}: asset $asset isn't named by its sha256"
        }
        asset.ifEmpty { null }?.let { folder + row.getValue("name") to it }
      }
    }

    private fun readManifest(path: Path, sourceId: String): List<Edition> {
      val lines = Files.readAllLines(path).filter { it.isNotEmpty() }
      val header = lines.first().split('\t')
      return lines.drop(1).mapIndexed { i, line ->
        val fields = line.split('\t')
        require(fields.size == header.size) { "$path:${i + 2}: expected ${header.size} fields" }
        val row = header.zip(fields).toMap()
        Edition(
          row.getValue("seq").toInt(),
          row.getValue("edition_id"),
          sourceId,
          row.getValue("key"),
          row.getValue("n").toInt(),
          row.getValue("path"),
          row.getValue("url"),
          row.getValue("fetched_at"),
          row.getValue("published_on").ifEmpty { null },
          row.getValue("sha256"),
          row.getValue("supersedes").ifEmpty { null },
          row.getValue("kind"),
        )
      }
    }
  }
}
