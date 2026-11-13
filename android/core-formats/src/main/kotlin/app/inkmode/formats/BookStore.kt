package app.inkmode.formats

import app.inkmode.model.Block
import app.inkmode.model.Book
import app.inkmode.model.BookMeta
import app.inkmode.model.Chapter
import app.inkmode.model.ParagraphKind
import app.inkmode.model.Position
import app.inkmode.model.ResourceProvider
import app.inkmode.model.Span
import app.inkmode.model.SpanStyle
import app.inkmode.model.TocEntry
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream

/**
 * Saves a parsed book so it opens again without parsing the source file: parsing a big EPUB takes
 * seconds, reading this takes a fraction of that. Bump [VERSION] whenever parsing changes, so stale
 * models are parsed again instead of being read.
 */
object BookStore {

    private const val MAGIC = 0x4E445242 // "NDRB"
    private const val VERSION = 9

    /** The oldest version written the way this one is: only what parsing makes of a source changed since. */
    private const val SAME_LAYOUT_SINCE = 8

    /** Where a restored book gets its images from; plain and zipped FB2 are told apart when they are read. */
    private enum class ImageSource { NONE, EPUB, FB2, MOBI }

    fun write(book: Book, target: File) {
        val temp = File(target.path + ".tmp")
        try {
            FileOutputStream(temp).use { file ->
                val out = DataOutputStream(file.buffered(BUFFER))
                out.writeInt(MAGIC)
                out.writeInt(VERSION)
                val images = when (book.resources) {
                    is EpubParser.ZipResources -> ImageSource.EPUB
                    is Fb2Resources -> ImageSource.FB2
                    is MobiResources -> ImageSource.MOBI
                    else -> ImageSource.NONE
                }
                out.writeByte(images.ordinal)
                out.writeStr(book.meta.title)
                out.writeList(book.meta.authors) { writeStr(it) }
                out.writeNullable(book.meta.language)
                out.writeNullable(book.meta.cover)
                out.writeList(book.chapters) { chapter ->
                    writeNullable(chapter.title)
                    writeList(chapter.blocks) { writeBlock(it) }
                }
                out.writeList(book.toc) { entry ->
                    writeStr(entry.title)
                    writeInt(entry.position.chapter)
                    writeInt(entry.position.block)
                    writeInt(entry.position.offset)
                    writeInt(entry.level)
                }
                out.writeList(book.notes.entries.toList()) { (ref, position) ->
                    writeStr(ref)
                    writeInt(position.chapter)
                    writeInt(position.block)
                    writeInt(position.offset)
                }
                out.flush()
                // On disk before the rename, so a crash cannot leave a truncated model under the real name.
                file.fd.sync()
            }
            if (!temp.renameTo(target)) throw IOException("Could not save $target")
        } catch (e: Exception) {
            temp.delete()
            throw e
        }
    }

    /**
     * Reads a saved book; [source] is the original file, still needed for images.
     * Returns null when the file is missing, damaged or was written by another version: the caller parses again.
     * With [stale], a model from an older version that has the same layout on disk is read too: what
     * the reader saw before, to carry positions over to the book parsed again.
     */
    fun read(file: File, source: File, stale: Boolean = false): Book? {
        if (!file.exists()) return null
        return try {
            Input(file).use { input ->
                if (input.readInt() != MAGIC) return null
                val version = input.readInt()
                if (version != VERSION && !(stale && version in SAME_LAYOUT_SINCE until VERSION)) return null
                val images = ImageSource.entries.getOrNull(input.readByte().toInt()) ?: return null
                val meta = BookMeta(
                    title = input.readStr(),
                    authors = input.readList { readStr() },
                    language = input.readNullable(),
                    cover = input.readNullable(),
                )
                val chapters = input.readList { Chapter(readNullable(), readList { readBlock() }) }
                if (chapters.isEmpty()) return null
                val toc = input.readList {
                    TocEntry(readStr(), Position(readInt(), readInt(), readInt()), readInt())
                }
                if (toc.any { it.position.chapter !in chapters.indices || it.position.block < 0 || it.position.offset < 0 }) return null
                val notes = input.readList { readStr() to Position(readInt(), readInt(), readInt()) }.toMap()
                if (notes.values.any { it.chapter !in chapters.indices || it.block < 0 || it.offset < 0 }) return null
                val resources = when (images) {
                    ImageSource.NONE -> ResourceProvider.None
                    ImageSource.EPUB -> EpubParser.resources(source)
                    ImageSource.FB2 -> Fb2Parser.resources(source)
                    ImageSource.MOBI -> MobiParser.resources(source)
                }
                Book(meta, chapters, toc, resources, notes)
            }
        } catch (e: Exception) {
            null
        } catch (e: OutOfMemoryError) {
            null
        }
    }

