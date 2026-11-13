package app.inkmode.layout

import app.inkmode.model.Block
import app.inkmode.model.Book
import app.inkmode.model.BookMeta
import app.inkmode.model.Chapter
import app.inkmode.model.Position
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Pagination rules with a fake monospace measurer: every line holds [CHARS_PER_LINE] characters
 * and is [LINE] pixels tall, so expected page breaks can be counted by hand.
 */
class PaginatorTest {

    private class Lines(private val length: Int, private val height: Int) : BlockLayout {
        override val lineCount = maxOf(1, (length + CHARS_PER_LINE - 1) / CHARS_PER_LINE)
        override fun lineTop(line: Int) = line * height
        override fun lineBottom(line: Int) = (line + 1) * height
        override fun lineStart(line: Int) = line * CHARS_PER_LINE
    }

    private val measurer = BlockMeasurer { block ->
        when (block) {
            is Block.Heading -> MeasuredBlock(Lines(block.length, LINE), spaceBefore = LINE, spaceAfter = LINE, keepWithNext = true)
            is Block.Image -> MeasuredBlock(Lines(1, LINE * 4), splittable = false)
            else -> MeasuredBlock(Lines(block.length, LINE))
        }
    }

    private fun lines(n: Int) = Block.Paragraph("x".repeat(n * CHARS_PER_LINE))

    private fun paginate(vararg blocks: Block, pageLines: Int = 10) =
        Paginator(pageLines * LINE, measurer).paginate(0, Chapter(null, blocks.toList()))

    /** Every page as a list of "block:first-last" strings. */
    private fun List<Page>.describe() = map { page -> page.slices.joinToString(" ") { "${it.blockIndex}:${it.firstLine}-${it.lastLine}" } }

    @Test
    fun `body text after blocks of other heights goes back to the line grid`() {
        val odd = BlockMeasurer { block ->
            when (block) {
                // A heading 1.4 lines tall, then 1.3 lines of space: off the grid twice over.
                is Block.Heading -> MeasuredBlock(Lines(block.length, LINE * 14 / 10), spaceBefore = LINE * 2, spaceAfter = LINE * 13 / 10, keepWithNext = true)
                else -> MeasuredBlock(Lines(block.length, LINE), onGrid = true)
            }
        }
        val pages = Paginator(20 * LINE, odd, grid = LINE)
            .paginate(0, Chapter(null, listOf(lines(2), Block.Heading("One"), Block.Heading("Two"), lines(3))))
        val body = pages.single().slices.last()
        assertEquals(0, body.y % LINE, "starts on a grid line")
        assertTrue(body.y >= 2 * LINE + 2 * (LINE * 14 / 10) + LINE * 2, "never over the headings and their space")
    }

    @Test
    fun `paragraphs flow across pages without gaps or overlaps`() {
        val pages = paginate(lines(6), lines(6), lines(6))
        assertEquals(listOf("0:0-6 1:0-4", "1:4-6 2:0-6"), pages.describe())
        assertEquals(Position(0, 1, 4 * CHARS_PER_LINE), pages[1].start)
    }

    @Test
    fun `no slice is taller than the page`() {
        val pages = paginate(lines(25), lines(3), lines(17), pageLines = 7)
        for (page in pages) {
            val bottom = page.slices.maxOf { it.y + it.layout.lineBottom(it.lastLine - 1) - it.layout.lineTop(it.firstLine) }
            assertTrue(bottom <= 7 * LINE)
        }
        assertEquals(45, pages.sumOf { p -> p.slices.sumOf { it.lastLine - it.firstLine } })
    }

    @Test
    fun `a heading moves to the next page together with the first line after it`() {
        // 8 lines used, heading needs space + itself + space + one line = 4 more.
        val pages = paginate(lines(8), Block.Heading("Title"), lines(3))
        assertEquals(listOf("0:0-8", "1:0-1 2:0-3"), pages.describe())
    }

    @Test
    fun `a heading is not stranded when only one line of the next paragraph would fit`() {
        // One line would fit after the heading, but the orphan rule would then move the paragraph.
        val pages = paginate(lines(6), Block.Heading("H"), lines(5))
        assertEquals(listOf("0:0-6", "1:0-1 2:0-5"), pages.describe())
    }

