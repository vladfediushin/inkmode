package app.inkmode.reader

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import app.inkmode.fixed.Box
import app.inkmode.fixed.Crop
import app.inkmode.fixed.FixedLayout
import app.inkmode.fixed.Margins
import app.inkmode.fixed.FixedMode
import app.inkmode.fixed.FixedPages
import app.inkmode.fixed.FixedScreen
import app.inkmode.fixed.PageRect
import app.inkmode.fixed.Piece
import app.inkmode.fixed.PixelRect
import app.inkmode.fixed.ToneMap
import app.inkmode.model.FIXED_PAGE_UNITS
import app.inkmode.model.Position
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * Screens of a fixed-layout book: where they are and what they look like. Drawing a screen takes
 * a while, so the ones around the reader are drawn ahead and kept; everything here except
 * [cached] runs on the reader's worker.
 */
internal class FixedReader(val document: FixedPages) {

    /** Screens drawn, the most recent last; a few, each the size of the window. */
    private val drawn = object : LinkedHashMap<Key, Bitmap>(KEEP + 1, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, Bitmap>) = size > KEEP
    }

    private data class Key(val layout: FixedLayout, val screen: FixedScreen, val tone: ToneMap?)

    /** The colours screens are drawn in; null for the page as it is. */
    @Volatile var tone: ToneMap? = null

    /** The colour of the band between two pages in the strip; transparent leaves the gap blank. */
    @Volatile var breakColor: Int = 0

    /** The screens of [viewport] in [mode]: the page fills the window, clear of a camera cutout. */
    fun layout(viewport: Viewport, mode: FixedMode, gapPx: Float, crop: Crop?, perPage: Boolean, columns: Boolean): Placed {
        val frame = Frame(
            left = viewport.cutoutLeft,
            top = viewport.cutoutTop,
            width = (viewport.width - viewport.cutoutLeft - viewport.cutoutRight).coerceAtLeast(1),
            height = (viewport.height - viewport.cutoutTop - viewport.cutoutBottom).coerceAtLeast(1),
        )
        val layout = if (columns) {
            FixedLayout(document.pageCount * 2, { column(it / 2, it % 2, crop, perPage) }, frame.width, frame.height, mode, gapPx, pageOf = { it / 2 }, columns = true)
        } else {
            FixedLayout(document.pageCount, { content(it, crop, perPage) }, frame.width, frame.height, mode, gapPx)
        }
        return Placed(layout, frame, viewport.width, viewport.height)
    }

    /** Content of each page measured so far; [BLANK] for a page without any. */
    private val measured = arrayOfNulls<Box>(document.pageCount)

    /** Pages measured so far that are a picture rather than print: covers, plates. */
    private val pictures = BooleanArray(document.pageCount)

    /** Where each page measured so far divides into two columns, as a share of its width; NaN for one column. */
    private val splits = FloatArray(document.pageCount) { Float.NaN }

    /** Where page [index] divides into columns, in points from its left; null for a page of one. */
    private fun split(index: Int): Float? {
        measure(index)
        val share = splits[index].takeIf { !it.isNaN() } ?: return null
        return share * document.pageSize(index).width
    }

    /**
     * Column [column] of page [index]: its left or right half at the gutter, inside the crop; the
     * whole page as the first column, and no second, when the page has one column.
     */
    private fun column(index: Int, column: Int, crop: Crop?, perPage: Boolean): PageRect? {
        val whole = content(index, crop, perPage)
        val at = split(index)?.takeIf { it > whole.left + whole.width * 0.2f && it < whole.right - whole.width * 0.2f }
            ?: return if (column == 0) whole else null
        return if (column == 0) whole.copy(right = at) else whole.copy(left = at)
    }

    /**
     * What of page [index] is shown: all of it without a [crop]. With [perPage], a page whose own
     * content reaches past the crop (a wide table, a picture in the margin) is shown as far as it
     * reaches; the others keep the same crop, so the text keeps its size from page to page.
     */
    private fun content(index: Int, crop: Crop?, perPage: Boolean): PageRect {
        val size = document.pageSize(index)
        val width = size.width.coerceAtLeast(1f)
        val height = size.height.coerceAtLeast(1f)
        val crop = crop ?: return PageRect(0f, 0f, width, height)
        // A cover or a plate is shown whole whatever the crop: it has no margins to lose.
        measure(index)
        if (pictures[index]) return PageRect(0f, 0f, width, height)
        var box = crop.of(index)
        if (perPage) {
            val own = measure(index)
            if (own != null && own !== BLANK) box = box.union(Margins.padded(own))
        }
        return box.on(width, height)
    }

    /** The margins of a sample of pages, odd and even apart: one crop for the whole book. */
    fun measureCrop(): Crop? {
        val boxes = Margins.sample(document.pageCount).mapNotNull { index ->
            measure(index)?.takeIf { it !== BLANK && !pictures[index] }?.let { index to it }
        }
        val odd = Margins.combine(boxes.filter { it.first % 2 == 0 }.map { it.second })
        val even = Margins.combine(boxes.filter { it.first % 2 == 1 }.map { it.second })
        if (odd == null && even == null) return null
        return Crop(odd ?: even!!, even ?: odd!!)
    }

    /** The content of page [index], drawn small and looked at; [BLANK] when it has none. */
    private fun measure(index: Int): Box? {
        measured[index]?.let { return it }
        val size = document.pageSize(index)
        if (size.width <= 0f || size.height <= 0f) return null
        val scale = Margins.MEASURE_WIDTH / size.width
        val w = Margins.MEASURE_WIDTH
        val h = (size.height * scale).roundToInt().coerceIn(1, w * 4)
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val box = try {
            document.render(index, bitmap, scale, 0f, 0f, PageRect(0f, 0f, size.width, size.height))
            val pixels = IntArray(w * h)
            bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
            if (Margins.isPicture(pixels, w)) {
                // A cover or a plate: whole, never cropped, and not counted in the book's margins.
                pictures[index] = true
                Box.WHOLE
            } else {
                val box = Margins.content(pixels, w, h)
                if (box != null) Margins.split(pixels, w, h, box)?.let { splits[index] = it }
                box ?: BLANK
            }
        } finally {
            bitmap.recycle()
        }
        measured[index] = box
        return box
    }

    /**
     * The screen at [position]. Its offset is how far down the page the screen starts; on a page
     * read by columns, how far through the page in reading order: the left column is the first
     * half, the right one the second.
     */
    fun find(layout: FixedLayout, position: Position): FixedScreen {
        val page = position.chapter.coerceIn(0, document.pageCount - 1)
        val height = document.pageSize(page).height
        val share = position.offset.toFloat() / FIXED_PAGE_UNITS
        if (!layout.columns) return layout.find(page, share * height)
        if (split(page) == null) return layout.find(page * 2, share * height)
        val column = if (share >= 0.5f) 1 else 0
        return layout.find(page * 2 + column, (share * 2 - column) * height)
    }

    fun positionOf(layout: FixedLayout, screen: FixedScreen): Position {
        val page = if (layout.columns) screen.part / 2 else screen.part
        val height = document.pageSize(page).height
        var share = if (height > 0f) screen.top / height else 0f
        if (layout.columns && split(page) != null) share = (share + screen.part % 2) / 2
        val offset = (share * FIXED_PAGE_UNITS).roundToInt()
        return Position(page, 0, offset.coerceIn(0, FIXED_PAGE_UNITS - 1))
    }

    /** [screen] drawn, from what is kept when it is there. */
    fun draw(placed: Placed, screen: FixedScreen): Bitmap {
        cached(placed, screen)?.let { return it }
        val tone = tone
        val bitmap = Bitmap.createBitmap(placed.width, placed.height, Bitmap.Config.ARGB_8888)
        for (piece in screen.pieces) {
            document.render(piece.page, bitmap, piece.scale, placed.frame.left + piece.x, placed.frame.top + piece.y, piece.source)
        }
        if (tone != null && !tone.isIdentity) toned(bitmap, placed.frame.left, placed.frame.top, screen.pieces, tone)
        val breaks = placed.layout.breaks(screen)
        if (breaks.isNotEmpty() && breakColor != 0) {
            val canvas = Canvas(bitmap)
            val paint = Paint().apply { color = breakColor }
            val left = placed.frame.left.toFloat()
            for (y in breaks) {
                val top = placed.frame.top + y
                canvas.drawRect(left, top, left + placed.frame.width, top + placed.layout.gap, paint)
            }
        }
        synchronized(drawn) { drawn[Key(placed.layout, screen, tone)] = bitmap }
        return bitmap
    }

    /** [bitmap] in the colours of [tone], its colour pictures left as they are. */
    private fun toned(bitmap: Bitmap, left: Int, top: Int, pieces: List<Piece>, tone: ToneMap) {
        val width = bitmap.width
        val pixels = IntArray(width * bitmap.height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, bitmap.height)
        val areas = mutableListOf<PixelRect>()
        val keep = mutableListOf<PixelRect>()
        val paper = mutableListOf<Int>()
        for (piece in pieces) {
            val x0 = left + piece.x
            val y0 = top + piece.y
            // A pixel wider than the piece each way: engines round its edges their own way, and
            // what lies beyond is transparent and stays so.
            val area = PixelRect(
                (floor(x0).toInt() - 1).coerceIn(0, width), (floor(y0).toInt() - 1).coerceIn(0, bitmap.height),
                (ceil(x0 + piece.source.width * piece.scale).toInt() + 1).coerceIn(0, width),
                (ceil(y0 + piece.source.height * piece.scale).toInt() + 1).coerceIn(0, bitmap.height),
            )
            areas += area
            var white = 255
            // A page's pictures, where they fall on the screen.
            val pageArea = (document.pageSize(piece.page).let { it.width * it.height } * piece.scale * piece.scale).toInt()
            for (image in document.images(piece.page)) {
                val rect = PixelRect(
                    (x0 + (image.left - piece.source.left) * piece.scale).toInt().coerceIn(area.left, area.right),
                    (y0 + (image.top - piece.source.top) * piece.scale).toInt().coerceIn(area.top, area.bottom),
                    (x0 + (image.right - piece.source.left) * piece.scale + 0.5f).toInt().coerceIn(area.left, area.right),
                    (y0 + (image.bottom - piece.source.top) * piece.scale + 0.5f).toInt().coerceIn(area.top, area.bottom),
                )
                // A picture is judged by its whole size on the page, not by the slice of it on this screen.
                val whole = (image.width * image.height * piece.scale * piece.scale).toInt()
                val scan = whole * 2 >= pageArea
                keep += ToneMap.keptParts(pixels, width, rect, if (scan) rect.area else pageArea)
                // A scan's paper is grey: its level counts as white.
                if (scan && rect.area > 0) white = minOf(white, ToneMap.paperLevel(pixels, width, rect))
            }
            paper += white
        }
        tone.apply(pixels, width, areas, keep, paper)
        bitmap.setPixels(pixels, 0, width, 0, 0, width, bitmap.height)
    }

    /** Page [index] whole, fitted in [width] × [height], in the colours of [tone]. */
    fun picture(index: Int, width: Int, height: Int, tone: ToneMap?): Bitmap {
        val size = document.pageSize(index)
        val scale = minOf(width / size.width, height / size.height)
        val bitmap = Bitmap.createBitmap((size.width * scale).roundToInt().coerceAtLeast(1), (size.height * scale).roundToInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val source = PageRect(0f, 0f, size.width, size.height)
        document.render(index, bitmap, scale, 0f, 0f, source)
        if (tone != null && !tone.isIdentity) toned(bitmap, 0, 0, listOf(Piece(index, source, 0f, 0f, scale)), tone)
        return bitmap
    }

    /** Parts drawn whole for scrolling, the most recent last; each the width of the window. */
    private val strips = object : LinkedHashMap<StripKey, Bitmap>(KEEP_STRIPS + 1, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<StripKey, Bitmap>) = size > KEEP_STRIPS
    }

    private data class StripKey(val layout: FixedLayout, val part: Int, val tone: ToneMap?)

    /** Part [part] of the strip drawn whole at its scale, from what is kept when it is there. */
    fun strip(placed: Placed, part: Int): Bitmap {
        stripCached(placed, part)?.let { return it }
        val tone = tone
        val layout = placed.layout
        val c = layout.partRect(part)
        val scale = layout.scale(part)
        val page = if (layout.columns) part / 2 else part
        val height = ceil(c.height * scale).toInt().coerceIn(1, MAX_STRIP_HEIGHT)
        val bitmap = Bitmap.createBitmap(placed.frame.width, height, Bitmap.Config.ARGB_8888)
        document.render(page, bitmap, scale, 0f, 0f, c)
        if (tone != null && !tone.isIdentity) toned(bitmap, 0, 0, listOf(Piece(page, c, 0f, 0f, scale, part)), tone)
        synchronized(strips) { strips[StripKey(layout, part, tone)] = bitmap }
        return bitmap
    }

    fun stripCached(placed: Placed, part: Int): Bitmap? = synchronized(strips) { strips[StripKey(placed.layout, part, tone)] }

    fun cached(placed: Placed, screen: FixedScreen): Bitmap? = synchronized(drawn) { drawn[Key(placed.layout, screen, tone)] }

    /** Forgets the screens drawn; a new layout or look draws them anew. */
    fun clear() {
        synchronized(drawn) { drawn.clear() }
        synchronized(strips) { strips.clear() }
    }

    fun close() {
        clear()
        document.close()
    }

    class Frame(val left: Int, val top: Int, val width: Int, val height: Int)

    /** A layout on a window of [width] × [height], the pages in [frame] of it. */
    class Placed(val layout: FixedLayout, val frame: Frame, val width: Int, val height: Int)

    private companion object {
        /** Marks a measured page without content. */
        val BLANK = Box(0f, 0f, 0f, 0f)

        /** The screen shown, the next, the previous, and the one fading out. */
        const val KEEP = 4

        /** Parts kept drawn for scrolling: those on screen and a couple each way. */
        const val KEEP_STRIPS = 6

        /** A part taller than this is drawn cut off: no page is that long at the width of a phone. */
        const val MAX_STRIP_HEIGHT = 16_000
    }
}
