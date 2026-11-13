package app.inkmode.layout

import app.inkmode.model.Block
import app.inkmode.model.Chapter
import app.inkmode.model.Position

/** One block broken into lines. Coordinates are in pixels from the top of the block. */
interface BlockLayout {
    val lineCount: Int
    fun lineTop(line: Int): Int
    fun lineBottom(line: Int): Int

    /** Offset in the block text where [line] starts. */
    fun lineStart(line: Int): Int
}

/** A block ready for pagination: its lines plus how it sits among neighbours. */
class MeasuredBlock(
    val layout: BlockLayout,
    val spaceBefore: Int = 0,
    val spaceAfter: Int = 0,
    /** Headings: never left alone at the bottom of a page. */
    val keepWithNext: Boolean = false,
    /** Images: moved whole to the next page instead of being cut. */
    val splittable: Boolean = true,
    /** Body text: starts on the page's line grid, whatever came before it (see [Paginator]). */
    val onGrid: Boolean = false,
)

fun interface BlockMeasurer {
    fun measure(block: Block): MeasuredBlock
}

/** Lines [firstLine, lastLine) of one block, drawn at [y] from the top of the page. */
class PageSlice(
    val blockIndex: Int,
    val layout: BlockLayout,
    val firstLine: Int,
    val lastLine: Int,
    val y: Int,
)

class Page(
    val slices: List<PageSlice>,
    /** Position of the first character on the page. */
    val start: Position,
)

/**
 * Breaks a chapter into pages of [pageHeight] pixels. Lines are never cut; a heading is not left
 * at the bottom of a page; a paragraph does not leave a single first line at the bottom (orphan)
 * or a single last line at the top (widow).
 *
 * Body text keeps to a grid of [grid] pixels, the height of a body line: after a heading, an image
 * or anything else of another height, the next body paragraph starts on the next grid line. So the
 * lines of every page sit at the same heights and end the same distance from the bottom. For the
 * same reason the page holds whole grid lines only: the last line of a paragraph, a little shorter
 * than the others, does not squeeze into what is left below them.
 */
class Paginator(height: Int, private val measurer: BlockMeasurer, private val grid: Int = 0) {

    private val pageHeight = if (grid > 0 && height >= grid) height / grid * grid else height

    fun paginate(chapterIndex: Int, chapter: Chapter): List<Page> {
        require(pageHeight > 0) { "Page height must be positive" }
        val blocks = chapter.blocks
        val measured = arrayOfNulls<MeasuredBlock>(blocks.size)
        fun measure(i: Int) = measured[i] ?: measurer.measure(blocks[i]).also { measured[i] = it }

        val pages = mutableListOf<Page>()
        var slices = mutableListOf<PageSlice>()
        var y = 0
        var lastSpaceAfter = 0

        fun closePage() {
            if (slices.isEmpty()) return
            val first = slices.first()
            pages += Page(slices, Position(chapterIndex, first.blockIndex, first.layout.lineStart(first.firstLine)))
            slices = mutableListOf()
            y = 0
            lastSpaceAfter = 0
        }

        for (i in blocks.indices) {
            val m = measure(i)
            val layout = m.layout
            // Vertical margins collapse: between a heading and the next block the larger space wins.
            if (y > 0) y += maxOf(0, m.spaceBefore - lastSpaceAfter)
            if (m.onGrid && y > 0 && grid > 0) y = snapToGrid(y)

            if (m.keepWithNext && y > 0 && i + 1 < blocks.size) {
                // Moved only when that helps: what does not fit on a whole page flows on like any text.
                val kept = keptHeight(i, blocks.size, ::measure)
                if (kept <= pageHeight && y + kept > pageHeight) closePage()
            }

            var line = 0
            while (line < layout.lineCount) {
                val remaining = layout.lineCount - line
                var fit = linesThatFit(layout, line, pageHeight - y)
                // Widow: do not carry a single last line over; take one more line with it.
                if (fit >= 2 && remaining - fit == 1) fit -= 1
                if (fit < remaining && y > 0) {
                    if (!m.splittable && line == 0) fit = 0
                    // Orphan: do not leave a single first line at the bottom.
                    if (line == 0 && fit == 1) fit = 0
                }
                if (fit == 0) {
                    if (y == 0) {
                        fit = 1 // taller than a page: place it anyway rather than loop
                    } else {
                        closePage()
                        continue
                    }
                }
                slices += PageSlice(i, layout, line, line + fit, y)
                y += layout.lineBottom(line + fit - 1) - layout.lineTop(line)
                line += fit
                if (line < layout.lineCount) closePage()
            }
            y += m.spaceAfter
            lastSpaceAfter = m.spaceAfter
        }
        closePage()
        if (pages.isEmpty()) pages += Page(emptyList(), Position(chapterIndex, 0, 0))
        return pages
    }

    /**
     * Height from the top of keep-with-next block [first] to the least of what follows that may start
     * a page: through every following keep-with-next block (a part title, then a chapter title), and the
     * first lines of the block after them that the orphan and widow rules let stand alone.
     */
    private fun keptHeight(first: Int, count: Int, measure: (Int) -> MeasuredBlock): Int {
        var height = 0
        var i = first
        var m = measure(i)
        while (m.keepWithNext && i + 1 < count) {
            val next = measure(i + 1)
            height += heightOf(m.layout, m.layout.lineCount) + maxOf(m.spaceAfter, next.spaceBefore)
            i++
            m = next
        }
        val lines = m.layout.lineCount
        return height + when {
            m.keepWithNext || !m.splittable -> heightOf(m.layout, lines)
            // Two lines of three would leave a widow, and one line left of those would be an orphan.
            lines == 3 -> heightOf(m.layout, 3)
            else -> heightOf(m.layout, minOf(2, lines))
        }
    }

    /** The next grid line at or below [y]; a few pixels past one, from rounding, go back to it. */
    private fun snapToGrid(y: Int): Int {
        val past = y % grid
        return when {
            past == 0 -> y
            past <= grid / GRID_TOLERANCE -> y - past
            else -> y - past + grid
        }
    }

    private fun heightOf(layout: BlockLayout, lines: Int = layout.lineCount): Int =
        if (lines == 0) 0 else layout.lineBottom(lines - 1) - layout.lineTop(0)

    private fun linesThatFit(layout: BlockLayout, from: Int, available: Int): Int {
        if (available <= 0) return 0
        val top = layout.lineTop(from)
        var count = 0
        while (from + count < layout.lineCount && layout.lineBottom(from + count) - top <= available) count++
        return count
    }

    private companion object {
        /** Up to this fraction of a line past a grid line counts as rounding, not as a gap. */
        const val GRID_TOLERANCE = 8
    }
}
