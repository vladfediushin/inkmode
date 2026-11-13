package app.inkmode.formats

import app.inkmode.model.Book
import app.inkmode.model.ResourceProvider
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.charset.Charset
import org.jsoup.Jsoup

/**
 * Kindle books without DRM: MOBI (Mobipocket HTML), AZW3 (KF8) and plain PalmDOC. All are a Palm
 * database of records: a header, the text in compressed records, then images. The text is HTML,
 * so it goes through [HtmlToBlocks] like an EPUB document.
 */
internal object MobiParser {

    fun parse(file: File, fallbackTitle: String): Book {
        RandomAccessFile(file, "r").use { raf ->
            val db = PalmDb.read(raf)
            val header = db.record(raf, 0)
            if (header.u16(12) != 0) throw UnsupportedFormatException("The book is protected with DRM")
            val compression = header.u16(0)
            if (compression == HUFF_CDIC) throw UnsupportedFormatException("HUFF/CDIC compression is not supported")
            if (compression != NONE && compression != PALMDOC) throw BookParseException("Unknown compression $compression")
            val isMobi = header.size >= 20 && header.ascii(16, 4) == "MOBI"
            val textRecords = header.u16(8)
            val extraFlags = if (isMobi && header.u32(20) >= 0xE4 && header.size >= 0xF4) header.u16(0xF2) else 0
            val text = ByteArrayOutputStream()
            for (i in 1..textRecords) {
                if (i >= db.count) break
                val record = db.record(raf, i)
                val body = record.copyOf(record.size - trailingSize(record, extraFlags))
                text.write(if (compression == PALMDOC) PalmDoc.decompress(body) else body)
                if (text.size() > Limits.TXT_BYTES) throw Limits.tooLarge("The text", Limits.TXT_BYTES)
            }
            if (!isMobi) return TxtParser.parse(TextDecoder.decode(text.toByteArray()), fallbackTitle)

            val charset: Charset = if (header.u32(28) == UTF8) Charsets.UTF_8 else Charset.forName("windows-1252")
            val exth = if (header.u32(0x80) and 0x40 != 0) Exth.read(header, 16 + header.u32(20)) else Exth.EMPTY
            val firstImage = header.u32(0x6C)
            val fullName = runCatching { String(header, header.u32(0x54), header.u32(0x58), charset) }.getOrNull()

            val markup = withFileposAnchors(text.toByteArray())
            val html = String(markup, charset)
                // MOBI images by record number, from 1; KF8 ones by a base-32 number in a kindle:embed URL.
                .replace(RECINDEX) { m -> "src=\"mobi:${firstImage + m.groupValues[1].toInt() - 1}\"" }
                .replace(FILEPOS_LINK) { m -> "href=\"#fp${m.groupValues[1].toInt()}\"" }
            val resolve = { src: String ->
                KINDLE_EMBED.find(src)?.let { m -> "mobi:${firstImage + m.groupValues[1].toInt(32) - 1}" } ?: src
            }
            val title = exth.string(503, charset) ?: fullName?.trim()?.ifEmpty { null } ?: fallbackTitle
            return HtmlParser.fromHtml(
                doc = Jsoup.parse(html),
                fallbackTitle = title,
                resolve = resolve,
                resources = MobiResources(file),
                keepImages = true,
                title = title,
                authors = exth.strings(100, charset),
                language = exth.string(524, charset),
                cover = exth.int(201)?.let { "mobi:${firstImage + it}" },
            )
        }
    }

    fun resources(file: File): ResourceProvider = MobiResources(file)

    /**
     * Links in MOBI point at byte offsets of the text (`filepos`). An empty anchor put at each offset
     * they name lets them work like links to ids, notes included.
     */
    private fun withFileposAnchors(text: ByteArray): ByteArray {
        val ascii = String(text, Charsets.ISO_8859_1)
        val targets = FILEPOS_LINK.findAll(ascii).mapNotNull { it.groupValues[1].toIntOrNull() }.filter { it in 0..text.size }.toSortedSet()
        if (targets.isEmpty()) return text
        val out = ByteArrayOutputStream(text.size + targets.size * 24)
        var from = 0
        for (target in targets) {
            out.write(text, from, target - from)
            out.write("<a id=\"fp$target\"></a>".toByteArray(Charsets.ISO_8859_1))
            from = target
        }
        out.write(text, from, text.size - from)
        return out.toByteArray()
    }

    /**
     * Bytes at the end of a text record that are not text: entries flagged in [flags], read from the
     * end; bit 0, the multibyte overlap, comes last.
     */
    internal fun trailingSize(record: ByteArray, flags: Int): Int {
        var size = 0
        var bits = flags shr 1
        while (bits != 0) {
            if (bits and 1 != 0) size += trailingEntry(record, record.size - size)
            bits = bits shr 1
        }
        if (flags and 1 != 0 && record.size - size - 1 >= 0) size += (record[record.size - size - 1].toInt() and 0x3) + 1
        return size.coerceIn(0, record.size)
    }

    private fun trailingEntry(record: ByteArray, end: Int): Int {
        var result = 0
        var shift = 0
        var i = end
        while (i > 0) {
            val v = record[--i].toInt() and 0xFF
            result = result or ((v and 0x7F) shl shift)
            shift += 7
            if (v and 0x80 != 0 || shift >= 28) break
        }
        return result
    }

