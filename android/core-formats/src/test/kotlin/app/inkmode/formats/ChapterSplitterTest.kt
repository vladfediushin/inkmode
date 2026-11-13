package app.inkmode.formats

import app.inkmode.model.Block
import kotlin.test.Test
import kotlin.test.assertEquals

class ChapterSplitterTest {

    private fun text(chars: Int) = Block.Paragraph("x".repeat(chars))

    @Test
    fun `a document with several chapters is cut at their headings`() {
        val blocks = listOf(
            Block.Heading("Chapter 1", 2), text(3_000),
            Block.Heading("Chapter 2", 2), text(3_000),
        )
        assertEquals(listOf(0..1, 2..3), ChapterSplitter.split(blocks))
    }

    @Test
    fun `headings right after each other stay together`() {
        val blocks = listOf(Block.Heading("Book One", 1), Block.Heading("Chapter 1", 2), text(3_000))
        assertEquals(listOf(0..2), ChapterSplitter.split(blocks))
    }

    @Test
    fun `long text without headings is cut by size`() {
        val blocks = List(5) { text(30_000) }
        assertEquals(listOf(0..0, 1..1, 2..2, 3..3, 4..4), ChapterSplitter.split(blocks))
    }

    @Test
    fun `small subheadings do not cut`() {
        val blocks = listOf(text(3_000), Block.Heading("Section", 3), text(100))
        assertEquals(listOf(0..2), ChapterSplitter.split(blocks))
    }

    @Test
    fun `a forced cut goes before a section start in the second half`() {
        val blocks = listOf(text(20_000), Block.Paragraph("11"), text(20_000), Block.Paragraph("12"), text(20_000), text(20_000))
        // "11" comes too early (under half), "12" after 40 000 characters is taken.
        assertEquals(listOf(0..2, 3..5), ChapterSplitter.split(blocks))
    }

    @Test
    fun `short ordinary paragraphs are not section starts`() {
        val blocks = listOf(text(30_000), Block.Paragraph("—Sí."), text(30_000))
        assertEquals(listOf(0..1, 2..2), ChapterSplitter.split(blocks))
    }
}
