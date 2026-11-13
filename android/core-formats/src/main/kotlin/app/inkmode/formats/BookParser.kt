package app.inkmode.formats

import app.inkmode.model.Book
import java.io.File
import java.util.zip.ZipFile

/** A supported book file, as told by its content. */
enum class SourceFormat { EPUB, FB2, FB2_ZIP, TXT, HTML, DOCX, RTF, MOBI, ODT, MARKDOWN, DOC }

/** The file is readable, but not in a format the reader supports. */
class UnsupportedFormatException(message: String) : Exception(message)

/** The file claims a supported format but is broken. */
class BookParseException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Entry point for import: detects the format from the content, not the file name, because
 * messengers and browsers often lose the extension or send everything as octet-stream.
 */
object BookParser {

    fun parse(file: File, fileName: String = file.name): Book {
        val title = titleFromFileName(fileName)
        return try {
            when (detect(file, fileName)) {
                SourceFormat.EPUB -> EpubParser.parse(file, title)
                SourceFormat.FB2, SourceFormat.FB2_ZIP -> Fb2Parser.parse(file, title)
                SourceFormat.TXT -> TxtParser.parse(TextDecoder.decode(readText(file)), title)
                SourceFormat.HTML -> HtmlParser.parse(file, title)
                SourceFormat.DOCX -> DocxParser.parse(file, title)
                SourceFormat.RTF -> RtfParser.parse(file, title)
                SourceFormat.MOBI -> MobiParser.parse(file, title)
                SourceFormat.ODT -> OdtParser.parse(file, title)
                SourceFormat.DOC -> DocParser.parse(file, title)
                SourceFormat.MARKDOWN -> MarkdownParser.parse(TextDecoder.decode(readText(file)), title)
            }
        } catch (e: OutOfMemoryError) {
            // Reads are bounded, but a book within the limits may still not fit a small heap.
            throw BookParseException("Not enough memory to open the book", e)
        }
    }

    /** Text files this large are logs or dumps rather than books, and would not fit in memory. */
    private fun readText(file: File): ByteArray {
        if (file.length() > Limits.TXT_BYTES) throw UnsupportedFormatException("Text file is larger than ${Limits.TXT_BYTES / (1024 * 1024)} MB")
        return file.inputStream().use { it.readBounded(Limits.TXT_BYTES, file.name, file.length()) }
    }

    /**
     * The format of [file] by its content; throws [UnsupportedFormatException] just as [parse] would.
     * Markdown is text like any other, so only its [fileName] tells it apart.
     */
    fun detect(file: File, fileName: String = file.name): SourceFormat {
        val head = file.inputStream().use { it.readUpTo(HEAD_SIZE) }
        if (isZip(head)) return detectZip(file)
        if (head.startsWith(RTF, 0)) return SourceFormat.RTF
        if (head.startsWith(DocParser.SIGNATURE, 0)) return SourceFormat.DOC
        if (head.startsWith(BOOKMOBI, 60) || head.startsWith(TEXTREAD, 60)) return SourceFormat.MOBI
        knownFormat(head)?.let { throw UnsupportedFormatException("$it files are not supported") }
        return when {
            looksLikeFictionBook(head) -> SourceFormat.FB2
            looksLikeHtml(head) -> SourceFormat.HTML
            looksBinary(head) || !looksLikeText(head) -> throw UnsupportedFormatException("Not a text or e-book file")
            MARKDOWN_NAME.containsMatchIn(fileName) -> SourceFormat.MARKDOWN
            else -> SourceFormat.TXT
        }
    }

    /**
     * The name of an unsupported format [head] starts with. Most of these have no NUL bytes in their first
     * kilobytes, and PDF and RTF are even text, so without this they would open as a TXT of raw markup.
     */
    internal fun knownFormat(head: ByteArray): String? =
        SIGNATURES.firstOrNull { (_, offset, magic) -> head.startsWith(magic, offset) }?.first
            ?: if (head.startsWith(RIFF, 0) && head.startsWith(WEBP, 8)) "WebP" else null

    private fun ByteArray.startsWith(magic: ByteArray, offset: Int) =
        size >= offset + magic.size && magic.indices.all { this[offset + it] == magic[it] }

    /**
     * Text, as opposed to binary data that happens to have no NUL bytes: real text, decoded, has no control
     * characters apart from line breaks and tabs, and next to no undecodable bytes.
     */
    private fun looksLikeText(head: ByteArray): Boolean {
        // The head may end in the middle of a character.
        val text = TextDecoder.decode(head).dropLast(1)
        if (text.isEmpty()) return true
        val bad = text.count { c -> c == '�' || (c.code < 0x20 && c !in ALLOWED_CONTROLS) || c.code in 0x7F..0x9F }
        return bad * 10 < text.length
    }

