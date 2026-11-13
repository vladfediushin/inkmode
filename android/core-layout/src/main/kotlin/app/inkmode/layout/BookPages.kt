package app.inkmode.layout

import app.inkmode.model.Book
import app.inkmode.model.Position

/** A page by its chapter and its number inside the chapter. */
data class PageRef(val chapter: Int, val index: Int)

/**
 * Pages of a whole book for one set of layout settings. Chapters are paginated lazily and only a
 * few are kept in memory: opening a book needs just the current chapter, and progress is counted in
 * characters. Page numbers do need the whole book: [pageStarts] serves a [PageMap] counted in the
 * background.
 */
class BookPages(
    val book: Book,
    private val paginator: Paginator,
    private val keepChapters: Int = 5,
) {
    private val cache = object : LinkedHashMap<Int, List<Page>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, List<Page>>) = size > keepChapters
    }

    /** Pages of [chapter]. Thread-safe; may take a while for a long chapter, so call it off the UI thread when possible. */
    fun pages(chapter: Int): List<Page> {
        synchronized(cache) { cache[chapter]?.let { return it } }
        val pages = paginator.paginate(chapter, book.chapters[chapter])
        synchronized(cache) { cache[chapter] = pages }
        return pages
    }

    /**
     * Where the pages of [chapter] start: from the cache when the chapter is there, otherwise
     * paginated without caching, so counting the whole book does not push out the chapters near
     * the reader. Thread-safe like [pages].
     */
    fun pageStarts(chapter: Int): List<Position> {
        synchronized(cache) { cache[chapter]?.let { pages -> return pages.map { it.start } } }
        return paginator.paginate(chapter, book.chapters[chapter]).map { it.start }
    }

    fun isReady(chapter: Int): Boolean = synchronized(cache) { cache.containsKey(chapter) }

    fun page(ref: PageRef): Page = pages(ref.chapter)[ref.index]

    /** The page that contains [position]. */
    fun find(position: Position): PageRef {
        val clamped = book.clamp(position)
        val pages = pages(clamped.chapter)
        val index = pages.indexOfLast { it.start <= clamped }.coerceAtLeast(0)
        return PageRef(clamped.chapter, index)
    }

    fun next(ref: PageRef): PageRef? = when {
        ref.index + 1 < pages(ref.chapter).size -> ref.copy(index = ref.index + 1)
        ref.chapter + 1 < book.chapters.size -> PageRef(ref.chapter + 1, 0)
        else -> null
    }

    fun previous(ref: PageRef): PageRef? = when {
        ref.index > 0 -> ref.copy(index = ref.index - 1)
        ref.chapter > 0 -> PageRef(ref.chapter - 1, pages(ref.chapter - 1).lastIndex)
        else -> null
    }

    /** Chapters a reader may turn into next, worth paginating in the background. */
    fun neighbours(ref: PageRef): List<Int> =
        listOf(ref.chapter + 1, ref.chapter - 1).filter { it in book.chapters.indices }
}
