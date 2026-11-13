package app.inkmode.fixed

import android.graphics.Bitmap
import app.inkmode.model.PageSize
import java.io.File
import kotlin.math.roundToInt

/** DjVuLibre through JNI (`djvu_jni.cpp`). Handles are native pointers; 0 is failure. */
internal object DjvuNative {
    init {
        System.loadLibrary("djvu_jni")
    }

    @JvmStatic external fun open(path: String): Long
    @JvmStatic external fun close(doc: Long)
    @JvmStatic external fun pageCount(doc: Long): Int
    @JvmStatic external fun pageInfo(doc: Long, page: Int): IntArray?
    @JvmStatic external fun openPage(doc: Long, page: Int): Long
    @JvmStatic external fun closePage(page: Long)
    @JvmStatic external fun render(page: Long, bitmap: Bitmap, pageW: Int, pageH: Int, x: Int, y: Int, w: Int, h: Int, dstX: Int, dstY: Int): Boolean
    @JvmStatic external fun outline(doc: Long): Array<String>
    @JvmStatic external fun lines(doc: Long, page: Int): Array<String>
}

/**
 * A DjVu opened by DjVuLibre. Its pages are pictures measured in pixels at a resolution; to the
 * reader they are in points like a PDF's. One call at a time, under the lock; recently decoded
 * pages are kept, since a page is drawn screen by screen.
 */
internal class DjvuDocument private constructor(private var handle: Long) : FixedPages {

    private val lock = Any()
    override val pageCount: Int = DjvuNative.pageCount(handle)
    /** Width, height (pixels) and resolution of each page, as they are asked for. */
    private val infos = arrayOfNulls<IntArray>(pageCount)
    private val open = object : LinkedHashMap<Int, Long>(OPEN_PAGES, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, Long>): Boolean {
            if (size <= OPEN_PAGES) return false
            DjvuNative.closePage(eldest.value)
            return true
        }
    }

    private fun info(index: Int): IntArray {
        infos[index]?.let { return it }
        return synchronized(lock) {
            check(handle != 0L) { "Document closed" }
            (DjvuNative.pageInfo(handle, index) ?: intArrayOf(0, 0, 300)).also { infos[index] = it }
        }
    }

    override fun pageSize(index: Int): PageSize {
        val (w, h, dpi) = info(index)
        return PageSize(w * POINTS_PER_INCH / dpi, h * POINTS_PER_INCH / dpi)
    }

    override fun render(page: Int, target: Bitmap, scale: Float, x: Float, y: Float, source: PageRect) {
        val size = pageSize(page)
        if (size.width <= 0f) return
        synchronized(lock) {
            check(handle != 0L) { "Document closed" }
            val p = open.getOrPut(page) { DjvuNative.openPage(handle, page) }
            if (p == 0L) {
                open.remove(page)
                throw FixedOpenException("Page $page of the DjVu cannot be decoded")
            }
            val pageW = (size.width * scale).roundToInt().coerceAtLeast(1)
            val pageH = (size.height * scale).roundToInt().coerceAtLeast(1)
            // The part of the scaled page that lands inside the bitmap.
            var rx = (source.left * scale).roundToInt()
            var ry = (source.top * scale).roundToInt()
            var dx = x.roundToInt()
            var dy = y.roundToInt()
            var w = (source.width * scale).roundToInt()
            var h = (source.height * scale).roundToInt()
            if (dx < 0) { rx -= dx; w += dx; dx = 0 }
            if (dy < 0) { ry -= dy; h += dy; dy = 0 }
            if (rx < 0) { dx -= rx; w += rx; rx = 0 }
            if (ry < 0) { dy -= ry; h += ry; ry = 0 }
            w = minOf(w, target.width - dx, pageW - rx)
            h = minOf(h, target.height - dy, pageH - ry)
            if (w <= 0 || h <= 0) return
            DjvuNative.render(p, target, pageW, pageH, rx, ry, w, h, dx, dy)
        }
    }

    override fun outline(): List<FixedOutline> = synchronized(lock) {
        check(handle != 0L) { "Document closed" }
        val flat = DjvuNative.outline(handle)
        (0 until flat.size / 3).mapNotNull { i ->
            val level = flat[i * 3].toIntOrNull() ?: return@mapNotNull null
            val page = flat[i * 3 + 1].toIntOrNull()?.takeIf { it in 0 until pageCount } ?: return@mapNotNull null
            val title = flat[i * 3 + 2].trim().takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            FixedOutline(title, page, 0f, level)
        }
    }

    override fun lines(page: Int): List<PageLine> {
        val (_, h, dpi) = info(page)
        val flat = synchronized(lock) {
            check(handle != 0L) { "Document closed" }
            DjvuNative.lines(handle, page)
        }
        // DjVu counts up from the bottom of the page.
        return (0 until flat.size / 2).mapNotNull { i ->
            val top = flat[i * 2].toIntOrNull() ?: return@mapNotNull null
            PageLine(flat[i * 2 + 1], (h - top) * POINTS_PER_INCH / dpi)
        }.sortedBy { it.y }
    }

    /** A DjVu page is one picture: it is toned like a scan. */
    override fun images(page: Int): List<PageRect> {
        val size = pageSize(page)
        return listOf(PageRect(0f, 0f, size.width, size.height))
    }

    override fun metadata(key: String): String? = null

    override fun close() {
        synchronized(lock) {
            if (handle == 0L) return
            open.values.forEach(DjvuNative::closePage)
            open.clear()
            DjvuNative.close(handle)
            handle = 0
        }
    }

    companion object {
        private const val OPEN_PAGES = 3
        private const val POINTS_PER_INCH = 72f

        fun open(file: File): DjvuDocument {
            val handle = try {
                DjvuNative.open(file.path)
            } catch (e: UnsatisfiedLinkError) {
                throw FixedOpenException("The DjVu engine is missing", e)
            }
            if (handle == 0L) throw FixedOpenException("DjVuLibre could not open the file")
            if (DjvuNative.pageCount(handle) <= 0) {
                DjvuNative.close(handle)
                throw FixedOpenException("The document has no pages")
            }
            return DjvuDocument(handle)
        }
    }
}
