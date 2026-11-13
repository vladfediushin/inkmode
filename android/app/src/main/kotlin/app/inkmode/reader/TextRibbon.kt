package app.inkmode.reader

import app.inkmode.layout.BookPages
import app.inkmode.layout.Page
import app.inkmode.layout.PageRef
import app.inkmode.model.Position

/**
 * The pages of a book of text as one strip, for scrolling. The pages are the ones laid out for
 * turning, put end to end at their last line, so the text runs on without a seam; a chapter ends
 * with a gap. The strip stands [offset] pixels into page [ref].
 *
 * A chapter is used only once it is paginated: scrolling stops at one that is not yet, and goes on
 * once the background work is done. Main thread.
 */
internal class TextRibbon(
    private val pages: BookPages,
    /** Height of the text area the strip shows, pixels. */
    private val height: Int,
    /** Empty space after a chapter, pixels. */
    private val chapterGap: Int,
    var ref: PageRef,
    var offset: Float = 0f,
) {
    private val heights = HashMap<PageRef, Int>()

    /** How tall page [r] is on the strip: its lines, and the gap after a chapter's last page. */
    fun height(r: PageRef): Int = heights.getOrPut(r) {
        val page = pages.page(r)
        val lines = contentHeight(page)
        val lastOfChapter = r.index == pages.pages(r.chapter).lastIndex
        val lastOfBook = lastOfChapter && r.chapter == pages.book.chapters.lastIndex
        lines + if (lastOfChapter && !lastOfBook) chapterGap else 0
    }

    private fun contentHeight(page: Page): Int =
        page.slices.maxOfOrNull { s -> s.y + s.layout.lineBottom(s.lastLine - 1) - s.layout.lineTop(s.firstLine) }?.coerceAtLeast(1) ?: 1

    private fun nextReady(r: PageRef): PageRef? = pages.next(r)?.takeIf { pages.isReady(it.chapter) }

    private fun previousReady(r: PageRef): PageRef? = when {
        r.index > 0 -> r.copy(index = r.index - 1)
        r.chapter > 0 && pages.isReady(r.chapter - 1) -> PageRef(r.chapter - 1, pages.pages(r.chapter - 1).lastIndex)
        else -> null
    }

    /** Moves the strip [dy] pixels down the book (negative: up), as far as it goes. */
    fun scrollBy(dy: Float) {
        offset += dy
        while (offset >= height(ref)) {
            val next = nextReady(ref)
            if (next == null) {
                offset = height(ref).toFloat()
                break
            }
            offset -= height(ref)
            ref = next
        }
        while (offset < 0f) {
            val previous = previousReady(ref)
            if (previous == null) {
                offset = 0f
                break
            }
            ref = previous
            offset += height(previous)
        }
        // Never further than the screen whose bottom is the end of the book.
        val deficit = height - below()
        if (deficit > 0f && endInSight()) {
            offset -= deficit
            while (offset < 0f) {
                val previous = previousReady(ref) ?: run { offset = 0f; return }
                ref = previous
                offset += height(previous)
            }
        }
    }

    /** Pixels of text from the top of the screen down, up to a screen and a bit: enough to judge. */
    private fun below(): Float {
        var total = height(ref) - offset
        var r = ref
        while (total < height + 1) {
            r = nextReady(r) ?: break
            total += height(r)
        }
        return total
    }

    /** Whether the last page of the book is within a screen of the top: the end is reachable. */
    private fun endInSight(): Boolean {
        var total = height(ref) - offset
        var r = ref
        while (true) {
            if (pages.next(r) == null) return true
            if (total > height) return false
            r = nextReady(r) ?: return false
            total += height(r)
        }
    }

    /** Whether the strip shows the end of the book at the bottom of the screen. */
    fun isAtEnd(): Boolean = endInSight() && below() <= height + 0.5f

    /** The pages on screen, each with how far below the top of the text area it starts (negative: above). */
    fun visible(): List<Pair<PageRef, Float>> {
        val out = mutableListOf<Pair<PageRef, Float>>()
        var r: PageRef? = ref
        var y = -offset
        while (r != null && y < height) {
            out += r to y
            y += height(r)
            r = nextReady(r)
        }
        return out
    }

    /** The first line at the top of the screen, as a place in the book. */
    fun position(): Position {
        val page = pages.page(ref)
        for (s in page.slices) {
            val firstTop = s.layout.lineTop(s.firstLine)
            for (line in s.firstLine until s.lastLine) {
                val bottom = s.y + s.layout.lineBottom(line) - firstTop
                if (bottom > offset + 1) {
                    val char = s.layout.lineStart(line)
                    return Position(ref.chapter, s.blockIndex, char)
                }
            }
        }
        return page.start
    }

    /** Puts the line holding [position] at the top of the screen. */
    fun place(position: Position) {
        ref = pages.find(position)
        offset = 0f
        val page = pages.page(ref)
        var y = 0f
        for (s in page.slices) {
            if (s.blockIndex > position.block) break
            val firstTop = s.layout.lineTop(s.firstLine)
            for (line in s.firstLine until s.lastLine) {
                val char = s.layout.lineStart(line)
                if (s.blockIndex < position.block || char <= position.offset) y = (s.y + s.layout.lineTop(line) - firstTop).toFloat()
            }
        }
        offset = y
        scrollBy(0f)
    }
}
