package app.inkmode.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class BookTest {

    private val book = Book(
        meta = BookMeta("Test"),
        chapters = listOf(
            Chapter("One", listOf(Block.Heading("One"), Block.Paragraph("abcdef"))),
            Chapter("Two", listOf(Block.Separator, Block.Paragraph("0123456789"))),
        ),
        toc = emptyList(),
    )

    @Test
    fun `char index counts whole chapters and blocks before the position`() {
        assertEquals(0, book.charIndexOf(Position.START))
        assertEquals(3 + 2, book.charIndexOf(Position(0, 1, 2)))
        assertEquals(9 + 1 + 4, book.charIndexOf(Position(1, 1, 4)))
        assertEquals(20, book.length)
    }

    @Test
    fun `a character index leads back to its position`() {
        for (position in listOf(Position.START, Position(0, 1, 2), Position(1, 0, 0), Position(1, 1, 4), Position(1, 1, 9))) {
            assertEquals(position, book.positionAt(book.charIndexOf(position)))
        }
        assertEquals(Position(1, 1, 9), book.positionAt(book.length), "the end clamps to the last character")
        assertEquals(Position.START, book.positionAt(-5))
    }

    @Test
    fun `empty chapters are skipped on the way back from a character index`() {
        val withEmpty = Book(
            BookMeta("Test"),
            listOf(Chapter("A", listOf(Block.Paragraph("abc"))), Chapter("Empty", emptyList()), Chapter("B", listOf(Block.Paragraph("xyz")))),
            emptyList(),
        )
        assertEquals(Position(2, 0, 0), withEmpty.positionAt(3))
    }

    @Test
    fun `search ignores case and ё, and frames each hit in whole words`() {
        val book = Book(
            BookMeta("Test"),
            listOf(
                Chapter("A", listOf(Block.Heading("Ёлка"), Block.Paragraph("Под елкой лежал снег, и елка стояла долго в углу комнаты, пока не пришла весна"))),
                Chapter("B", listOf(Block.Image("x"), Block.Paragraph("ЕЛКА"))),
            ),
            emptyList(),
        )
        val hits = book.search("ёлк")
        assertEquals(listOf(Position(0, 0, 0), Position(0, 1, 4), Position(0, 1, 24), Position(1, 1, 0)), hits.map { it.position })
        val second = hits[1]
        assertEquals("елк", second.snippet.substring(second.start, second.end))
        assertEquals("Под елкой лежал снег, и елка стояла долго в…", second.snippet)
        assertEquals(2, book.search("елк", limit = 2).size)
        assertEquals(emptyList(), book.search("  "))
    }

    @Test
    fun `progress is a share of characters`() {
        assertEquals(0.45f, book.progress(Position(1, 0, 0)), 0.001f)
    }

    @Test
    fun `clamp brings a stale position into range`() {
        assertEquals(Position(1, 1, 9), book.clamp(Position(7, 9, 100)))
    }

    @Test
    fun `position round-trips through its stored form`() {
        val p = Position(3, 120, 45)
        assertEquals(p, Position.parse(p.serialize()))
        assertNull(Position.parse("3:x:1"))
        assertNull(Position.parse("1:-2:3"))
        assertNull(Position.parse(null))
    }

    @Test
    fun `positions order by chapter, block, offset`() {
        val sorted = listOf(Position(1, 0, 0), Position(0, 2, 0), Position(0, 1, 5)).sorted()
        assertEquals(listOf(Position(0, 1, 5), Position(0, 2, 0), Position(1, 0, 0)), sorted)
    }
}
