package app.inkmode.formats

import app.inkmode.model.Block
import app.inkmode.model.ParagraphKind
import app.inkmode.model.Position
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class TxtParserTest {

    @Test
    fun `hard-wrapped text joins lines into paragraphs and finds chapters`() {
        val text = """
            |*** START OF THE PROJECT GUTENBERG EBOOK TEST ***
            |
            |CHAPTER I.
            |
            |It is a truth universally acknowledged, that a single man in
            |possession of a good fortune, must be in want of a wife.
            |
            |However little known the feelings or views of such a man may be
            |on his first entering a neighbourhood, this truth is so well fixed.
            |
            |CHAPTER II.
            |
            |Mr. Bennet was among the earliest of those who waited on
            |Mr. Bingley. He had always intended to visit him.
            |
            |*** END OF THE PROJECT GUTENBERG EBOOK TEST ***
            |License text that is not part of the book.
        """.trimMargin()

        val book = TxtParser.parse(text, "Test")

        assertEquals(2, book.chapters.size)
        assertEquals("CHAPTER I.", book.chapters[0].title)
        val first = book.chapters[0].blocks
        assertIs<Block.Heading>(first[0])
        assertEquals(
            "It is a truth universally acknowledged, that a single man in possession of a good fortune, must be in want of a wife.",
            (first[1] as Block.Paragraph).text,
        )
        assertEquals(listOf(Position(0, 0, 0), Position(1, 0, 0)), book.toc.map { it.position })
        assertFalse(book.chapters.flatMap { it.blocks }.any { it is Block.Paragraph && "License" in it.text })
    }

    @Test
    fun `one paragraph per line stays one paragraph per line`() {
        val line = "Это длинный абзац, записанный одной строкой, как обычно бывает в книгах из старых русских библиотек и архивов."
        val text = (1..6).joinToString("\n") { "$line $it" }
        val book = TxtParser.parse(text, "Тест")
        assertEquals(6, book.chapters.single().blocks.size)
    }

    @Test
    fun `russian chapter words are recognised`() {
        assertTrue(TxtParser.isChapterHeading("Глава 1"))
        assertTrue(TxtParser.isChapterHeading("ГЛАВА ПЕРВАЯ"))
        assertTrue(TxtParser.isChapterHeading("Пролог"))
        assertTrue(TxtParser.isChapterHeading("XIV"))
        assertFalse(TxtParser.isChapterHeading("Главная мысль этой книги проста."))
        assertFalse(TxtParser.isChapterHeading("Part of the problem was that nobody listened."))
    }

    @Test
    fun `text without headings becomes one titleless chapter split into parts`() {
        val paragraph = "word ".repeat(200).trim()
        val text = (1..400).joinToString("\n") { paragraph }
        val book = TxtParser.parse(text, "Long")
        assertTrue(book.chapters.size > 1)
        assertTrue(book.chapters.all { it.length <= ChapterSplitter.MAX_CHARS })
        assertTrue(book.toc.isEmpty())
    }

    @Test
    fun `a text on one line is cut into short paragraphs and chapters`() {
        val book = TxtParser.parse("word ".repeat(400_000), "One line")
        val paragraphs = book.chapters.flatMap { it.blocks }.filterIsInstance<Block.Paragraph>()
        assertTrue(paragraphs.all { it.length <= ParagraphSplitter.MAX_CHARS })
        assertTrue(book.chapters.size > 1)
        assertEquals(ParagraphKind.NORMAL, paragraphs[0].kind)
        assertTrue(paragraphs.drop(1).all { it.kind == ParagraphKind.CONTINUATION })
    }

    @Test
    fun `any line ending separates lines`() {
        val book = TxtParser.parse("One.\r\nTwo.\rThree.\nFour.", "E")
        assertEquals(listOf("One.", "Two.", "Three.", "Four."), book.chapters.single().blocks.map { (it as Block.Paragraph).text })
    }

    @Test
    fun `a text file too large for a book is refused before it is read`() {
        val huge = File.createTempFile("huge", ".txt").apply {
            deleteOnExit()
            val line = "Not a book, but a log line that goes on.\n".toByteArray()
            outputStream().buffered().use { out -> repeat((51 * 1024 * 1024) / line.size + 1) { out.write(line) } }
        }
        try {
            assertFailsWith<UnsupportedFormatException> { BookParser.parse(huge) }
        } finally {
            huge.delete()
        }
    }

    @Test
    fun `hyphen rules stay separators and dialogue gets dashes`() {
        val blocks = TxtParser.parse("-- Здравствуй.\n---\nOne.", "S").chapters.single().blocks
        assertEquals("— Здравствуй.", (blocks[0] as Block.Paragraph).text)
        assertEquals(Block.Separator, blocks[1])
    }

    @Test
    fun `star lines become separators`() {
        val book = TxtParser.parse("One.\n* * *\nTwo.", "S")
        assertEquals(Block.Separator, book.chapters.single().blocks[1])
    }
}
