package com.madgrades.coursedb

import com.google.common.truth.Truth.assertThat
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir

class CodeLedgerTest {
  @Test
  fun `appends rows, writing the header first, and reads them back`(@TempDir dir: Path) {
    val file = dir.resolve("courses.csv")
    val rows = listOf(CodeRow(1, "a", "abcd"), CodeRow(2, "b", "bcde"))

    CodeLedger.append(file, rows.take(1))
    CodeLedger.append(file, rows.drop(1))

    assertThat(Files.readString(file)).isEqualTo("number,id,code\n1,a,abcd\n2,b,bcde\n")
    assertThat(CodeLedger.read(file)).isEqualTo(rows)
  }

  @Test
  fun `rejects a missing header or a short row`(@TempDir dir: Path) {
    val file = dir.resolve("courses.csv")
    Files.writeString(file, "1,a,abcd\n")
    assertThrows<IllegalArgumentException> { CodeLedger.read(file) }

    Files.writeString(file, "number,id,code\n1,a\n")
    assertThrows<IllegalArgumentException> { CodeLedger.read(file) }
  }

  /** The committed ledgers resolve as the build reads them: numbered in order, codes matching. */
  @Test
  fun `the committed ledgers' codes are their numbers'`() {
    for (path in listOf(Path.of("codes/courses.csv"), Path.of("codes/instructors.csv"))) {
      CodeLedger.read(path).forEachIndexed { i, row ->
        assertThat(row.number).isEqualTo(i + 1)
        assertThat(row.code).isEqualTo(SHORT_CODES.encode(row.number))
      }
    }
  }
}