    /**
     * A model being read. It knows how much of the file is left, so a damaged length is caught before
     * anything is allocated for it.
     */
    private class Input private constructor(private val counter: Counter, private val size: Long) : DataInputStream(counter) {
        constructor(file: File) : this(Counter(file.inputStream().buffered(BUFFER)), file.length())

        val remaining: Long get() = size - counter.count

        class Counter(input: InputStream) : FilterInputStream(input) {
            var count = 0L

            override fun read(): Int = super.read().also { if (it >= 0) count++ }

            override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) count += it }

            override fun skip(n: Long): Long = super.skip(n).also { count += it }
        }
    }

    private fun DataOutputStream.writeBlock(block: Block) {
        when (block) {
            is Block.Paragraph -> {
                writeByte(0); writeStr(block.text); writeByte(block.kind.ordinal); writeSpans(block.spans)
            }
            is Block.Heading -> {
                writeByte(1); writeStr(block.text); writeByte(block.level); writeSpans(block.spans)
            }
            is Block.Image -> {
                writeByte(2); writeStr(block.resource); writeNullable(block.alt)
            }
            Block.Separator -> writeByte(3)
            // Fixed-layout books are opened by their engine each time, never stored.
            Block.FixedPage -> throw IOException("A fixed page is not stored")
        }
    }

    private fun Input.readBlock(): Block = when (val type = readByte().toInt()) {
        0 -> {
            val text = readStr()
            val kind = ParagraphKind.entries.getOrNull(readByte().toInt()) ?: throw IOException("Unknown paragraph kind")
            Block.Paragraph(text, readSpans(text.length), kind)
        }
        1 -> {
            val text = readStr()
            val level = readByte().toInt()
            Block.Heading(text, level, readSpans(text.length))
        }
        2 -> Block.Image(readStr(), readNullable())
        3 -> Block.Separator
        else -> throw IOException("Unknown block type $type")
    }

    private fun DataOutputStream.writeSpans(spans: List<Span>) = writeList(spans) {
        writeInt(it.start); writeInt(it.end); writeByte(it.style.ordinal); writeNullable(it.ref)
    }

    /** Spans outside the text would crash layout, so they make the model invalid. */
    private fun Input.readSpans(textLength: Int): List<Span> = readList {
        val start = readInt()
        val end = readInt()
        val style = SpanStyle.entries.getOrNull(readByte().toInt()) ?: throw IOException("Unknown span style")
        val ref = readNullable()
        if (start < 0 || end <= start || end > textLength) throw IOException("Span out of range")
        Span(start, end, style, ref)
    }

    /** Length-prefixed UTF-8: unlike writeUTF, no 64 KB limit, and one-line TXT paragraphs can be longer. */
    private fun DataOutputStream.writeStr(value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        writeInt(bytes.size)
        write(bytes)
    }

    private fun Input.readStr(): String {
        val bytes = ByteArray(readSize())
        readFully(bytes)
        return String(bytes, Charsets.UTF_8)
    }

    private fun DataOutputStream.writeNullable(value: String?) {
        writeBoolean(value != null)
        if (value != null) writeStr(value)
    }

    private fun Input.readNullable(): String? = if (readBoolean()) readStr() else null

    private inline fun <T> DataOutputStream.writeList(items: List<T>, writeItem: DataOutputStream.(T) -> Unit) {
        writeInt(items.size)
        for (item in items) writeItem(item)
    }

    /** Every item takes at least a byte, so a list cannot be longer than what is left of the file. */
    private inline fun <T> Input.readList(readItem: Input.() -> T): List<T> = List(readSize()) { readItem() }

    private fun Input.readSize(): Int {
        val size = readInt()
        if (size < 0 || size > remaining) throw IOException("Bad size $size")
        return size
    }

    private const val BUFFER = 64 * 1024
}
