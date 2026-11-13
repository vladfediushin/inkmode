package app.inkmode.formats

import app.inkmode.model.Block
import app.inkmode.model.Book
import app.inkmode.model.BookMeta
import app.inkmode.model.Chapter
import app.inkmode.model.Position
import app.inkmode.model.ResourceProvider
import app.inkmode.model.TocEntry
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import org.jsoup.parser.StreamParser
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.io.Reader
import java.io.StringReader
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/**
 * FictionBook 2, plain or zipped: metadata from `title-info`, chapters from the top-level sections of
 * the main body, notes bodies after the text. The document is read as a stream and each top-level part
 * of a body is converted and dropped as soon as it is complete, so neither the whole DOM nor the base64
 * images, often most of the file, are held in memory. jsoup's parser also copes with the sloppy XML
 * many FB2 files have.
 */
object Fb2Parser {

    fun parse(file: File, fallbackTitle: String): Book = try {
        read(file, fallbackTitle)
    } catch (e: BookParseException) {
        throw e
    } catch (e: Exception) {
        throw BookParseException("Broken FB2: ${e.message}", e)
    }

    /** Images of an FB2 [file], plain or zipped, for a book restored from [BookStore] rather than parsed. */
    fun resources(file: File): ResourceProvider = Fb2Resources(file)

    /** The FB2 document in a zip: the first `.fb2` entry. */
    internal fun fb2Entry(zip: ZipFile): ZipEntry? = zip.entries().asSequence().firstOrNull {
        !it.isDirectory && it.name.endsWith(".fb2", ignoreCase = true) && !it.name.startsWith("__MACOSX/")
    }

    /**
     * Where the images of a zipped FB2 [file] get the document extracted to, next to the book, on first use
     * (see [Fb2Resources]). Not needed for anything else: delete it along with the book.
     */
    fun documentCache(file: File): File = File(file.path + ".fb2cache")

    internal fun isZip(file: File): Boolean = file.inputStream().use { BookParser.isZip(it.readUpTo(4)) }

    /**
     * The bytes of the FB2 document, whether [file] is the document itself or a zip with it inside.
     * Reading more than [Limits.TOTAL_BYTES] fails, so a zip bomb cannot run for ever.
     */
    internal fun openDocument(file: File): InputStream {
        if (!isZip(file)) return LimitedInputStream(file.inputStream(), Limits.TOTAL_BYTES, "The FB2 document")
        val zip = ZipFile(file)
        val entry = fb2Entry(zip) ?: run {
            zip.close()
            throw BookParseException("No FB2 in the archive")
        }
        val inflated = object : FilterInputStream(zip.getInputStream(entry)) {
            override fun close() {
                try {
                    super.close()
                } finally {
                    zip.close()
                }
            }
        }
        return LimitedInputStream(inflated, Limits.TOTAL_BYTES, "The FB2 document")
    }

    private fun read(file: File, fallbackTitle: String): Book {
        val head = openDocument(file).use { it.readUpTo(HEAD_SIZE) }
        val content = try {
            Content().also { content -> openDocument(file).use { content.parse(reader(it, head)) } }
        } catch (e: Exception) {
            if (generateSequence<Throwable>(e) { it.cause }.none { it is CharacterCodingException }) throw e
            // The declared encoding is wrong: detect it from the bytes, as for plain text, which needs them all in memory.
            val text = openDocument(file).use { TextDecoder.decode(it.readBounded(Limits.TXT_BYTES, "The FB2 document")) }
            Content().also { it.parse(StringReader(text)) }
        }
        return content.toBook(fallbackTitle, Fb2Resources(file))
    }

    /** Decodes strictly, so a wrong guess fails and is retried by detection instead of turning into mojibake. */
    private fun reader(input: InputStream, head: ByteArray): Reader {
        val bom = TextDecoder.bomCharset(head)
        if (bom != null) input.skip(bom.second.toLong())
        val decoder = (bom?.first ?: charsetOf(head)).newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return InputStreamReader(input, decoder).buffered(BUFFER)
    }

    /**
     * The encoding named by the XML declaration, UTF-8 if there is none. Files converted to UTF-8 sometimes
     * keep their old windows-1251 declaration, so text that is valid UTF-8 is taken as UTF-8 regardless.
     */
    internal fun charsetOf(head: ByteArray): Charset {
        if (isNonAsciiUtf8(head)) return Charsets.UTF_8
        val declared = DECLARED_ENCODING.find(String(head, Charsets.ISO_8859_1))?.groupValues?.get(1)
        return declared?.let { name -> runCatching { Charset.forName(name) }.getOrNull() } ?: Charsets.UTF_8
    }