    private const val NONE = 1
    private const val PALMDOC = 2
    private const val HUFF_CDIC = 17480
    private const val UTF8 = 65001
    private val RECINDEX = Regex("recindex\\s*=\\s*[\"']?0*(\\d+)[\"']?", RegexOption.IGNORE_CASE)
    private val FILEPOS_LINK = Regex("filepos\\s*=\\s*[\"']?0*(\\d+)[\"']?", RegexOption.IGNORE_CASE)
    private val KINDLE_EMBED = Regex("kindle:embed:([0-9A-Va-v]{4})")
}

/** The record table of a Palm database. */
internal class PalmDb private constructor(private val offsets: LongArray, private val length: Long) {
    val count: Int get() = offsets.size

    fun record(raf: RandomAccessFile, index: Int): ByteArray {
        if (index !in offsets.indices) throw BookParseException("No record $index")
        val start = offsets[index]
        val end = if (index + 1 < offsets.size) offsets[index + 1] else length
        if (start < 0 || end < start || end > length || end - start > Limits.DOCUMENT_BYTES) throw BookParseException("Bad record $index")
        return ByteArray((end - start).toInt()).also { raf.seek(start); raf.readFully(it) }
    }

    companion object {
        fun read(raf: RandomAccessFile): PalmDb {
            val head = ByteArray(78)
            raf.seek(0)
            raf.readFully(head)
            val count = head.u16(76)
            if (count == 0) throw BookParseException("Empty Palm database")
            val table = ByteArray(count * 8)
            raf.readFully(table)
            return PalmDb(LongArray(count) { table.u32(it * 8).toLong() and 0xFFFFFFFFL }, raf.length())
        }
    }
}

/** Metadata records after the MOBI header: author, title, language, cover. */
internal class Exth private constructor(private val records: Map<Int, List<ByteArray>>) {
    fun strings(type: Int, charset: Charset) = records[type].orEmpty().map { String(it, charset).trim() }.filter { it.isNotEmpty() }
    fun string(type: Int, charset: Charset) = strings(type, charset).firstOrNull()
    fun int(type: Int): Int? = records[type]?.firstOrNull()?.takeIf { it.size == 4 }?.u32(0)

    companion object {
        val EMPTY = Exth(emptyMap())

        fun read(header: ByteArray, at: Int): Exth {
            if (at + 12 > header.size || header.ascii(at, 4) != "EXTH") return EMPTY
            val count = header.u32(at + 8)
            val records = mutableMapOf<Int, MutableList<ByteArray>>()
            var pos = at + 12
            repeat(count) {
                if (pos + 8 > header.size) return Exth(records)
                val type = header.u32(pos)
                val length = header.u32(pos + 4)
                if (length < 8 || pos + length > header.size) return Exth(records)
                records.getOrPut(type) { mutableListOf() } += header.copyOfRange(pos + 8, pos + length)
                pos += length
            }
            return Exth(records)
        }
    }
}

/** PalmDOC compression: literals, runs of literals, space-plus-letter pairs and LZ77 back references. */
internal object PalmDoc {
    fun decompress(data: ByteArray): ByteArray {
        var out = ByteArray(data.size * 2 + 16)
        var n = 0
        fun put(b: Int) {
            if (n == out.size) out = out.copyOf(out.size * 2)
            out[n++] = b.toByte()
        }
        var i = 0
        while (i < data.size) {
            val c = data[i++].toInt() and 0xFF
            when {
                c == 0 || c in 0x09..0x7F -> put(c)
                c in 0x01..0x08 -> repeat(c) { if (i < data.size) put(data[i++].toInt()) }
                c >= 0xC0 -> {
                    put(' '.code)
                    put(c xor 0x80)
                }
                else -> {
                    if (i >= data.size) break
                    val pair = (c shl 8) or (data[i++].toInt() and 0xFF)
                    val distance = (pair shr 3) and 0x7FF
                    val length = (pair and 0x7) + 3
                    if (distance == 0 || distance > n) continue
                    // Byte by byte: the copy may overlap what it is producing.
                    repeat(length) { put(out[n - distance].toInt()) }
                }
            }
        }
        return out.copyOf(n)
    }
}

/** Images of a Kindle book, by `mobi:<record>`, read from the file on demand. */
internal class MobiResources(private val file: File) : ResourceProvider {
    override fun open(path: String): ByteArray? {
        val index = path.removePrefix("mobi:").toIntOrNull() ?: return null
        return try {
            RandomAccessFile(file, "r").use { raf -> PalmDb.read(raf).record(raf, index).takeIf { it.size <= Limits.IMAGE_BYTES } }
        } catch (e: Exception) {
            null
        } catch (e: OutOfMemoryError) {
            null
        }
    }
}

internal fun ByteArray.u16(at: Int): Int = if (at + 2 > size) 0 else ((this[at].toInt() and 0xFF) shl 8) or (this[at + 1].toInt() and 0xFF)

internal fun ByteArray.u32(at: Int): Int =
    if (at + 4 > size) 0
    else ((this[at].toInt() and 0xFF) shl 24) or ((this[at + 1].toInt() and 0xFF) shl 16) or
        ((this[at + 2].toInt() and 0xFF) shl 8) or (this[at + 3].toInt() and 0xFF)

internal fun ByteArray.ascii(at: Int, length: Int): String = if (at + length > size) "" else String(this, at, length, Charsets.ISO_8859_1)