    @Test
    fun `a heading needs all of a three-line paragraph, since two would leave a widow`() {
        // After the heading 2 lines fit, and two of three would be cut back to an orphan.
        val pages = paginate(lines(5), Block.Heading("H"), lines(3))
        assertEquals(listOf("0:0-5", "1:0-1 2:0-3"), pages.describe())
        // With three lines of room the paragraph comes along.
        assertEquals(listOf("0:0-4 1:0-1 2:0-3"), paginate(lines(4), Block.Heading("H"), lines(3)).describe())
    }

    @Test
    fun `consecutive headings move together with the text after them`() {
        val pages = paginate(lines(5), Block.Heading("Part"), Block.Heading("Chapter"), lines(5))
        assertEquals(listOf("0:0-5", "1:0-1 2:0-1 3:0-5"), pages.describe())
    }

    @Test
    fun `a chain of headings taller than a page is placed rather than moved for ever`() {
        // Eight headings with their spacing take 16 lines of a 10-line page.
        val headings = Array<Block>(8) { Block.Heading("H$it") }
        val pages = paginate(lines(2), *headings, lines(3))
        val placed = pages.flatMap { it.slices }.groupBy { it.blockIndex }.mapValues { (_, slices) -> slices.sumOf { it.lastLine - it.firstLine } }
        assertEquals((0..9).associateWith { if (it == 0) 2 else if (it == 9) 3 else 1 }, placed)
        assertTrue(pages.all { it.slices.isNotEmpty() })
        // The end of the chain still keeps with the text.
        assertEquals(listOf(8, 9), pages.last().slices.map { it.blockIndex }.takeLast(2))
    }

    @Test
    fun `a heading keeps an image after it whole`() {
        // The image is 4 lines tall and cannot be split, so the heading goes with it.
        val pages = paginate(lines(3), Block.Heading("H"), Block.Image("a.png"))
        assertEquals(listOf("0:0-3 1:0-1 2:0-1"), pages.describe())
        assertEquals(listOf("0:0-5", "1:0-1 2:0-1"), paginate(lines(5), Block.Heading("H"), Block.Image("a.png")).describe())
    }

    @Test
    fun `a single first line is not left at the bottom`() {
        val pages = paginate(lines(9), lines(4))
        assertEquals(listOf("0:0-9", "1:0-4"), pages.describe())
    }

    @Test
    fun `a single last line is not carried to the next page`() {
        // 5 lines fit after the first paragraph; the second has 6, so 4 stay and 2 move.
        val pages = paginate(lines(5), lines(6))
        assertEquals(listOf("0:0-5 1:0-4", "1:4-6"), pages.describe())
    }

    @Test
    fun `an image that does not fit moves whole`() {
        val pages = paginate(lines(8), Block.Image("a.png"), lines(2))
        assertEquals(listOf("0:0-8", "1:0-1 2:0-2"), pages.describe())
    }

    @Test
    fun `an empty chapter still has one page`() {
        val pages = paginate()
        assertEquals(1, pages.size)
        assertEquals(Position(0, 0, 0), pages[0].start)
    }

    @Test
    fun `book pages find a position and turn across chapters`() {
        val book = Book(
            BookMeta("B"),
            listOf(Chapter("1", listOf(lines(15))), Chapter("2", listOf(lines(5)))),
            emptyList(),
        )
        val pages = BookPages(book, Paginator(10 * LINE, measurer))

        assertEquals(PageRef(0, 1), pages.find(Position(0, 0, 12 * CHARS_PER_LINE)))
        assertEquals(PageRef(0, 0), pages.find(Position(0, 0, 0)))
        assertEquals(PageRef(1, 0), pages.next(PageRef(0, 1)))
        assertEquals(PageRef(0, 1), pages.previous(PageRef(1, 0)))
        assertNull(pages.next(PageRef(1, 0)))
        assertNull(pages.previous(PageRef(0, 0)))
    }

    @Test
    fun `the same character is found again after the layout changes`() {
        val book = Book(BookMeta("B"), listOf(Chapter("1", List(20) { lines(7) })), emptyList())
        val small = BookPages(book, Paginator(10 * LINE, measurer))
        val large = BookPages(book, Paginator(23 * LINE, measurer))
        val position = small.page(PageRef(0, 6)).start

        val page = large.page(large.find(position))
        val next = large.next(large.find(position))?.let { large.page(it).start }
        assertTrue(page.start <= position)
        assertTrue(next == null || position < next)
    }

    private companion object {
        const val CHARS_PER_LINE = 10
        const val LINE = 20
    }
}
