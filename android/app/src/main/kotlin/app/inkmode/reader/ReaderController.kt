package app.inkmode.reader

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.util.DisplayMetrics
import android.util.Log
import android.util.TypedValue
import androidx.core.graphics.ColorUtils
import app.inkmode.Appearance
import app.inkmode.CropMode
import app.inkmode.ErrorLog
import app.inkmode.FixedSettings
import app.inkmode.FontChoice
import app.inkmode.Fonts
import app.inkmode.PageView
import app.inkmode.data.Library
import app.inkmode.ui.CropSource
import app.inkmode.fixed.Crop
import app.inkmode.fixed.FixedLayout
import app.inkmode.fixed.FixedMode
import app.inkmode.fixed.FixedPages
import app.inkmode.fixed.FixedScreen
import app.inkmode.fixed.FixedSearch
import app.inkmode.fixed.ToneMap
import app.inkmode.layout.AndroidBlockMeasurer
import app.inkmode.layout.BookPages
import app.inkmode.layout.LayoutSettings
import app.inkmode.layout.Page
import app.inkmode.layout.PageMap
import app.inkmode.layout.PageRef
import app.inkmode.layout.PageRenderer
import app.inkmode.layout.Paginator
import app.inkmode.layout.noteAt
import app.inkmode.model.Block
import app.inkmode.model.Book
import app.inkmode.model.FIXED_PAGE_UNITS
import app.inkmode.model.Position
import app.inkmode.model.SearchHit
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the menu shows; computed when it opens and again once the pages are counted. */
data class MenuInfo(
    val here: Place,
    /** Where the next page starts; null on the last one. A bookmark in [here, this) is on the current page. */
    val pageEnd: Position?,
    /** Index into the book's TOC of the entry the reader is in, or -1. */
    val tocIndex: Int,
    /** Where the reader is, from 0 to 1: the value of the slider. */
    val progress: Float,
    /** Where chapters start on the slider's scale, from 0 to 1, the first one left out. */
    val chapterMarks: List<Float>,
    /** Total pages, once the whole book is counted for the current layout; null meanwhile. */
    val pageCount: Int?,
    /** Page number of each TOC entry, from 1, once counted. */
    val tocPages: List<Int>?,
    /** Where the last jump by the slider or the contents came from, to go back to. */
    val returnTo: Place?,
)

/** A search hit with where it is, as the menu names places. */
data class SearchResult(val hit: SearchHit, val place: Place?)

/** A place in the book as the menu names it: page number when counted, percent, chapter. */
data class Place(
    val position: Position,
    /** From 1; null until the pages are counted. */
    val page: Int?,
    val percent: Int,
    val chapterTitle: String?,
)

sealed interface ReaderState {
    data object Loading : ReaderState
    data object Ready : ReaderState
    data class Failed(val error: Throwable) : ReaderState
}