    /** An EPUB, or an FB2 zipped on its own, as many libraries distribute them. */
    private fun detectZip(file: File): SourceFormat {
        val format = try {
            ZipFile(file).use { zip ->
                when {
                    zip.getEntry(EpubParser.CONTAINER_PATH) != null -> SourceFormat.EPUB
                    Fb2Parser.fb2Entry(zip) != null -> SourceFormat.FB2_ZIP
                    zip.getEntry(DocxParser.DOCUMENT_PATH) != null -> SourceFormat.DOCX
                    OdtParser.isOdt(zip) -> SourceFormat.ODT
                    else -> null
                }
            }
        } catch (e: java.util.zip.ZipException) {
            throw BookParseException("Broken archive", e)
        }
        return format ?: throw UnsupportedFormatException("Archive is neither an EPUB, an FB2 nor a DOCX")
    }

    internal fun isZip(head: ByteArray) =
        head.size >= 4 && head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte() &&
            head[2] == 3.toByte() && head[3] == 4.toByte()

    /** The root element is FictionBook, under any namespace prefix, after the XML declaration and comments. */
    private fun looksLikeFictionBook(head: ByteArray): Boolean {
        val bom = TextDecoder.bomCharset(head)
        val text = if (bom != null) String(head, bom.second, head.size - bom.second, bom.first) else String(head, Charsets.ISO_8859_1)
        return FICTION_BOOK_ROOT.containsMatchIn(text)
    }

    /** An HTML page: its doctype or root element first, after an XML declaration and comments. */
    private fun looksLikeHtml(head: ByteArray): Boolean {
        val bom = TextDecoder.bomCharset(head)
        val text = if (bom != null) String(head, bom.second, head.size - bom.second, bom.first) else String(head, Charsets.ISO_8859_1)
        return HTML_ROOT.containsMatchIn(text)
    }

    /** NUL bytes mean binary data, unless the text is UTF-16, where every other byte of Latin text is NUL. */
    private fun looksBinary(head: ByteArray): Boolean {
        if (TextDecoder.hasUtf16Bom(head)) return false
        return head.any { it == 0.toByte() }
    }

    /** Drops only book extensions ("x.fb2.zip"), so dots inside the name ("рец. на X 2014.rtf") stay. */
    fun titleFromFileName(fileName: String): String {
        val base = fileName.substringAfterLast('/')
        var name = base
        while (true) {
            val dot = name.lastIndexOf('.')
            if (dot <= 0 || name.substring(dot + 1).lowercase() !in BOOK_EXTENSIONS) break
            name = name.substring(0, dot)
        }
        return name.replace('_', ' ').trim().ifEmpty { base }
    }

    private val BOOK_EXTENSIONS = setOf(
        "epub", "fb2", "zip", "txt", "text", "htm", "html", "xhtml", "docx", "doc", "rtf", "odt",
        "md", "markdown", "mdown", "mkd", "mobi", "azw", "azw3", "prc", "pdb", "pdf", "djvu", "djv",
    )

    private const val HEAD_SIZE = 8 * 1024
    private const val ALLOWED_CONTROLS = "\t\n\r\u000B\u000C\u001A"

    /** Name, offset and magic bytes of formats that are not books the reader can open. */
    private val SIGNATURES: List<Triple<String, Int, ByteArray>> = listOf(
        Triple("PDF", 0, ascii("%PDF-")),
        Triple("DjVu", 0, ascii("AT&TFORM")),
        Triple("PostScript", 0, ascii("%!PS")),
        Triple("JPEG", 0, byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte())),
        Triple("PNG", 0, byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)),
        Triple("GIF", 0, ascii("GIF8")),
    )
    private val RTF = ascii("{\\rtf")
    private val BOOKMOBI = ascii("BOOKMOBI")
    private val MARKDOWN_NAME = Regex("\\.(md|markdown|mdown|mkd)$", RegexOption.IGNORE_CASE)
    private val TEXTREAD = ascii("TEXtREAd")
    private val RIFF = ascii("RIFF")
    private val WEBP = ascii("WEBP")

    private fun ascii(s: String) = s.toByteArray(Charsets.ISO_8859_1)
    private val HTML_ROOT = Regex(
        "^\\s*(<\\?.*?\\?>\\s*|<!--.*?-->\\s*)*(<!DOCTYPE\\s+html|<html[\\s>])",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
    )
    private val FICTION_BOOK_ROOT = Regex(
        "^\\s*(<\\?.*?\\?>\\s*|<!--.*?-->\\s*|<!DOCTYPE[^>]*>\\s*)*<([\\w.-]+:)?FictionBook[\\s>/]",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
    )
}
