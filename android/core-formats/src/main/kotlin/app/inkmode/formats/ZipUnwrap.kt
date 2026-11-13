package app.inkmode.formats

import java.io.File
import java.util.zip.ZipFile

/**
 * A book sent zipped: an EPUB, a DOCX, an HTML page or a TXT inside a ZIP of its own, as mail and
 * messengers often do. FB2.ZIP needs none of this, [Fb2Parser] reads it in place.
 */
object ZipUnwrap {

    private val BOOK_EXTENSIONS = setOf("epub", "fb2", "docx", "odt", "rtf", "mobi", "azw3", "html", "htm", "xhtml", "txt", "md")

    /**
     * When [file] is a ZIP that is not a book itself and holds exactly one book file, extracts that
     * file into [target] and returns its name inside the archive; otherwise null and [target] is untouched.
     */
    fun unwrap(file: File, target: File): String? {
        val isZip = file.inputStream().use { BookParser.isZip(it.readUpTo(4)) }
        if (!isZip) return null
        return try {
            ZipFile(file).use { zip ->
                if (zip.getEntry(EpubParser.CONTAINER_PATH) != null || zip.getEntry(DocxParser.DOCUMENT_PATH) != null || OdtParser.isOdt(zip)) return null
                if (Fb2Parser.fb2Entry(zip) != null) return null
                val books = zip.entries().asSequence().filter { entry ->
                    val name = entry.name.substringAfterLast('/')
                    !entry.isDirectory && !entry.name.startsWith("__MACOSX/") && !name.startsWith('.') &&
                        name.substringAfterLast('.', "").lowercase() in BOOK_EXTENSIONS
                }.toList()
                val entry = books.singleOrNull() ?: return null
                zip.getInputStream(entry).use { input ->
                    LimitedInputStream(input, Limits.TXT_BYTES, entry.name).use { limited ->
                        target.outputStream().use { limited.copyTo(it) }
                    }
                }
                entry.name.substringAfterLast('/')
            }
        } catch (e: BookParseException) {
            target.delete()
            throw e
        } catch (e: java.util.zip.ZipException) {
            null
        }
    }
}
