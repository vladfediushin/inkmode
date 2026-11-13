package app.inkmode.layout

import app.inkmode.model.Position

/**
 * Where every page of the book starts, for one layout: what makes page numbers possible. Counted
 * in the background by paginating each chapter once; pages themselves are not kept.
 *
 * @param starts the start of each page, chapter by chapter, in order.
 */
class PageMap(private val starts: List<List<Position>>) {

    /** Number of pages before each chapter; the last item is the whole count. */
    private val before = IntArray(starts.size + 1).also { before ->
        for (i in starts.indices) before[i + 1] = before[i] + starts[i].size
    }

    val pageCount: Int get() = before[starts.size]

    /** Index, from 0, of the page [ref] counts across the book. */
    fun indexOf(ref: PageRef): Int = (before[ref.chapter] + ref.index).coerceIn(0, maxOf(0, pageCount - 1))

    /** Index, from 0, of the page that holds [position]. */
    fun indexOf(position: Position): Int {
        val chapter = position.chapter.coerceIn(0, starts.lastIndex)
        val inChapter = starts[chapter].indexOfLast { it <= position }.coerceAtLeast(0)
        return indexOf(PageRef(chapter, inChapter))
    }

    /** Where the page of [index] starts; null for an empty book. */
    fun startOf(index: Int): Position? {
        if (pageCount == 0) return null
        val i = index.coerceIn(0, pageCount - 1)
        var chapter = 0
        while (before[chapter + 1] <= i) chapter++
        return starts[chapter][i - before[chapter]]
    }
}
