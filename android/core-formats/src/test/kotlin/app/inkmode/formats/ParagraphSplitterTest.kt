package app.inkmode.formats

import app.inkmode.model.Block
import app.inkmode.model.ParagraphKind
import app.inkmode.model.Span
import app.inkmode.model.SpanStyle
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ParagraphSplitterTest {

    @Test
    fun `a short paragraph stays whole`() {
        val spans = listOf(Span(0, 3, SpanStyle.BOLD))
        assertEquals(listOf(Block.Paragraph("One two", spans, ParagraphKind.QUOTE)), ParagraphSplitter.split("One two", spans, ParagraphKind.QUOTE))
    }

    @Test
    fun `cuts prefer line breaks, then sentence ends, then spaces`() {
        assertEquals(listOf("aaaa bbbb", "cc dd"), parts("aaaa bbbb\ncc dd", 10))
        assertEquals(listOf("Aaa. Bbb!", "Cc dd ee"), parts("Aaa. Bbb! Cc dd ee", 12))
        assertEquals(listOf("«Aa bb?»", "Cc dd ee"), parts("«Aa bb?» Cc dd ee", 12))
        assertEquals(listOf("aaa bbb ccc", "ddd"), parts("aaa bbb ccc ddd", 12))
        // No space at all: a hard cut, never inside a surrogate pair.
        assertEquals(listOf("xxxxxxxxx", "😀yy"), parts("xxxxxxxxx😀yy", 10))
    }

    @Test
    fun `every part is short and no text is lost`() {
        val text = "word ".repeat(400_000).trim()
        val blocks = ParagraphSplitter.split(text, emptyList(), ParagraphKind.NORMAL)
        assertTrue(blocks.all { it.text.length <= ParagraphSplitter.MAX_CHARS })
        assertTrue(blocks.size in 250..600)
        assertEquals(text, blocks.joinToString(" ") { it.text })
    }

    @Test
    fun `spans follow the text into its parts`() {
        val text = "aaaa bbbb cccc dddd"
        val blocks = ParagraphSplitter.split(text, listOf(Span(2, 12, SpanStyle.ITALIC), Span(15, 19, SpanStyle.BOLD)), ParagraphKind.NORMAL, 10)
        assertEquals(listOf("aaaa bbbb", "cccc dddd"), blocks.map { it.text })
        assertEquals(listOf(Span(2, 9, SpanStyle.ITALIC)), blocks[0].spans)
        assertEquals(listOf(Span(0, 2, SpanStyle.ITALIC), Span(5, 9, SpanStyle.BOLD)), blocks[1].spans)
    }

    @Test
    fun `only the first part of a paragraph is indented, and a stanza gap is not repeated`() {
        fun kinds(kind: ParagraphKind) = ParagraphSplitter.split("aaaa bbbb cccc", emptyList(), kind, 10).map { it.kind }
        assertEquals(listOf(ParagraphKind.NORMAL, ParagraphKind.CONTINUATION), kinds(ParagraphKind.NORMAL))
        assertEquals(listOf(ParagraphKind.POEM_STANZA, ParagraphKind.POEM), kinds(ParagraphKind.POEM_STANZA))
        assertEquals(listOf(ParagraphKind.QUOTE, ParagraphKind.QUOTE), kinds(ParagraphKind.QUOTE))
    }

    private fun parts(text: String, max: Int) = ParagraphSplitter.parts(text, max).map { text.substring(it) }
}