    /** The head may end in the middle of a character, so only the part up to its last ASCII byte is checked. */
    private fun isNonAsciiUtf8(head: ByteArray): Boolean {
        val end = head.indexOfLast { it >= 0 } + 1
        if ((0 until end).none { head[it] < 0 }) return false
        return try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(head, 0, end))
            true
        } catch (e: CharacterCodingException) {
            false
        }
    }

    /** What one pass over the document collects. */
    private class Content {
        private var title: String? = null
        private val authors = mutableListOf<String>()
        private var language: String? = null
        private var cover: String? = null
        private val bodies = mutableListOf<Fb2ToBlocks>()

        fun parse(reader: Reader) {
            StreamParser(Parser.xmlParser()).use { parser ->
                parser.parse(reader, "")
                var body: Element? = null
                var converter: Fb2ToBlocks? = null
                // Elements arrive when they are closed, children before parents.
                for (element in parser.iterator()) {
                    val parent = element.parent()
                    when {
                        parent != null && parent.fb2Name == "body" -> {
                            if (parent !== body) {
                                body = parent
                                converter = newConverter(parent).also { bodies += it }
                            }
                            converter!!.add(element)
                            element.remove()
                        }
                        element.fb2Name == "title-info" -> {
                            readTitleInfo(element)
                            element.remove()
                        }
                        element.fb2Name in DROPPED -> element.remove()
                    }
                }
            }
        }

        private fun newConverter(body: Element): Fb2ToBlocks {
            val name = body.attr("name").lowercase()
            if (name in NOTES_BODIES) {
                val russian = language?.startsWith("ru") == true
                val title = when {
                    name == "comments" -> if (russian) "Комментарии" else "Comments"
                    else -> if (russian) "Примечания" else "Notes"
                }
                return Fb2ToBlocks(title)
            }
            return Fb2ToBlocks(null).also { converter ->
                if (bodies.none { !it.isNotes }) converter.cover = cover
            }
        }

        private fun readTitleInfo(info: Element) {
            for (child in info.children()) {
                when (child.fb2Name) {
                    "book-title" -> title = title ?: child.text().trim().ifEmpty { null }
                    "author" -> authorName(child)?.let { authors += it }
                    "lang" -> language = language ?: child.text().trim().ifEmpty { null }
                    "coverpage" -> cover = cover ?: child.children().firstOrNull { it.fb2Name == "image" }?.let(::imageId)
                }
            }
        }

        private fun authorName(author: Element): String? {
            fun part(name: String) = author.children().firstOrNull { it.fb2Name == name }?.text()?.trim().orEmpty()
            val full = listOf("first-name", "middle-name", "last-name").map(::part).filter { it.isNotEmpty() }.joinToString(" ")
            return full.ifEmpty { part("nickname") }.ifEmpty { null }
        }

        fun toBook(fallbackTitle: String, resources: ResourceProvider): Book {
            val noteIds = bodies.filter { it.isNotes }.flatMapTo(HashSet()) { it.ids }
            val chapters = mutableListOf<Chapter>()
            val toc = mutableListOf<TocEntry>()
            val notes = mutableMapOf<String, Position>()
            // Notes go after the text even if a file puts them first.
            for (body in bodies.sortedBy { it.isNotes }) {
                body.markNoteLinks(noteIds)
                val blocks = body.blocks
                val starts = (body.chapterStarts + blocks.size).distinct().sorted()
                for ((start, end) in starts.zipWithNext()) {
                    if (end <= start) continue
                    val doc = blocks.subList(start, end)
                    val parts = ChapterSplitter.split(doc)
                    val firstChapter = chapters.size
                    for (range in parts) chapters += Chapter(null, doc.subList(range.first, range.last + 1).toList())
                    fun positionOf(index: Int): Position {
                        val block = index - start
                        val part = parts.indexOfLast { it.first <= block }
                        return Position(firstChapter + part, block - parts[part].first, 0)
                    }
                    for (mark in body.toc) {
                        if (mark.block in start until end) toc += TocEntry(mark.title, positionOf(mark.block), mark.level)
                    }
                    for ((id, index) in body.noteStarts) {
                        if (index in start until end) notes.putIfAbsent(id, positionOf(index))
                    }
                }
            }
            if (chapters.isEmpty()) throw BookParseException("FB2 has no readable content")

            val titled = chapters.mapIndexed { index, chapter ->
                val title = toc.firstOrNull { it.position.chapter == index && it.position.block == 0 }?.title
                    ?: chapter.blocks.firstNotNullOfOrNull { (it as? Block.Heading)?.text?.replace('\n', ' ') }
                Chapter(title, chapter.blocks)
            }
            return Book(BookMeta(title ?: fallbackTitle, authors.toList(), language, cover), titled, toc, resources, notes)
        }
    }

    private const val HEAD_SIZE = 8 * 1024
    private const val BUFFER = 64 * 1024
    private val DECLARED_ENCODING = Regex("<\\?xml[^>]*?encoding\\s*=\\s*[\"']([A-Za-z0-9._:-]+)[\"']")
    private val NOTES_BODIES = setOf("notes", "comments", "footnotes")

    /** Done with once complete. `binary` holds images, which [Fb2Resources] reads from the file when needed. */
    private val DROPPED = setOf("binary", "description", "body")
}
