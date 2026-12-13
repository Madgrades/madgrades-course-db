package com.madgrades.coursedb

import com.google.common.truth.Truth.assertThat
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ArchiveTest {
  @TempDir lateinit var dir: Path

  @Test
  fun `reads sources and manifests, and follows each key's chain of editions`() {
    val archive = writeArchive(dir)
    assertThat(archive.sources.map { it.id }).containsExactly("guide-catalog").inOrder()
    assertThat(archive.sources.single().policy).isEqualTo("latest")
    assertThat(archive.editions.map { it.seq }).containsExactly(1, 2, 3, 4).inOrder()
    assertThat(archive.maxSeq).isEqualTo(4)
    val chains = archive.chains("guide-catalog")
    // The June build supersedes nothing, so it is off the chain.
    assertThat(chains.getValue("ay:2017-18").map { it.seq }).containsExactly(1, 2).inOrder()
    assertThat(chains.getValue("ay:2018-19").map { it.seq }).containsExactly(3)
    assertThat(archive.offChain("guide-catalog").map { it.editionId })
      .containsExactly("guide-catalog:ay:2017-18:3")
    assertThat(archive.editions.first().folder).isEqualTo("2017-18-fall")
  }

  @Test
  fun `reads each folder edition's release assets from its files tsv`() {
    val archive = writeArchive(dir)
    assertThat(archive.assets)
      .containsExactly("catalog/2017-18-spring/courses.pdf", "$COURSES_SHA.pdf")
  }

  @Test
  fun `refuses an asset not named by its sha256`() {
    writeArchive(dir)
    val files = dir.resolve("archive/catalog/2017-18-spring/files.tsv")
    Files.writeString(files, Files.readString(files).replace("$COURSES_SHA.pdf", "other.pdf"))
    val error =
      org.junit.jupiter.api.assertThrows<IllegalArgumentException> {
        Archive.read(dir.resolve("archive"), "archc0mmit")
      }
    assertThat(error).hasMessageThat().contains("isn't named by its sha256")
  }

  @Test
  fun `writes the provenance tables`() {
    val archive = writeArchive(dir)
    CourseDataDb(dir.resolve("db.sqlite")).connect().use { db ->
      Editions.write(db, archive, ReleaseInfo("db-2026-12-11-abc1234", "cdc", "sha256:ff"))
      val editions = buildList {
        db.query("SELECT seq, edition_id, supersedes, published_on FROM source_edition") {
          add(listOf(it.getInt(1), it.getString(2), it.getObject(3), it.getString(4)))
        }
      }
      assertThat(editions)
        .containsExactly(
          listOf(1, "guide-catalog:ay:2017-18:1", null, "2017-09-05"),
          listOf(2, "guide-catalog:ay:2017-18:2", 1, null),
          listOf(3, "guide-catalog:ay:2018-19:1", null, null),
          listOf(4, "guide-catalog:ay:2017-18:3", null, null),
        )
        .inOrder()
      db.query(
        "SELECT release_tag, max_seq, archive_commit, course_data_commit FROM release_info"
      ) {
        assertThat(listOf(it.getString(1), it.getInt(2), it.getString(3), it.getString(4)))
          .containsExactly("db-2026-12-11-abc1234", 4, "archc0mmit", "cdc")
          .inOrder()
      }
      assertThat(Editions.fileId(db, archive.editions[1], "catalog/2017-18-spring/courses.pdf"))
        .isEqualTo(Editions.fileId(db, archive.editions[1], "catalog/2017-18-spring/courses.pdf"))
      db.query("SELECT count(*), min(archive_commit) FROM source_file") {
        assertThat(it.getInt(1)).isEqualTo(1)
        assertThat(it.getString(2)).isEqualTo("archc0mmit")
      }
      // The spring catalog's courses.pdf is a release asset; its undergrad.pdf isn't listed.
      Editions.fileId(db, archive.editions[1], "catalog/2017-18-spring/undergrad.pdf")
      val files = buildMap {
        db.query("SELECT path, asset_url FROM source_file") {
          put(it.getString(1), it.getString(2))
        }
      }
      assertThat(files)
        .containsExactly(
          "catalog/2017-18-spring/courses.pdf",
          "https://github.com/Madgrades/madgrades-pdf-archive/releases/download/archive-assets/" +
            "$COURSES_SHA.pdf",
          "catalog/2017-18-spring/undergrad.pdf",
          null,
        )
    }
  }

  companion object {
    private const val COURSES_SHA =
      "1e291db01da04bd7acd3366d1d71d2b03ea67ad45e1cf4d101f85513638e2b5c"

    private const val HEADER =
      "seq\tedition_id\tkey\tn\tpath\turl\tfetched_at\tpublished_on\tsha256\tbytes\t" +
        "text_sha256\tsupersedes\tkind\tnote"

    fun manifestRow(seq: Int, key: String, n: Int, path: String, supersedes: String = "") =
      listOf(
          seq,
          "guide-catalog:$key:$n",
          key,
          n,
          path,
          "https://guide.wisc.edu/pdf/",
          "2026-12-11T17:00:00Z",
          if (seq == 1) "2017-09-05" else "",
          "a".repeat(64),
          "1",
          "b".repeat(64),
          supersedes,
          if (n == 1) "first" else if (supersedes.isEmpty()) "reissue" else "update",
          "",
        )
        .joinToString("\t")

    /**
     * Writes a catalog [folder]'s `files.tsv` under [archive], listing its courses and
     * undergraduate PDFs as release assets fetched from the Guide's dated file names.
     */
    fun writeGuideFiles(archive: Path, folder: String) {
      val name = folder.removePrefix("catalog/").trimEnd('/')
      Files.createDirectories(archive.resolve(folder))
      Files.writeString(
        archive.resolve(folder).resolve("files.tsv"),
        listOf("courses", "undergrad")
          .map { kind ->
            val sha = Integer.toHexString("$name-$kind".hashCode()).padStart(8, '0').repeat(8)
            "$kind.pdf\t1\t$sha\tt\thttps://guide.wisc.edu/pdf/$name-$kind.pdf\t$sha.pdf"
          }
          .joinToString("\n", "name\tbytes\tsha256\ttext_sha256\turl\tasset\n", "\n"),
      )
    }

    /** An archive with three editions on the 2017-18 and 2018-19 chains, and a June build. */
    fun writeArchive(dir: Path): Archive {
      val archive = dir.resolve("archive")
      Files.createDirectories(archive.resolve("manifest"))
      Files.writeString(
        archive.resolve("sources.textproto"),
        """
        source {
          id: "guide-catalog"
          publisher: "Guide"
          landing_url: "https://guide.wisc.edu/courses/"
          terms_note: "Public."
          grain: "academic_year"
          policy: "latest"
          some_later_field: "ignored"
        }
        """
          .trimIndent(),
      )
      Files.writeString(
        archive.resolve("manifest/guide-catalog.tsv"),
        listOf(
            HEADER,
            manifestRow(1, "ay:2017-18", 1, "catalog/2017-18-fall/"),
            manifestRow(
              2,
              "ay:2017-18",
              2,
              "catalog/2017-18-spring/",
              "guide-catalog:ay:2017-18:1",
            ),
            manifestRow(3, "ay:2018-19", 1, "catalog/2018-19-fall/"),
            manifestRow(4, "ay:2017-18", 3, "catalog/2017-18-fall-2017-06-23/"),
          )
          .joinToString("\n", postfix = "\n"),
      )
      // The spring catalog's files: courses.pdf as a release asset, a note kept in git.
      Files.createDirectories(archive.resolve("catalog/2017-18-spring"))
      Files.writeString(
        archive.resolve("catalog/2017-18-spring/files.tsv"),
        listOf(
            "name\tbytes\tsha256\ttext_sha256\turl\tasset",
            "courses.pdf\t10\t$COURSES_SHA\tt\thttps://guide.wisc.edu/pdf/courses.pdf\t" +
              "$COURSES_SHA.pdf",
            "note.txt\t1\tabc\tt\thttps://guide.wisc.edu/note.txt\t",
          )
          .joinToString("\n", postfix = "\n"),
      )
      return Archive.read(archive, "archc0mmit")
    }
  }
}
