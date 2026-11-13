package app.inkmode.fixed

import android.graphics.Bitmap
import app.inkmode.model.Block
import app.inkmode.model.Book
import app.inkmode.model.BookMeta
import app.inkmode.model.Chapter
import app.inkmode.model.FIXED_PAGE_UNITS
import app.inkmode.model.FixedDocument
import app.inkmode.model.Position
import app.inkmode.model.ResourceProvider
import app.inkmode.model.TocEntry
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.roundToInt

/** A fixed-layout document as the reader draws it. */
interface FixedPages : FixedDocument {
    /**
     * Draws [source] of [page] into [target] with its top-left corner at ([x], [y]), [scale]
     * pixels to a point, on white. The rest of [target] is left as it was.
     */
    fun render(page: Int, target: Bitmap, scale: Float, x: Float, y: Float, source: PageRect)

    fun outline(): List<FixedOutline>

    /** The text of page [page] line by line, top to bottom as the file has it; empty for a scan. */
    fun lines(page: Int): List<PageLine>

    /** Where pictures are drawn on page [page], in points from its top-left corner. */
    fun images(page: Int): List<PageRect>

    /** A field of the document information, such as [TITLE]; null when empty. */
    fun metadata(key: String): String?

    companion object {
        const val TITLE = "info:Title"
        const val AUTHOR = "info:Author"
    }
}

/** A line of a page's text, [y] points down the page. */
data class PageLine(val text: String, val y: Float)

/** An entry of the document's own contents: [y] points down [page]. */
data class FixedOutline(val title: String, val page: Int, val y: Float, val level: Int)

/** The file is a fixed-layout document but cannot be opened. */
open class FixedOpenException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** The document is locked with a password. */
class FixedPasswordException : FixedOpenException("The document is protected with a password")

enum class FixedFormat { PDF, DJVU }

/**
 * Fixed-layout books: PDF (MuPDF) and DjVu (DjVuLibre). They are not parsed into text; their pages are drawn by the engine
 * each time the book is open, and the book's chapters are its pages.
 */
object FixedBooks {

    /** The format of [file] when it is a fixed-layout document, by its content. */
    fun detect(file: File): FixedFormat? {
        val head = file.inputStream().use { input ->
            val buffer = ByteArray(HEAD_SIZE)
            var read = 0
            while (read < buffer.size) {
                val n = input.read(buffer, read, buffer.size - read)
                if (n < 0) break
                read += n
            }
            buffer.copyOf(read)
        }
        if (head.size >= DJVU_MAGIC.size && DJVU_MAGIC.indices.all { head[it] == DJVU_MAGIC[it] }) return FixedFormat.DJVU
        // "%PDF-" may come after some junk; readers accept it anywhere in the first kilobyte.
        return if (indexOf(head, PDF_MAGIC) >= 0) FixedFormat.PDF else null
    }

    /** Opens [file] as a book; the caller closes [Book.fixed] when done with it. */
    fun open(file: File, fallbackTitle: String): Book {
        val document: FixedPages = if (detect(file) == FixedFormat.DJVU) DjvuDocument.open(file) else MupdfDocument.open(file)
        try {
            val title = document.metadata(FixedPages.TITLE)?.takeIf(::isRealTitle) ?: fallbackTitle
            val authors = document.metadata(FixedPages.AUTHOR)?.split(AUTHOR_SEPARATORS)?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
            val chapters = List(document.pageCount) { Chapter(null, PAGE_BLOCKS) }
            val toc = document.outline().map { entry ->
                val height = document.pageSize(entry.page).height
                val offset = if (height > 0f) (entry.y / height * FIXED_PAGE_UNITS).roundToInt().coerceIn(0, FIXED_PAGE_UNITS - 1) else 0
                TocEntry(entry.title, Position(entry.page, 0, offset), entry.level)
            }
            return Book(
                meta = BookMeta(title = title, authors = authors, cover = COVER),
                chapters = chapters,
                toc = toc,
                resources = CoverResource(document),
                fixed = document,
            )
        } catch (e: Exception) {
            document.close()
            throw e
        }
    }

    /** Producers often leave a file name or a placeholder in the title field. */
    private fun isRealTitle(title: String): Boolean {
        val lower = title.lowercase()
        return lower !in PLACEHOLDER_TITLES && !FILE_NAME.matches(lower)
    }

    /** The first page drawn small, as the book's cover. */
    private class CoverResource(private val document: FixedPages) : ResourceProvider {
        override fun open(path: String): ByteArray? {
            if (path != COVER) return null
            val size = document.pageSize(0)
            if (size.width <= 0f || size.height <= 0f) return null
            val scale = COVER_HEIGHT / size.height
            val bitmap = Bitmap.createBitmap((size.width * scale).roundToInt().coerceAtLeast(1), COVER_HEIGHT.toInt(), Bitmap.Config.ARGB_8888)
            return try {
                document.render(0, bitmap, scale, 0f, 0f, PageRect(0f, 0f, size.width, size.height))
                ByteArrayOutputStream().use { out ->
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                    out.toByteArray()
                }
            } finally {
                bitmap.recycle()
            }
        }
    }

    private fun indexOf(data: ByteArray, magic: ByteArray): Int {
        outer@ for (i in 0..data.size - magic.size) {
            for (j in magic.indices) if (data[i + j] != magic[j]) continue@outer
            return i
        }
        return -1
    }

    /** The only block of every page's chapter. */
    private val PAGE_BLOCKS = listOf<Block>(Block.FixedPage)
    private const val COVER = "fixed:cover"
    private const val COVER_HEIGHT = 480f
    private const val HEAD_SIZE = 1024
    private val PDF_MAGIC = "%PDF-".toByteArray()
    /** A DjVu file is an IFF "FORM" behind the "AT&T" mark. */
    private val DJVU_MAGIC = "AT&TFORM".toByteArray()
    private val AUTHOR_SEPARATORS = Regex("[;,]| and ")
    private val PLACEHOLDER_TITLES = setOf("untitled", "untitled document", "title", "microsoft word", "document", "без названия")
    private val FILE_NAME = Regex(".*\\.(pdf|docx?|odt|rtf|txt|indd|tex|dvi|ps|qxd|pages)$|^microsoft word - .*")
}
