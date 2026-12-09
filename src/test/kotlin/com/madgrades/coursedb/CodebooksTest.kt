package com.madgrades.coursedb

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class CodebooksTest {
  private fun row(number: Int, id: String) = CodeRow(number, id, SHORT_CODES.encode(number))

  @Test
  fun `assigns the next numbers to IDs without a code, in order`() {
    val rows = listOf(row(1, "a"))

    assertThat(Codebooks.assign(rows, listOf("c", "a", "b"), emptyMap(), SHORT_CODES))
      .containsExactly(row(2, "c"), row(3, "b"))
      .inOrder()
  }

  @Test
  fun `an ID whose legacy ID has a code needs none`() {
    val rows = listOf(row(1, "old"))

    assertThat(Codebooks.assign(rows, listOf("new"), mapOf("old" to "new"), SHORT_CODES)).isEmpty()
  }

  @Test
  fun `resolves codes, a retired one to the ID that replaced it`() {
    val rows = listOf(row(1, "old"), row(2, "b"), row(3, "new"))
    val book = Codebooks.resolve(rows, setOf("b", "new"), mapOf("old" to "new"), SHORT_CODES)

    assertThat(book.targets)
      .containsExactly(rows[0].code, "new", rows[1].code, "b", rows[2].code, "new")
    // An ID's own code comes before its legacy ID's, even with a higher number.
    assertThat(book.canonical).containsExactly("b", rows[1].code, "new", rows[2].code)
  }

  @Test
  fun `an ID without its own code takes its legacy IDs' lowest`() {
    val rows = listOf(row(1, "old1"), row(2, "old2"))
    val book =
      Codebooks.resolve(rows, setOf("new"), mapOf("old1" to "new", "old2" to "new"), SHORT_CODES)

    assertThat(book.canonical).containsExactly("new", rows[0].code)
  }

  @Test
  fun `fails when a current ID has no code`() {
    val e =
      assertThrows<MissingCodes> {
        Codebooks.resolve(listOf(row(1, "a")), setOf("a", "b"), emptyMap(), SHORT_CODES)
      }

    assertThat(e).hasMessageThat().contains("Run assign-codes")
  }

  @Test
  fun `fails when a code's ID went away`() {
    val e =
      assertThrows<IllegalStateException> {
        Codebooks.resolve(listOf(row(1, "a"), row(2, "b")), setOf("b"), emptyMap(), SHORT_CODES)
      }

    assertThat(e).hasMessageThat().contains("Codes never go away")
  }

  @Test
  fun `a subset leaves out the codes of IDs it doesn't have`() {
    val rows = listOf(row(1, "a"), row(2, "old"), row(3, "c"))
    val book =
      Codebooks.resolve(rows, setOf("b", "c"), mapOf("old" to "b"), SHORT_CODES, subset = true)

    assertThat(book.rows).containsExactly(rows[1], rows[2]).inOrder()
    assertThat(book.targets).containsExactly(rows[1].code, "b", rows[2].code, "c")
    assertThat(book.canonical).containsExactly("b", rows[1].code, "c", rows[2].code)
  }

  @Test
  fun `fails when a code isn't its number's`() {
    val rows = listOf(CodeRow(1, "a", SHORT_CODES.encode(2)))

    assertThrows<IllegalStateException> {
      Codebooks.resolve(rows, setOf("a"), emptyMap(), SHORT_CODES)
    }
  }

  @Test
  fun `fails when numbers skip or repeat, or an ID has two codes`() {
    for (rows in
      listOf(
        listOf(row(2, "a")),
        listOf(row(1, "a"), row(1, "b")),
        listOf(row(1, "a"), row(2, "a")),
      )) {
      assertThrows<IllegalStateException> {
        Codebooks.resolve(rows, setOf("a", "b"), emptyMap(), SHORT_CODES)
      }
    }
  }

  @Test
  fun `a published row that changed or went away is changed`() {
    val published = listOf(row(1, "a"), row(2, "b"), row(3, "c"))
    val rows = listOf(row(1, "a"), row(2, "x"), row(4, "d"))

    assertThat(Codebooks.changed(published, rows)).containsExactly(published[1], published[2])
    assertThat(Codebooks.changed(published, published + row(4, "d"))).isEmpty()
  }
}
