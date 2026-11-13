package app.inkmode.fixed

import android.graphics.Bitmap
import app.inkmode.model.PageSize
import com.artifex.mupdf.fitz.Document
import com.artifex.mupdf.fitz.Font
import com.artifex.mupdf.fitz.Image
import com.artifex.mupdf.fitz.Matrix
import com.artifex.mupdf.fitz.Outline
import com.artifex.mupdf.fitz.Page
import com.artifex.mupdf.fitz.Point
import com.artifex.mupdf.fitz.Quad
import com.artifex.mupdf.fitz.Rect
import com.artifex.mupdf.fitz.StructuredTextWalker
import com.artifex.mupdf.fitz.android.AndroidDrawDevice
import java.io.File

/**
 * A PDF opened by MuPDF. One document is not safe to use from two threads at once, so every call
 * holds its lock; pages recently drawn are kept open, since a page is drawn screen by screen.
 */
internal class MupdfDocument private constructor(private val doc: Document) : FixedPages {

    private val lock = Any()
    private val sizes = arrayOfNulls<PageSize>(doc.countPages())
    private val open = object : LinkedHashMap<Int, Page>(OPEN_PAGES, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, Page>): Boolean {
            if (size <= OPEN_PAGES) return false
            eldest.value.destroy()
            return true
        }
    }
    private var closed = false

    override val pageCount: Int = sizes.size

    override fun pageSize(index: Int): PageSize {
        sizes[index]?.let { return it }
        return synchronized(lock) {
            val bounds = page(index).bounds
            PageSize(bounds.x1 - bounds.x0, bounds.y1 - bounds.y0).also { sizes[index] = it }
        }
    }

    override fun render(page: Int, target: Bitmap, scale: Float, x: Float, y: Float, source: PageRect) {
        synchronized(lock) {
            check(!closed) { "Document closed" }
            val p = page(page)
            val bounds = p.bounds
            // The page point source.(left, top) lands on the bitmap pixel (x, y).
            val ctm = Matrix(scale, 0f, 0f, scale, x - (source.left + bounds.x0) * scale, y - (source.top + bounds.y0) * scale)
            val x0 = x.toInt().coerceIn(0, target.width)
            val y0 = y.toInt().coerceIn(0, target.height)
            val x1 = (x + source.width * scale + 0.5f).toInt().coerceIn(x0, target.width)
            val y1 = (y + source.height * scale + 0.5f).toInt().coerceIn(y0, target.height)
            if (x1 <= x0 || y1 <= y0) return
            val device = AndroidDrawDevice(target, 0, 0, x0, y0, x1, y1, true)
            try {
                p.run(device, ctm, null)
                device.close()
            } finally {
                device.destroy()
            }
        }
    }

    override fun outline(): List<FixedOutline> = synchronized(lock) {
        val out = mutableListOf<FixedOutline>()
        fun walk(items: Array<Outline>?, level: Int) {
            for (item in items ?: return) {
                val title = item.title?.trim().orEmpty()
                val target = runCatching { doc.resolveLinkDestination(item) }.getOrNull()
                val page = target?.let { runCatching { doc.pageNumberFromLocation(it) }.getOrNull() } ?: -1
                if (title.isNotEmpty() && page in 0 until pageCount) {
                    val y = if (target!!.hasY() && !target.y.isNaN()) target.y.coerceAtLeast(0f) else 0f
                    out += FixedOutline(title, page, y, level)
                }
                walk(item.down, level + 1)
            }
        }
        walk(runCatching { doc.loadOutline() }.getOrNull(), 0)
        out
    }

    /** Pictures of recently asked pages: finding them reads the page's content once more. */
    private val pictures = object : LinkedHashMap<Int, List<PageRect>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, List<PageRect>>) = size > KEEP_PICTURES
    }

    override fun images(page: Int): List<PageRect> = synchronized(lock) {
        pictures[page]?.let { return it }
        check(!closed) { "Document closed" }
        val p = page(page)
        val bounds = p.bounds
        val found = mutableListOf<PageRect>()
        val text = p.toStructuredText("preserve-images")
        try {
            text.walk(object : StructuredTextWalker {
                override fun onImageBlock(bbox: Rect, transform: Matrix?, image: Image?) {
                    found += PageRect(bbox.x0 - bounds.x0, bbox.y0 - bounds.y0, bbox.x1 - bounds.x0, bbox.y1 - bounds.y0)
                }
                override fun beginTextBlock(bbox: Rect?, justification: Int) = Unit
                override fun endTextBlock() = Unit
                override fun beginLine(bbox: Rect?, wmode: Int, dir: Point?) = Unit
                override fun endLine() = Unit
                override fun onChar(c: Int, origin: Point?, font: Font?, size: Float, quad: Quad?, argb: Int, flags: Int, bidi: Int) = Unit
                override fun beginStruct(standard: String?, raw: String?, index: Int) = Unit
                override fun endStruct() = Unit
                override fun onVector(bbox: Rect?, info: StructuredTextWalker.VectorInfo?, argb: Int) = Unit
            })
        } finally {
            text.destroy()
        }
        pictures[page] = found
        found
    }

    override fun lines(page: Int): List<PageLine> = synchronized(lock) {
        check(!closed) { "Document closed" }
        val p = page(page)
        val bounds = p.bounds
        val out = mutableListOf<PageLine>()
        val text = p.toStructuredText()
        try {
            val line = StringBuilder()
            var top = 0f
            text.walk(object : StructuredTextWalker {
                override fun onImageBlock(bbox: Rect?, transform: Matrix?, image: Image?) = Unit
                override fun beginTextBlock(bbox: Rect?, justification: Int) = Unit
                override fun endTextBlock() = Unit
                override fun beginLine(bbox: Rect, wmode: Int, dir: Point?) {
                    line.setLength(0)
                    top = bbox.y0 - bounds.y0
                }
                override fun endLine() {
                    val s = line.toString().trim()
                    if (s.isNotEmpty()) out += PageLine(s, top)
                }
                override fun onChar(c: Int, origin: Point?, font: Font?, size: Float, quad: Quad?, argb: Int, flags: Int, bidi: Int) {
                    line.appendCodePoint(c)
                }
                override fun beginStruct(standard: String?, raw: String?, index: Int) = Unit
                override fun endStruct() = Unit
                override fun onVector(bbox: Rect?, info: StructuredTextWalker.VectorInfo?, argb: Int) = Unit
            })
        } finally {
            text.destroy()
        }
        out
    }

    override fun metadata(key: String): String? = synchronized(lock) {
        runCatching { doc.getMetaData(key) }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }
    }

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            open.values.forEach { it.destroy() }
            open.clear()
            doc.destroy()
        }
    }

    private fun page(index: Int): Page = open.getOrPut(index) { doc.loadPage(index) }

    companion object {
        private const val OPEN_PAGES = 4
        private const val KEEP_PICTURES = 16

        fun open(file: File): MupdfDocument {
            val doc = try {
                Document.openDocument(file.path)
            } catch (e: RuntimeException) {
                throw FixedOpenException("MuPDF could not open the file", e)
            }
            if (doc.needsPassword()) {
                doc.destroy()
                throw FixedPasswordException()
            }
            if (doc.countPages() <= 0) {
                doc.destroy()
                throw FixedOpenException("The document has no pages")
            }
            return MupdfDocument(doc)
        }
    }
}