/**
 * One open book: loading, pagination for the current screen and appearance, page turns, the
 * reading position. Lives in the view model; the [PageView] is attached while it is on screen.
 * Main thread, except pagination and font loading, which run on a single background worker so a
 * newer layout never races an older one.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ReaderController(
    val bookId: Long,
    context: Context,
    private val library: Library,
    private val fonts: Fonts,
    private val errorLog: ErrorLog,
    private val fixedSettings: FixedSettings,
    parentScope: CoroutineScope,
    appearance: Appearance,
    /** Tap in the centre of the page, or of the end-of-book screen. */
    private val onMenu: () -> Unit,
    /** A part of the book could not be laid out for a turn or a jump; the page stays as it was. */
    private val onPageFailed: () -> Unit,
    /** A tap on a footnote marker, with the note's paragraphs. */
    private val onNote: (List<Block.Paragraph>) -> Unit,
) : PageView.Listener {

    private val resources = context.resources
    private val scope = CoroutineScope(
        parentScope.coroutineContext + SupervisorJob(parentScope.coroutineContext[Job]) +
            CoroutineExceptionHandler { _, e -> errorLog.log("Reader task failed for book $bookId", e) },
    )
    private val worker = Dispatchers.Default.limitedParallelism(1)

    private val _state = MutableStateFlow<ReaderState>(ReaderState.Loading)
    val state: StateFlow<ReaderState> = _state.asStateFlow()

    /** The "The end" screen after the last page. */
    private val _atEnd = MutableStateFlow(false)
    val atEnd: StateFlow<Boolean> = _atEnd.asStateFlow()

    var book: Book? = null
        private set

    private var appearance = appearance
    private var viewport: Viewport? = null
    /** Volatile: the renderer's decode thread asks it for a redraw. */
    @Volatile private var view: PageView? = null

    /** Of the window the page is in, once attached: they carry the font scale the text size follows. */
    private var metrics: DisplayMetrics = resources.displayMetrics
    /** Text size of the current layout, to notice a changed font scale. */
    private var laidOutTextPx = 0f

    private var frame: Frame? = null
    @Volatile private var labelTypeface: Typeface? = null
    private var pages: BookPages? = null
    private var renderer: PageRenderer? = null
    private var current: PageRef? = null

    /** For a fixed-layout book (PDF): its screens instead of pages of text. */
    private var fixed: FixedReader? = null
    private var placed: FixedReader.Placed? = null
    private var screen: FixedScreen? = null

    /** How the margins of a fixed-layout book are cropped. */
    private val _cropMode = MutableStateFlow(fixedSettings.cropMode(bookId))
    val cropMode: StateFlow<CropMode> = _cropMode.asStateFlow()

    /** Page starts of the whole book for the current layout; null while they are being counted. */
    private val _pageMap = MutableStateFlow<PageMap?>(null)
    val pageMap: StateFlow<PageMap?> = _pageMap.asStateFlow()
    /** Counted maps of recent layouts: changing the appearance back and forth does not count again. */
    private val pageMaps = object : LinkedHashMap<LayoutSettings, PageMap>(4, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<LayoutSettings, PageMap>) = size > KEEP_PAGE_MAPS
    }
    private var countJob: Job? = null

    /** Where the last jump by the slider or the contents came from. */
    private var returnTo: Position? = null
    /** The target of a jump still being laid out: the menu already counts it as where the reader is. */
    private var pendingJump: Position? = null

    /**
     * The reader's anchor: the start of the page they last turned or jumped to, or the saved
     * position. Every relayout opens the page containing it, so changing the appearance back and
     * forth lands on the same page instead of drifting back a page at a time.
     */
    private var position = Position.START

    /** Bumped on every relayout so the results of an outdated one are dropped; read by the worker too. */
    @Volatile private var generation = 0
    private var relayoutJob: Job? = null
    private var prefetchJob: Job? = null
    private var turnPending = false
    private var zoneHintPending = false
    private val openedAt = SystemClock.elapsedRealtime()

    init {
        scope.launch {
            try {
                val started = SystemClock.elapsedRealtime()
                val loaded = library.open(bookId)
                Log.i(TAG, "Book $bookId loaded in ${SystemClock.elapsedRealtime() - started} ms")
                // Read after opening: a book parsed again has its position moved to the new chapters.
                val row = library.book(bookId) ?: throw NoSuchElementException("No book $bookId")
                position = row.position
                position = loaded.clamp(position)
                (loaded.fixed as? FixedPages)?.let { fixed = FixedReader(it) }
                book = loaded
                relayout()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Includes BookParseException for a book too large or broken to open.
                fail("Could not open book $bookId", e)
            }
        }
    }

    fun close() {
        scope.cancel()
        renderer?.close()
        detach()
        // After the worker is done with it: closing waits for a page being drawn.
        fixed?.let { reader -> Thread { reader.close() }.start() }
    }

    // --- The view ---

    fun attach(pageView: PageView) {
        view = pageView
        pageView.listener = this
        pageView.tone = appearance.tone
        pageView.labelTypeface = labelTypeface
        metrics = pageView.resources.displayMetrics
        if (fixed != null) {
            if (placed != null) showFixedOn(pageView, null)
            return
        }
        val renderer = renderer
        val page = currentPage()
        if (renderer != null && page != null) {
            pageView.renderer = renderer
            frame?.let { pageView.textLeft = it.left.toFloat(); pageView.textTop = it.top.toFloat() }
            showText(pageView)
        }
        // The system font scale changed while the page was away: the text follows it.
        if (laidOutTextPx > 0f && textSizePx(appearance) != laidOutTextPx) relayout()
    }

    /**
     * [pageView] left the screen; others are left alone: when the activity is recreated, the old
     * page may be released after the new one is attached.
     */
    fun detach(pageView: PageView? = view) {
        pageView?.listener = null
        if (view === pageView) view = null
    }

    fun setViewport(newViewport: Viewport) {
        if (newViewport == viewport) return
        viewport = newViewport
        relayout()
    }

    fun setAppearance(newAppearance: Appearance) {
        val old = appearance
        appearance = newAppearance
        view?.tone = newAppearance.tone
        if (fixed != null) {
            if (old.tone != newAppearance.tone || old.fixedMode != newAppearance.fixedMode || old.fixedColumns != newAppearance.fixedColumns) relayout()
            return
        }
        if (old.font != newAppearance.font || old.customFont != newAppearance.customFont || old.sizeStep != newAppearance.sizeStep || old.margins != newAppearance.margins ||
            old.spacingStep != newAppearance.spacingStep || old.justify != newAppearance.justify ||
            old.textScroll != newAppearance.textScroll
        ) relayout()
    }

    /** The zone hint, now or as soon as the first page is on screen. */
    fun showZoneHint() {
        val view = view
        if (view != null && (currentPage() != null || screen != null) && !_atEnd.value) view.showZoneHint() else zoneHintPending = true
    }

    // --- Reading ---

    override fun onTurn(forward: Boolean) {
        if (_atEnd.value) {
            if (!forward) backFromEnd()
            return
        }
        if (turnPending) return
        if (fixed != null) {
            turnFixed(forward)
            return
        }
        if (ribbon != null) {
            // The volume keys and the screen reader's actions: a glide of the usual step.
            val height = frame?.height ?: return
            view?.glide((if (forward) 1 else -1) * height * FixedLayout.STEP)
            return
        }
        val pages = pages ?: return
        val ref = current ?: return
        if (forward) {
            val next = pages.next(ref)
            if (next == null) {
                // Forward on the last page: the end of the book, which now counts as read in full.
                _atEnd.value = true
                library.savePosition(bookId, pages.page(ref).start, 1f)
                return
            }
            show(pages, next)
        } else {
            // A previous chapter that is not paginated yet would stall the main thread.
            if (ref.index == 0 && ref.chapter > 0 && !pages.isReady(ref.chapter - 1)) {
                offMainThread("Turning back from chapter ${ref.chapter}") { generation ->
                    val previous = withContext(worker) { pages.previous(ref) }
                    if (generation == this@ReaderController.generation && previous != null) show(pages, previous)
                }
                return
            }
            pages.previous(ref)?.let { show(pages, it) }
        }
    }

    override fun onMenu() = onMenu.invoke()

    override fun onNote(ref: String) {
        val note = book?.note(ref).orEmpty()
        if (note.isNotEmpty()) onNote.invoke(note)
    }

    /** Back from "The end" to the last page. */
    fun backFromEnd() {
        if (!_atEnd.value) return
        _atEnd.value = false
        if (fixed != null) {
            setTail(0f)
            view?.let { showFixedOn(it, null) }
        } else if (ribbon != null) {
            setTail(0f)
            view?.let(::showText)
        }
        else currentPage()?.let { view?.showPage(it, animate = false) }
    }

    /** Opens the page holding [target]; with [remember], the menu then offers to go back to where the reader was. */
    fun jumpTo(target: Position, remember: Boolean = false) {
        if (fixed != null) {
            jumpFixed(target, remember)
            return
        }
        val pages = pages ?: return
        if (remember) returnTo = here()
        _atEnd.value = false
        pendingJump = target
        offMainThread("Jumping in chapter ${target.chapter}") { generation ->
            try {
                val ref = withContext(worker) { pages.find(target) }
                if (generation != this@ReaderController.generation) return@offMainThread
                current = ref
                val r = ribbon
                if (r != null) {
                    setTail(0f)
                    r.place(target)
                    current = r.ref
                    view?.invalidate()
                    scrollTextEnd()
                } else {
                    val page = pages.page(ref)
                    view?.showPage(page, animate = false)
                    savePosition(page)
                }
                prefetchAround(ref)
            } finally {
                if (pendingJump == target) pendingJump = null
            }
        }
    }

    /** Back to where the last jump came from; that return point is then used up. */
    fun jumpBack() {
        val target = returnTo ?: return
        returnTo = null
        jumpTo(target)
    }

    fun menuInfo(): MenuInfo? {
        val book = book ?: return null
        val map = _pageMap.value
        val start = here()
        val atEnd = _atEnd.value
        val placeHere = placeOf(book, map, start).let { if (atEnd) it.copy(percent = 100) else it }
        // The deepest level of the contents that still gives a readable number of marks, at least the top one.
        val levels = book.toc.map { it.level }.distinct().sorted()
        val depth = levels.lastOrNull { level -> book.toc.count { it.level <= level } <= MAX_CHAPTER_MARKS } ?: levels.firstOrNull() ?: 0
        val chapters = book.toc.filter { it.level <= depth }
        return MenuInfo(
            here = placeHere,
            pageEnd = if (atEnd) null else nextPageStart(),
            tocIndex = book.toc.indexOfLast { it.position <= start },
            progress = if (atEnd) 1f else fractionOf(book, map, start),
            chapterMarks = chapters.map { fractionOf(book, map, book.clamp(it.position)) }.filter { it > 0f }.distinct(),
            pageCount = map?.pageCount,
            tocPages = map?.let { m -> book.toc.map { m.indexOf(book.clamp(it.position)) + 1 } },
            returnTo = returnTo?.let { placeOf(book, map, it) },
        )
    }

    /**
     * Where the slider at [fraction] leads: a page, once the pages are counted, otherwise the
     * character at that share of the book.
     */
    fun placeAt(fraction: Float): Place? {
        val book = book ?: return null
        val f = fraction.coerceIn(0f, 1f)
        val map = _pageMap.value
        val target = if (map != null && map.pageCount > 0) {
            map.startOf(((map.pageCount - 1) * f).roundToInt())
        } else {
            book.positionAt(floor(book.length * f).toInt())
        } ?: return null
        return placeOf(book, map, target)
    }

    /** Where [position] is on the slider's scale: by pages once they are counted, by characters until then. */
    private fun fractionOf(book: Book, map: PageMap?, position: Position): Float = when {
        map == null || map.pageCount == 0 -> book.progress(position)
        map.pageCount == 1 -> 0f
        else -> map.indexOf(position).toFloat() / (map.pageCount - 1)
    }

    /** Places where [query] occurs; off the main thread, the whole book is read. */
    suspend fun search(query: String): List<SearchResult> {
        val book = book ?: return emptyList()
        val map = _pageMap.value
        fixed?.let { reader -> return searchFixed(reader, book, map, query) }
        return withContext(Dispatchers.Default) {
            book.search(query).map { SearchResult(it, placeOf(book, map, it.position)) }
        }
    }

    /** Search through the text of a PDF's pages, a page at a time; a scan has none to find. */
    private suspend fun searchFixed(reader: FixedReader, book: Book, map: PageMap?, query: String): List<SearchResult> =
        withContext(Dispatchers.Default) {
            val results = mutableListOf<SearchResult>()
            val document = reader.document
            for (page in 0 until document.pageCount) {
                ensureActive()
                val height = document.pageSize(page).height.coerceAtLeast(1f)
                for (found in FixedSearch.page(document.lines(page), query, MAX_SEARCH_HITS - results.size)) {
                    val offset = (found.y / height * FIXED_PAGE_UNITS).roundToInt().coerceIn(0, FIXED_PAGE_UNITS - 1)
                    val position = Position(page, 0, offset)
                    results += SearchResult(SearchHit(position, found.snippet, found.start, found.end), placeOf(book, map, position))
                }
                if (results.size >= MAX_SEARCH_HITS) break
            }
            results
        }

    /** How the menu names [position]: page, percent, chapter. */
    fun place(position: Position): Place? = book?.let { placeOf(it, _pageMap.value, it.clamp(position)) }

    /**
     * The first words of the current page, for a bookmark there: from where the page starts, or
     * from the first paragraph after it when it starts with a picture.
     */
    fun snippetHere(): String {
        val book = book ?: return ""
        // The first words of the screen; a scan has none, and the list names it by its page.
        fixed?.let { reader ->
            val at = screen ?: return ""
            return runCatching { FixedSearch.firstWords(reader.document.lines(at.page), at.top, SNIPPET_LENGTH) }.getOrDefault("")
        }
        val start = book.clamp(here())
        val blocks = book.chapters[start.chapter].blocks
        for (i in start.block until blocks.size) {
            val text = when (val block = blocks[i]) {
                is Block.Paragraph -> block.text
                is Block.Heading -> block.text
                else -> continue
            }
            val from = if (i == start.block) start.offset.coerceAtMost(text.length) else 0
            val rest = text.substring(from).replace('\n', ' ').trim()
            if (rest.isEmpty()) continue
            if (rest.length <= SNIPPET_LENGTH) return rest
            val cut = rest.lastIndexOf(' ', SNIPPET_LENGTH).takeIf { it > SNIPPET_LENGTH / 2 } ?: SNIPPET_LENGTH
            return rest.substring(0, cut).trimEnd() + "…"
        }
        return ""
    }

    /** Where the page after the current one starts, without laying out a chapter on the main thread. */
    private fun nextPageStart(): Position? {
        fixed?.let { reader ->
            val layout = placed?.layout ?: return null
            return screen?.let(layout::next)?.let { reader.positionOf(layout, it) }
        }
        val pages = pages ?: return null
        val ref = current ?: return null
        return when {
            ref.index + 1 < pages.pages(ref.chapter).size -> pages.page(ref.copy(index = ref.index + 1)).start
            ref.chapter + 1 < pages.book.chapters.size -> Position(ref.chapter + 1, 0, 0)
            else -> null
        }
    }

    private fun placeOf(book: Book, map: PageMap?, position: Position): Place {
        val tocIndex = book.toc.indexOfLast { it.position <= position }
        val title = book.toc.getOrNull(tocIndex)?.title ?: book.chapters.getOrNull(position.chapter)?.title
        return Place(
            position = position,
            page = map?.takeIf { it.pageCount > 0 }?.indexOf(position)?.plus(1),
            percent = floor(book.progress(position) * 100).toInt().coerceIn(0, 100),
            chapterTitle = title?.takeIf { it.isNotBlank() },
        )
    }

    private fun here(): Position = pendingJump ?: fixedHere() ?: ribbon?.position() ?: currentPage()?.start ?: position

    private fun fixedHere(): Position? {
        val layout = placed?.layout ?: return null
        return screen?.let { fixed?.positionOf(layout, it) }
    }

    private fun show(pages: BookPages, target: PageRef) {
        if (!pages.isReady(target.chapter)) {
            // Turning into a chapter the prefetch has not reached yet: paginate it off the main thread.
            offMainThread("Turning to chapter ${target.chapter}") { generation ->
                withContext(worker) { pages.pages(target.chapter) }
                if (generation == this@ReaderController.generation) show(pages, target)
            }
            return
        }
        val previous = current
        current = target
        val page = pages.page(target)
        view?.showPage(page, animate = true)
        savePosition(page)
        if (previous == null || target.chapter != previous.chapter || target.index > previous.index) prefetchAround(target)
    }

    /**
     * Pagination a turn or jump waits for. Turns are held meanwhile; whatever happens, they are let
     * through again, and a chapter that fails to lay out leaves the reader on the current page.
     */
    private fun offMainThread(what: String, block: suspend CoroutineScope.(generation: Int) -> Unit) {
        turnPending = true
        val generation = generation
        scope.launch {
            try {
                block(generation)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                errorLog.log("$what of book $bookId failed", e)
                onPageFailed()
            } finally {
                turnPending = false
            }
        }
    }

    private fun savePosition(page: Page) {
        val book = book ?: return
        position = page.start
        library.savePosition(bookId, page.start, book.progress(page.start))
    }

    private fun currentPage(): Page? {
        val pages = pages ?: return null
        val ref = current ?: return null
        return pages.page(ref)
    }

    // --- Layout ---

    private fun textSizePx(appearance: Appearance) =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, appearance.textSizeSp, metrics)

    /**
     * Paginates the book again for the current screen and appearance, keeping the reading position.
     * A newer call supersedes an older one still running: quick changes do not queue up layouts.
     */
    private fun relayout() {
        if (fixed != null) {
            relayoutFixed()
            return
        }
        val book = book ?: return
        val viewport = viewport ?: return
        val appearance = appearance
        val textSizePx = textSizePx(appearance)
        val anchor = position
        val generation = ++generation
        val first = pages == null
        relayoutJob?.cancel()
        prefetchJob?.cancel()
        countJob?.cancel()
        // Page numbers of the old layout would not match the new pages.
        _pageMap.value = null
        relayoutJob = scope.launch {
            try {
                val result = withContext(worker) {
                    if (generation != this@ReaderController.generation) return@withContext null
                    val began = SystemClock.elapsedRealtime()
                    val frame = textFrame(viewport, appearance)
                    val settings = LayoutSettings(
                        pageWidth = frame.width,
                        pageHeight = frame.height,
                        textSizePx = textSizePx,
                        lineSpacing = appearance.lineSpacing,
                        typeface = fonts.pageTypeface(appearance),
                        justify = appearance.justify,
                    )
                    val measurer = AndroidBlockMeasurer(settings, book.meta, book.resources)
                    val newPages = BookPages(book, Paginator(settings.pageHeight, measurer, grid = measurer.lineHeight))
                    val ref = newPages.find(anchor)
                    if (generation != this@ReaderController.generation) return@withContext null
                    labelTypeface = fonts.typeface(FontChoice.SOURCE_SANS)
                    val renderer = PageRenderer(book.resources, measurer.paints)
                    renderer.prefetch(newPages.page(ref))
                    Log.i(TAG, "Chapter ${ref.chapter} laid out in ${SystemClock.elapsedRealtime() - began} ms")
                    Layout(balanced(frame, measurer), settings, newPages, ref, renderer)
                } ?: return@launch
                var adopted = false
                val ref = try {
                    if (generation != this@ReaderController.generation) return@launch
                    // Turned meanwhile on the old layout: open the page of the latest position.
                    val latest = position
                    val ref = if (latest == anchor) result.ref else withContext(worker) { result.pages.find(latest) }
                    if (generation != this@ReaderController.generation) return@launch
                    adopted = true
                    ref
                } finally {
                    if (!adopted) result.renderer.close()
                }
                frame = result.frame
                pages = result.pages
                current = ref
                renderer?.close()
                renderer = result.renderer
                // Called on the renderer's decode thread once an image the page skipped is ready.
                result.renderer.onImageReady = { view?.postInvalidate() }
                laidOutTextPx = textSizePx
                turnPending = false
                setTail(0f)
                ribbon = if (appearance.textScroll) {
                    TextRibbon(result.pages, result.frame.height, (textSizePx * CHAPTER_GAP_LINES).roundToInt(), ref).also { it.place(position) }
                } else {
                    null
                }
                view?.let { view ->
                    view.labelTypeface = labelTypeface
                    view.renderer = result.renderer
                    view.textLeft = result.frame.left.toFloat()
                    view.textTop = result.frame.top.toFloat()
                    showText(view)
                }
                if (first) {
                    Log.i(TAG, "Book $bookId: first page ready ${SystemClock.elapsedRealtime() - openedAt} ms after opening")
                    _state.value = ReaderState.Ready
                }
                if (zoneHintPending && view != null) {
                    zoneHintPending = false
                    view?.showZoneHint()
                }
                prefetchAround(ref)
                _pageMap.value = pageMaps[result.settings]
                if (_pageMap.value == null) countPages(result.pages, result.settings)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (first) fail("Could not lay out book $bookId", e) else errorLog.log("Relayout of book $bookId failed", e)
            }
        }
    }

    /** Neighbouring chapters, and the images of the next and previous pages, so turning is only drawing. */
    private fun prefetchAround(ref: PageRef) {
        val pages = pages ?: return
        val renderer = renderer ?: return
        val generation = generation
        prefetchJob?.cancel()
        prefetchJob = scope.launch(worker) {
            for (chapter in pages.neighbours(ref)) {
                if (generation != this@ReaderController.generation) return@launch
                if (!pages.isReady(chapter)) pages.pages(chapter)
            }
            if (generation != this@ReaderController.generation) return@launch
            pages.next(ref)?.let { renderer.prefetch(pages.page(it)) }
            if (generation != this@ReaderController.generation) return@launch
            pages.previous(ref)?.let { renderer.prefetch(pages.page(it)) }
        }
    }

    /**
     * Counts the pages of the whole book for page numbers, a chapter at a time on the worker, so a
     * turn waiting for it gets in between chapters. Once per layout.
     */
    private fun countPages(pages: BookPages, settings: LayoutSettings) {
        val generation = generation
        countJob = scope.launch {
            val began = SystemClock.elapsedRealtime()
            val starts = ArrayList<List<Position>>(pages.book.chapters.size)
            for (chapter in pages.book.chapters.indices) {
                if (generation != this@ReaderController.generation) return@launch
                starts += withContext(worker) { pages.pageStarts(chapter) }
            }
            if (generation != this@ReaderController.generation) return@launch
            val map = PageMap(starts)
            Log.i(TAG, "Book $bookId: ${map.pageCount} pages counted in ${SystemClock.elapsedRealtime() - began} ms")
            pageMaps[settings] = map
            _pageMap.value = map
        }
    }

    // --- Fixed layout ---

    private fun fixedBitmap(): Bitmap? {
        val placed = placed ?: return null
        val screen = screen ?: return null
        return fixed?.cached(placed, screen)
    }

    /** Screens for the current window, opening the one that holds the reading position. */
    private fun relayoutFixed() {
        val reader = fixed ?: return
        val book = book ?: return
        val viewport = viewport ?: return
        val anchor = position
        val mode = _cropMode.value
        val tone = appearance.tone.let { ToneMap(it.background, it.text) }
        val breakColor = appearance.tone.let { ColorUtils.blendARGB(it.background, it.text, BREAK_SHADE) }
        val fixedMode = appearance.fixedMode
        // Columns on an upright screen, where a column fills the width at a size to read; sideways
        // a column would be blown up to a few lines a screen, so the page is shown whole.
        val columns = appearance.fixedColumns && viewport.width < viewport.height
        val generation = ++generation
        val first = placed == null
        relayoutJob?.cancel()
        prefetchJob?.cancel()
        val gap = FIXED_GAP_DP * resources.displayMetrics.density
        relayoutJob = scope.launch {
            try {
                val scrolling = fixedMode == FixedMode.SCROLL
                val (newPlaced, newScreen, bitmap) = withContext(worker) {
                    val began = SystemClock.elapsedRealtime()
                    reader.clear()
                    reader.tone = tone
                    reader.breakColor = breakColor
                    val (crop, perPage) = cropFor(reader, mode)
                    val newPlaced = reader.layout(viewport, fixedMode, gap, crop, perPage, columns)
                    val newScreen = reader.find(newPlaced.layout, anchor)
                    // Scrolling draws parts whole and moves over them; the other modes draw screens.
                    val bitmap = if (scrolling) {
                        newScreen.pieces.forEach { reader.strip(newPlaced, it.part) }
                        null
                    } else {
                        reader.draw(newPlaced, newScreen)
                    }
                    Log.i(TAG, "Fixed screen drawn in ${SystemClock.elapsedRealtime() - began} ms")
                    Triple(newPlaced, newScreen, bitmap)
                }
                if (generation != this@ReaderController.generation) return@launch
                placed = newPlaced
                screen = newScreen
                turnPending = false
                setTail(0f)
                view?.let { showFixedOn(it, bitmap) }
                if (first) {
                    Log.i(TAG, "Book $bookId: first screen ready ${SystemClock.elapsedRealtime() - openedAt} ms after opening")
                    _state.value = ReaderState.Ready
                }
                if (zoneHintPending && view != null) {
                    zoneHintPending = false
                    view?.showZoneHint()
                }
                _pageMap.value = PageMap(List(book.chapters.size) { listOf(Position(it, 0, 0)) })
                prefetchFixed()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (first) fail("Could not draw book $bookId", e) else errorLog.log("Redrawing book $bookId failed", e)
            }
        }
    }

    /** The crop of [mode]: the automatic one is measured on the first open and remembered. */
    private fun cropFor(reader: FixedReader, mode: CropMode): Pair<Crop?, Boolean> = when (mode) {
        CropMode.NONE -> null to false
        CropMode.MANUAL -> fixedSettings.manualCrop(bookId) to false
        CropMode.AUTO -> {
            val crop = fixedSettings.autoCrop(bookId) ?: run {
                val began = SystemClock.elapsedRealtime()
                val measured = reader.measureCrop() ?: Crop.NONE
                Log.i(TAG, "Book $bookId: margins measured in ${SystemClock.elapsedRealtime() - began} ms: ${measured.encode()}")
                fixedSettings.setAutoCrop(bookId, measured)
                measured
            }
            crop to true
        }
    }

    /** What the crop editor works on; null for a book of text. */
    fun cropSource(): CropSource? {
        val reader = fixed ?: return null
        return object : CropSource {
            override val pageCount = reader.document.pageCount
            override val currentPage = screen?.page ?: 0
            override fun startingCrop(): Crop =
                fixedSettings.manualCrop(bookId) ?: fixedSettings.autoCrop(bookId)?.takeIf { it != Crop.NONE } ?: Crop.NONE
            override suspend fun picture(index: Int, width: Int, height: Int): Bitmap? = try {
                withContext(worker) { reader.picture(index, width, height, appearance.tone.let { ToneMap(it.background, it.text) }) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                errorLog.log("Drawing page $index of book $bookId for cropping failed", e)
                null
            }
        }
    }

    /** The crop set by hand, from now on. */
    fun setManualCrop(crop: Crop) {
        fixedSettings.setManualCrop(bookId, crop)
        _cropMode.value = CropMode.MANUAL
        fixedSettings.setCropMode(bookId, CropMode.MANUAL)
        relayout()
    }

    fun setCropMode(mode: CropMode) {
        if (_cropMode.value == mode) return
        _cropMode.value = mode
        fixedSettings.setCropMode(bookId, mode)
        relayout()
    }

    // --- Scrolling ---

    /** How far past the end of the book the strip is pulled, pixels: the end block comes up from below. */
    private var tail = 0f

    /** How much of the end block is in sight while it is pulled up, from 0 to 1. */
    private val _endReveal = MutableStateFlow(0f)
    val endReveal: StateFlow<Float> = _endReveal.asStateFlow()

    /** Whether the book is shown scrolling: only the menu zone then answers taps. */
    private val _scrolling = MutableStateFlow(false)
    val scrolling: StateFlow<Boolean> = _scrolling.asStateFlow()

    private val ribbonPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val breakPaint = Paint()
    private val ribbonSource = Rect()
    private val ribbonTarget = RectF()

    /** Parts being drawn for the strip, so a part is not asked for twice. */
    private val stripsInFlight = HashSet<Int>()
    private var stripsJob: Job? = null

    private fun setTail(value: Float) {
        tail = value
        val height = tailHeight()
        _endReveal.value = if (height > 0) (value / height).coerceIn(0f, 1f) else 0f
    }

    /** The height the end block rises through: the text area, or the frame of a fixed-layout book. */
    private fun tailHeight(): Int = if (fixed != null) placed?.frame?.height ?: 0 else frame?.height ?: 0

    // --- Scrolling a book of text ---

    /** The strip of a book of text being scrolled; null when its pages are turned. */
    private var ribbon: TextRibbon? = null

    /** Puts the current page, or the strip, on [view]. */
    private fun showText(view: PageView) {
        val r = ribbon
        _scrolling.value = r != null
        view.scrollMode = r != null
        if (r != null) {
            view.ribbon = ::drawTextRibbon
            view.showRibbon()
        } else {
            view.ribbon = null
            currentPage()?.let { view.showPage(it, animate = false) }
        }
    }

    private fun drawTextRibbon(canvas: Canvas) {
        val r = ribbon ?: return
        val pages = pages ?: return
        val renderer = renderer ?: return
        val frame = frame ?: return
        canvas.save()
        // Lines come and go at the edges of the text area, not under a camera cutout or the corners.
        canvas.clipRect(0f, frame.top.toFloat(), canvas.width.toFloat(), (frame.top + frame.height).toFloat())
        for ((ref, y) in r.visible()) renderer.draw(canvas, pages.page(ref), frame.left.toFloat(), frame.top + y - tail, appearance.tone.text)
        canvas.restore()
    }

    override fun onTapNote(x: Float, y: Float, reach: Float): Boolean {
        val r = ribbon ?: return false
        val pages = pages ?: return false
        val frame = frame ?: return false
        for ((ref, top) in r.visible()) {
            val pageTop = frame.top + top - tail
            if (y < pageTop - reach || y > pageTop + r.height(ref) + reach) continue
            val note = pages.page(ref).noteAt(x - frame.left, y - pageTop, reach) ?: continue
            onNote(note)
            return true
        }
        return false
    }

    private fun scrollText(dy: Float) {
        val r = ribbon ?: return
        if (_atEnd.value) return
        var d = dy
        if (tail > 0f && d < 0f) {
            val take = minOf(tail, -d)
            setTail(tail - take)
            d += take
        }
        if (d > 0f && r.isAtEnd()) {
            setTail(minOf(tailHeight().toFloat(), tail + d))
            d = 0f
        }
        if (d != 0f) r.scrollBy(d)
        if (current != r.ref) {
            current = r.ref
            prefetchAround(r.ref)
        }
        view?.invalidate()
    }

    private fun scrollTextEnd() {
        val r = ribbon ?: return
        val book = book ?: return
        if (tail > 0f) {
            if (tail >= tailHeight() * END_SNAP) {
                setTail(tailHeight().toFloat())
                _atEnd.value = true
                library.savePosition(bookId, r.position(), 1f)
                return
            }
            setTail(0f)
            view?.invalidate()
        }
        val at = r.position()
        position = at
        library.savePosition(bookId, at, book.progress(at))
    }

    /** Puts the current layout on [view]: the strip, or the drawn screen [bitmap]. */
    private fun showFixedOn(view: PageView, bitmap: Bitmap?) {
        val scrolling = placed?.layout?.mode == FixedMode.SCROLL
        _scrolling.value = scrolling
        view.scrollMode = scrolling
        if (scrolling) {
            view.ribbon = ::drawRibbon
            view.showRibbon()
            requestStrips()
        } else {
            view.ribbon = null
            (bitmap ?: fixedBitmap())?.let { view.showImage(it, animate = false) }
        }
    }

    /** The strip as it stands: each part on screen from its drawn whole; a part not drawn yet is left empty. */
    private fun drawRibbon(canvas: Canvas) {
        val reader = fixed ?: return
        val placed = placed ?: return
        val current = screen ?: return
        for (piece in current.pieces) {
            val bitmap = reader.stripCached(placed, piece.part) ?: continue
            val c = placed.layout.partRect(piece.part)
            val top = ((piece.source.top - c.top) * piece.scale).roundToInt().coerceIn(0, bitmap.height)
            val bottom = ((piece.source.bottom - c.top) * piece.scale).roundToInt().coerceIn(top, bitmap.height)
            if (bottom <= top) continue
            ribbonSource.set(0, top, bitmap.width, bottom)
            val y = placed.frame.top + piece.y - tail
            ribbonTarget.set(placed.frame.left.toFloat(), y, (placed.frame.left + bitmap.width).toFloat(), y + (bottom - top))
            canvas.drawBitmap(bitmap, ribbonSource, ribbonTarget, ribbonPaint)
        }
        // Between pages, a band a little darker than the paper: where one page ends is in sight.
        breakPaint.color = reader.breakColor
        if (breakPaint.color != 0) {
            val left = placed.frame.left.toFloat()
            for (y in placed.layout.breaks(current)) {
                val top = placed.frame.top + y - tail
                canvas.drawRect(left, top, left + placed.frame.width, top + placed.layout.gap, breakPaint)
            }
        }
    }

    /** The parts on screen and a screen's worth each way, drawn in the background if they are not yet. */
    private fun requestStrips() {
        val reader = fixed ?: return
        val placed = placed ?: return
        val current = screen ?: return
        val generation = generation
        // One at a time; the next move asks again for what is still missing.
        if (stripsJob?.isActive == true) return
        run {
            stripsJob = scope.launch(worker) {
                val layout = placed.layout
                val near = buildList {
                    current.pieces.forEach { add(it.part) }
                    layout.scrollBy(current, layout.height.toFloat()).pieces.forEach { add(it.part) }
                    layout.scrollBy(current, -layout.height.toFloat()).pieces.forEach { add(it.part) }
                }.distinct()
                for (part in near) {
                    if (generation != this@ReaderController.generation) return@launch
                    if (reader.stripCached(placed, part) != null) continue
                    synchronized(stripsInFlight) { if (!stripsInFlight.add(part)) continue }
                    try {
                        reader.strip(placed, part)
                    } finally {
                        synchronized(stripsInFlight) { stripsInFlight.remove(part) }
                    }
                    view?.postInvalidate()
                }
            }
        }
    }

    override fun onScroll(dy: Float) {
        if (fixed == null) {
            scrollText(dy)
            return
        }
        val placed = placed ?: return
        var current = screen ?: return
        if (_atEnd.value) return
        var d = dy
        // Back from past the end first, then up the book.
        if (tail > 0f && d < 0f) {
            val take = minOf(tail, -d)
            setTail(tail - take)
            d += take
        }
        if (d > 0f && placed.layout.isAtEnd(current)) {
            setTail(minOf(placed.frame.height.toFloat(), tail + d))
            d = 0f
        }
        if (d != 0f) current = placed.layout.scrollBy(current, d)
        screen = current
        view?.invalidate()
        requestStrips()
    }

    override fun onScrollEnd() {
        if (fixed == null) {
            scrollTextEnd()
            return
        }
        val placed = placed ?: return
        val current = screen ?: return
        val reader = fixed ?: return
        requestStrips()
        if (tail > 0f) {
            if (tail >= placed.frame.height * END_SNAP) {
                // Pulled far enough: the end of the book, read in full.
                setTail(placed.frame.height.toFloat())
                _atEnd.value = true
                library.savePosition(bookId, reader.positionOf(placed.layout, current), 1f)
                return
            }
            setTail(0f)
            view?.invalidate()
        }
        val book = book ?: return
        val at = reader.positionOf(placed.layout, current)
        position = at
        library.savePosition(bookId, at, book.progress(at))
    }

    private fun turnFixed(forward: Boolean) {
        if (placed?.layout?.mode == FixedMode.SCROLL) {
            // The volume keys and the screen reader's actions: a glide of the usual step.
            val height = placed?.frame?.height ?: return
            view?.glide((if (forward) 1 else -1) * height * FixedLayout.STEP)
            return
        }
        val reader = fixed ?: return
        val placed = placed ?: return
        val current = screen ?: return
        val target = if (forward) placed.layout.next(current) else placed.layout.previous(current)
        if (target == null) {
            if (forward) {
                _atEnd.value = true
                val end = reader.positionOf(placed.layout, current)
                library.savePosition(bookId, end, 1f)
            }
            return
        }
        val ready = reader.cached(placed, target)
        if (ready != null) {
            showFixed(reader, target, ready, animate = true)
            return
        }
        offMainThread("Drawing page ${target.page}") { generation ->
            val bitmap = withContext(worker) { reader.draw(placed, target) }
            if (generation == this@ReaderController.generation) showFixed(reader, target, bitmap, animate = true)
        }
    }

    private fun jumpFixed(target: Position, remember: Boolean) {
        val reader = fixed ?: return
        val placed = placed ?: return
        if (remember) returnTo = here()
        _atEnd.value = false
        setTail(0f)
        pendingJump = target
        offMainThread("Jumping to page ${target.chapter}") { generation ->
            try {
                val scrolling = placed.layout.mode == FixedMode.SCROLL
                val (found, bitmap) = withContext(worker) {
                    val found = reader.find(placed.layout, target)
                    if (scrolling) {
                        found.pieces.forEach { reader.strip(placed, it.part) }
                        found to null
                    } else {
                        found to reader.draw(placed, found)
                    }
                }
                if (generation != this@ReaderController.generation) return@offMainThread
                if (bitmap != null) {
                    showFixed(reader, found, bitmap, animate = false)
                } else {
                    screen = found
                    view?.invalidate()
                    onScrollEnd()
                    requestStrips()
                }
            } finally {
                if (pendingJump == target) pendingJump = null
            }
        }
    }

    private fun showFixed(reader: FixedReader, target: FixedScreen, bitmap: Bitmap, animate: Boolean) {
        screen = target
        view?.showImage(bitmap, animate)
        val book = book ?: return
        val at = reader.positionOf(placed?.layout ?: return, target)
        position = at
        library.savePosition(bookId, at, book.progress(at))
        prefetchFixed()
    }

    /** The next screen and the previous one, drawn ahead so a turn is instant. */
    private fun prefetchFixed() {
        val reader = fixed ?: return
        val placed = placed ?: return
        if (placed.layout.mode == FixedMode.SCROLL) {
            requestStrips()
            return
        }
        val current = screen ?: return
        val generation = generation
        prefetchJob?.cancel()
        prefetchJob = scope.launch(worker) {
            placed.layout.next(current)?.let { if (generation == this@ReaderController.generation) reader.draw(placed, it) }
            placed.layout.previous(current)?.let { if (generation == this@ReaderController.generation) reader.draw(placed, it) }
        }
    }

    /**
     * The text area: the margins, pushed in where the camera cutout or a rounded screen corner
     * would cover a line.
     */
    private fun textFrame(viewport: Viewport, appearance: Appearance): Frame {
        val density = resources.displayMetrics.density
        fun dp(value: Int) = (value * density).roundToInt()
        val gap = dp(CUTOUT_GAP_DP)
        val side = dp(appearance.margins.sideDp)
        val vertical = dp(appearance.margins.verticalDp)
        val left = maxOf(side, viewport.cutoutLeft + gap)
        val right = maxOf(side, viewport.cutoutRight + gap)
        var top = maxOf(vertical, viewport.cutoutTop + gap)
        var bottom = maxOf(vertical, viewport.cutoutBottom + gap)
        // A corner of radius r cuts the square [0, r]²: the text box corner must stay inside its arc.
        fun clearance(radius: Int, inset: Int): Int {
            if (radius <= 0 || inset >= radius) return 0
            val dx = (radius - inset).toDouble()
            return (radius - sqrt(radius.toDouble() * radius - dx * dx)).roundToInt() + gap / 2
        }
        top = maxOf(top, clearance(viewport.cornerTop, minOf(left, right)))
        bottom = maxOf(bottom, clearance(viewport.cornerBottom, minOf(left, right)))
        // Lines no longer than a book's: in landscape or on a tablet the column narrows and centres.
        val measure = (textSizePx(appearance) * MAX_MEASURE_EM).roundToInt()
        val excess = viewport.width - left - right - measure
        val left2 = if (excess > 0) left + excess / 2 else left
        val right2 = if (excess > 0) right + excess - excess / 2 else right
        return Frame(left2, top, (viewport.width - left2 - right2).coerceAtLeast(1), (viewport.height - top - bottom).coerceAtLeast(1))
    }

    /**
     * The frame moved down by half of what a full page of body text leaves empty: the height not
     * filled by a whole line, plus the spacing under the last line. Otherwise all of it gathers
     * under the text and the bottom margin looks twice the top one. Pagination keeps the full
     * height; the text never reaches past it.
     */
    private fun balanced(frame: Frame, measurer: AndroidBlockMeasurer): Frame {
        val slack = frame.height % measurer.lineHeight
        return Frame(frame.left, frame.top + (slack + measurer.lastLineDeficit) / 2, frame.width, frame.height)
    }

    private fun fail(message: String, e: Exception) {
        errorLog.log(message, e)
        _state.value = ReaderState.Failed(e)
    }

    private class Frame(val left: Int, val top: Int, val width: Int, val height: Int)

    private class Layout(val frame: Frame, val settings: LayoutSettings, val pages: BookPages, val ref: PageRef, val renderer: PageRenderer)

    private companion object {
        const val TAG = "Reader"
        const val CUTOUT_GAP_DP = 8
        const val KEEP_PAGE_MAPS = 4
        /** Widest text column, in ems of the body text: about 70 characters, as in printed books. */
        const val MAX_MEASURE_EM = 36f
        const val MAX_CHAPTER_MARKS = 40
        const val SNIPPET_LENGTH = 90
        const val MAX_SEARCH_HITS = 300
        /** Between pages of a fixed-layout book shown as one strip. */
        const val FIXED_GAP_DP = 6

        /** How far the band between pages goes from the paper towards the text. */
        const val BREAK_SHADE = 0.18f
        /** Pulled past the end by this share of the screen, the end block comes up the rest of the way. */
        const val END_SNAP = 0.4f
        /** Empty space after a chapter on the scrolling strip, in text sizes. */
        const val CHAPTER_GAP_LINES = 4f
    }
}
