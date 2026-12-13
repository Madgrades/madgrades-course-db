package com.madgrades.coursedb

import java.sql.Connection
import java.time.Instant
import java.time.temporal.ChronoUnit

/** What a release was built from, besides the archive: the `release_info` row's other fields. */
data class ReleaseInfo(
  val tag: String = "",
  val courseDataCommit: String = "",
  val extractorDigest: String = "",
)

/**
 * The provenance tables of docs/DATA-HISTORY.md in madgrades.com: `source`, `source_edition`,
 * `source_file` and `release_info`, served with the current facts so each can cite its edition.
 */
object Editions {
  /** Bumped when the provenance or fact tables change shape. */
  const val SCHEMA_VERSION = 2

  fun write(db: Connection, archive: Archive, release: ReleaseInfo) {
    db.execute(
      "CREATE TABLE source (source_id TEXT PRIMARY KEY, publisher TEXT NOT NULL, " +
        "policy TEXT NOT NULL CHECK (policy IN ('series', 'latest')), " +
        "landing_url TEXT NOT NULL) STRICT",
      "CREATE TABLE source_edition (seq INTEGER PRIMARY KEY, edition_id TEXT NOT NULL UNIQUE, " +
        "source_id TEXT NOT NULL REFERENCES source, key TEXT NOT NULL, " +
        "n INTEGER NOT NULL CHECK (n >= 1), url TEXT NOT NULL, fetched_at TEXT NOT NULL, " +
        "published_on TEXT, sha256 TEXT NOT NULL, " +
        "supersedes INTEGER REFERENCES source_edition(seq), UNIQUE (source_id, key, n)) STRICT",
      // asset_url: the file's copy in the archive's archive-assets release when it is kept there
      // rather than in git, as a catalog PDF is; NULL for a file in git at archive_commit.
      "CREATE TABLE source_file (source_file_id INTEGER PRIMARY KEY, " +
        "seq INTEGER NOT NULL REFERENCES source_edition, path TEXT NOT NULL, " +
        "archive_commit TEXT NOT NULL, asset_url TEXT, UNIQUE (seq, path)) STRICT",
      "CREATE TEMP TABLE archive_asset (path TEXT PRIMARY KEY, asset_url TEXT NOT NULL)",
      "CREATE TABLE release_info (release_tag TEXT NOT NULL, built_at TEXT NOT NULL, " +
        "max_seq INTEGER NOT NULL, archive_commit TEXT NOT NULL, " +
        "course_data_commit TEXT NOT NULL, extractor_digest TEXT NOT NULL, " +
        "schema_version INTEGER NOT NULL) STRICT",
    )
    db.batch("INSERT INTO archive_asset VALUES (?, ?)", archive.assets.entries.toList()) {
      listOf(it.key, Archive.ASSETS_URL + it.value)
    }
    db.batch("INSERT INTO source VALUES (?, ?, ?, ?)", archive.sources) {
      listOf(it.id, it.publisher, it.policy, it.landingUrl)
    }
    val seqs = archive.editions.associate { it.editionId to it.seq }
    db.batch(
      "INSERT INTO source_edition VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
      archive.editions,
    ) {
      listOf(
        it.seq,
        it.editionId,
        it.sourceId,
        it.key,
        it.n,
        it.url,
        it.fetchedAt,
        it.publishedOn,
        it.sha256,
        it.supersedes?.let { id -> seqs.getValue(id) },
      )
    }
    db.batch("INSERT INTO release_info VALUES (?, ?, ?, ?, ?, ?, ?)", listOf(release)) {
      listOf(
        it.tag,
        Instant.now().truncatedTo(ChronoUnit.SECONDS).toString(),
        archive.maxSeq,
        archive.commit,
        it.courseDataCommit,
        it.extractorDigest,
        SCHEMA_VERSION,
      )
    }
  }

  /**
   * Checks that every Guide PDF a fact cites has its archived copy as a release asset, which its
   * edition folder's `files.tsv` lists, for the API and the site to link. Guide PDFs are too big
   * for git, so a NULL `asset_url`, fine for a file in git, means `files.tsv` was missing or left
   * the file out. The Guide's own `https://guide.wisc.edu/pdf/courses.pdf` and `undergrad.pdf` are
   * gone, so a link made from the edition's folder URL and the file's name is a 404. Returns the
   * report's line.
   */
  fun checkGuideFiles(db: Connection): String {
    val wrong = mutableListOf<String>()
    var cited = 0
    db.query(
      "SELECT f.path, f.asset_url FROM source_file AS f " +
        "INNER JOIN source_edition AS e USING (seq) " +
        "WHERE e.source_id = '${CatalogFacts.SOURCE}' AND f.path LIKE '%.pdf' ORDER BY f.path"
    ) {
      cited++
      val path = it.getString(1)
      val asset = it.getString(2)
      if (asset == null) wrong += "$path: no archived copy; is its folder's files.tsv there?"
    }
    check(wrong.isEmpty()) {
      "Guide PDFs cited without an archived copy:\n${wrong.joinToString("\n")}"
    }
    return if (cited == 0) "" else "Guide PDFs cited, each with its archived copy: $cited\n"
  }

  /** The `source_file` row for [path] in [edition], added the first time a fact cites it. */
  fun fileId(db: Connection, edition: Edition, path: String): Long {
    db
      .prepareStatement(
        "INSERT OR IGNORE INTO source_file (seq, path, archive_commit, asset_url) " +
          "SELECT ?, ?, archive_commit, " +
          "(SELECT asset_url FROM temp.archive_asset WHERE path = ?) FROM release_info"
      )
      .use {
        it.setInt(1, edition.seq)
        it.setString(2, path)
        it.setString(3, path)
        it.executeUpdate()
      }
    return db
      .prepareStatement("SELECT source_file_id FROM source_file WHERE seq = ? AND path = ?")
      .use {
        it.setInt(1, edition.seq)
        it.setString(2, path)
        it.executeQuery().use { r ->
          r.next()
          r.getLong(1)
        }
      }
  }
}
