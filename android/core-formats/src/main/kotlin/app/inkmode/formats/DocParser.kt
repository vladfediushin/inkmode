package app.inkmode.formats

import app.inkmode.model.Block
import app.inkmode.model.Book
import app.inkmode.model.BookMeta
import app.inkmode.model.ParagraphKind
import app.inkmode.model.Span
import app.inkmode.model.SpanStyle
import java.io.File
import java.io.RandomAccessFile
import java.nio.charset.Charset

/**
 * Word 97–2003 documents (DOC): the text through the piece table, footnotes, title and author.
 * Character and paragraph formatting live in separate structures that this reader does not decode,
 * so the book is plain paragraphs; fields keep their result, pictures are dropped.
 */
internal object DocParser {

    val SIGNATURE = byteArrayOf(0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte(), 0xA1.toByte(), 0xB1.toByte(), 0x1A, 0xE1.toByte())

    fun parse(file: File, fallbackTitle: String): Book {
        val cfb = RandomAccessFile(file, "r").use { CompoundFile.read(it) }
        val word = cfb.stream("WordDocument") ?: throw UnsupportedFormatException("Not a Word document")
        if (word.le16(0) != 0xA5EC) throw BookParseException("Not a Word 97 document")
        val flags = word.le16(0x0A)
        if (flags and 0x0100 != 0) throw UnsupportedFormatException("The document is encrypted")
        val table = cfb.stream(if (flags and 0x0200 != 0) "1Table" else "0Table") ?: throw BookParseException("No table stream")

        val csw = word.le16(32)
        val lwStart = 34 + csw * 2
        val cslw = word.le16(lwStart)
        val lw = lwStart + 2
        val ccpText = word.le32(lw + 3 * 4)
        val ccpFtn = word.le32(lw + 4 * 4)
        val fcLcb = lw + cslw * 4 + 2
        fun pair(index: Int) = word.le32(fcLcb + index * 8) to word.le32(fcLcb + index * 8 + 4)

        val pieces = Pieces.read(table, pair(33))
        val text = pieces.text(word, 0, ccpText + ccpFtn)

        // Footnote references in the main text, and where each note's text starts in the notes part.
        val (refFc, refLcb) = pair(2)
        val (txtFc, txtLcb) = pair(3)
        val refCps = plcCps(table, refFc, refLcb, dataSize = 2)
        val noteCps = plcCps(table, txtFc, txtLcb, dataSize = 0, withEnd = true)
        val noteAt = refCps.withIndex().associate { (i, cp) -> cp to i }

        val headings = Headings.read(word, table, pair(1), pair(13), pieces)
        val main = Converter()
        for (cp in 0 until minOf(ccpText, text.length)) {
            val c = text[cp]
            if (c == '\r') main.level = headings.levelAt(cp)
            main.char(c, noteAt[cp])
        }
        main.flush()

        val notes = Converter()
        val anchors = mutableMapOf<String, FlatBook.Anchor>()
        if (refCps.isNotEmpty() && noteCps.size >= 2) {
            notes.blocks += Block.Heading("Notes", 1)
            for (i in refCps.indices) {
                if (i + 1 >= noteCps.size) break
                anchors[ref(i)] = FlatBook.Anchor(1, notes.blocks.size)
                notes.label = (i + 1).toString()
                val from = ccpText + noteCps[i]
                val to = minOf(ccpText + noteCps[i + 1], text.length)
                for (cp in from until to) notes.char(text[cp], null)
                notes.flush()
            }
        }
        if (main.blocks.isEmpty()) throw BookParseException("DOC has no readable content")

        val info = cfb.stream("\u0005SummaryInformation")?.let(SummaryInfo::read).orEmpty()
        val meta = BookMeta(
            title = info[TITLE] ?: fallbackTitle,
            authors = listOfNotNull(info[AUTHOR]),
        )
        val docs = if (anchors.isEmpty()) listOf(main.blocks) else listOf(main.blocks, notes.blocks)
        return FlatBook.of(meta, docs, anchors)
    }

    /** The character positions of a PLC: n + 1 of them followed by n items of [dataSize] bytes. */
    private fun plcCps(table: ByteArray, fc: Int, lcb: Int, dataSize: Int, withEnd: Boolean = false): List<Int> {
        if (lcb < 4 || fc < 0 || fc + lcb > table.size) return emptyList()
        val n = (lcb - 4) / (4 + dataSize)
        return List(if (withEnd) n + 1 else n) { table.le32(fc + it * 4) }
    }

    private fun ref(index: Int) = "doc-note:$index"

    /** Word's special characters to paragraphs and text; fields keep only their result. */
    private class Converter {
        val blocks = mutableListOf<Block>()
        var label: String? = null
        /** Heading level of the paragraph about to end, 0 for body text. */
        var level = 0
        private val text = StringBuilder()
        private val spans = mutableListOf<Span>()
        /** Per open field: whether its result has started (after the separator). */
        private val fields = ArrayDeque<Boolean>()

        fun char(c: Char, note: Int?) {
            when (c) {
                FIELD_BEGIN -> { fields.addLast(false); return }
                FIELD_SEPARATOR -> { if (fields.isNotEmpty()) { fields.removeLast(); fields.addLast(true) }; return }
                FIELD_END -> { fields.removeLastOrNull(); return }
            }
            // Inside a field's instructions: not text.
            if (fields.isNotEmpty() && !fields.last()) return
            label?.let {
                text.append(it).append(' ')
                spans += Span(0, it.length, SpanStyle.BOLD)
                label = null
            }
            when {
                note != null -> {
                    val start = text.length
                    text.append(note + 1)
                    spans += Span(start, text.length, SpanStyle.FOOTNOTE_REF, ref(note))
                }
                c == '\r' || c == '\u000C' -> flush()
                c == '\u000B' -> text.append('\n')
                c == '\u0007' || c == '\t' -> text.append(' ')
                c == '\u001E' -> text.append('‑')
                c == '\u001F' || c == '\u0001' || c == '\u0008' || c == '\u0005' || c == '\u0002' -> Unit
                c < ' ' -> Unit
                c == ' ' && (text.isEmpty() || text.last() == ' ') -> Unit
                else -> Dashes.append(text, c)
            }
        }

        fun flush() {
            var end = text.length
            while (end > 0 && text[end - 1].isWhitespace()) end--
            val content = text.substring(0, end)
            val clipped = spans.filter { it.end <= end && it.end > it.start }
            text.setLength(0)
            spans.clear()
            val level = level.also { level = 0 }
            if (content.isBlank()) return
            if (level > 0) blocks += Block.Heading(content, level.coerceAtMost(3), clipped)
            else blocks += ParagraphSplitter.split(content, clipped, ParagraphKind.NORMAL)
        }
    }

    /**
     * Which paragraphs are headings: each paragraph's style (from the PAPX pages) and which styles
     * are the built-in Heading 1–9 or Title (their style identifiers, the same in every language).
     */
    private class Headings(private val ranges: List<Triple<Int, Int, Int>>, private val pieces: Pieces) {
        /** Level of the paragraph whose mark is at [cp]: by the file offset of that character. */
        fun levelAt(cp: Int): Int {
            if (ranges.isEmpty()) return 0
            val fc = pieces.fcOf(cp) ?: return 0
            return ranges.firstOrNull { (from, to, _) -> fc in from until to }?.third ?: 0
        }

        companion object {
            fun read(word: ByteArray, table: ByteArray, stsh: Pair<Int, Int>, bte: Pair<Int, Int>, pieces: Pieces): Headings = try {
                val levels = styleLevels(table, stsh)
                if (levels.isEmpty()) Headings(emptyList(), pieces)
                else Headings(paragraphStyles(word, table, bte).mapNotNull { (from, to, istd) -> levels[istd]?.let { Triple(from, to, it) } }, pieces)
            } catch (e: IndexOutOfBoundsException) {
                Headings(emptyList(), pieces)
            }

            /** Style index → heading level, for the styles that are headings. */
            private fun styleLevels(table: ByteArray, stsh: Pair<Int, Int>): Map<Int, Int> {
                val (fc, lcb) = stsh
                if (lcb <= 2 || fc + lcb > table.size) return emptyMap()
                val cbStshi = table.le16(fc)
                val cstd = table.le16(fc + 2)
                var pos = fc + 2 + cbStshi
                val out = mutableMapOf<Int, Int>()
                for (istd in 0 until cstd) {
                    if (pos + 2 > fc + lcb) break
                    val cbStd = table.le16(pos)
                    if (cbStd >= 2) {
                        val sti = table.le16(pos + 2) and 0x0FFF
                        when (sti) {
                            in 1..9 -> out[istd] = sti
                            STI_TITLE -> out[istd] = 1
                        }
                    }
                    pos += 2 + cbStd
                }
                return out
            }

            /** File offset ranges of paragraphs with their style index, from the PAPX FKP pages. */
            private fun paragraphStyles(word: ByteArray, table: ByteArray, bte: Pair<Int, Int>): List<Triple<Int, Int, Int>> {
                val (fc, lcb) = bte
                if (lcb < 8 || fc + lcb > table.size) return emptyList()
                val n = (lcb - 4) / 8
                val out = mutableListOf<Triple<Int, Int, Int>>()
                for (i in 0 until n) {
                    val page = (table.le32(fc + (n + 1) * 4 + i * 4) and 0x3FFFFF) * 512
                    if (page + 512 > word.size) continue
                    val crun = word[page + 511].toInt() and 0xFF
                    for (r in 0 until crun) {
                        val from = word.le32(page + r * 4)
                        val to = word.le32(page + (r + 1) * 4)
                        val bOffset = word[page + (crun + 1) * 4 + r * 13].toInt() and 0xFF
                        if (bOffset == 0) continue
                        var papx = page + bOffset * 2
                        // A zero count byte means the length comes in the next byte, in words.
                        if (word[papx].toInt() == 0) papx += 1
                        val istd = word.le16(papx + 1)
                        out += Triple(from, to, istd)
                    }
                }
                return out
            }

            private const val STI_TITLE = 62
        }
    }

    /** The piece table: which bytes of the WordDocument stream hold each run of characters. */
    private class Pieces(private val cps: IntArray, private val fcs: IntArray, private val compressed: BooleanArray) {
        /** The file offset of the character at [cp], as the formatting tables count it. */
        fun fcOf(cp: Int): Int? {
            for (i in fcs.indices) {
                if (cp >= cps[i] && cp < cps[i + 1]) {
                    val offset = cp - cps[i]
                    return if (compressed[i]) fcs[i] + offset else fcs[i] + offset * 2
                }
            }
            return null
        }

        fun text(word: ByteArray, from: Int, to: Int): String {
            val out = StringBuilder(maxOf(0, to - from))
            for (i in fcs.indices) {
                val start = maxOf(cps[i], from)
                val end = minOf(cps[i + 1], to)
                if (end <= start) continue
                for (cp in start until end) {
                    val offset = cp - cps[i]
                    out.append(
                        if (compressed[i]) {
                            val at = fcs[i] + offset
                            if (at >= word.size) break
                            CP1252.decode(java.nio.ByteBuffer.wrap(word, at, 1)).get()
                        } else {
                            val at = fcs[i] + offset * 2
                            if (at + 1 >= word.size) break
                            word.le16(at).toChar()
                        },
                    )
                }
            }
            return out.toString()
        }

        companion object {
            fun read(table: ByteArray, clx: Pair<Int, Int>): Pieces {
                var pos = clx.first
                val end = clx.first + clx.second
                if (pos < 0 || end > table.size) throw BookParseException("Bad piece table")
                // Property modifiers come first; the piece table follows them.
                while (pos < end && table[pos].toInt() == 1) pos += 3 + table.le16(pos + 1)
                if (pos >= end || table[pos].toInt() != 2) throw BookParseException("No piece table")
                val lcb = table.le32(pos + 1)
                pos += 5
                val n = (lcb - 4) / 12
                if (n <= 0 || pos + lcb > table.size) throw BookParseException("Bad piece table")
                val cps = IntArray(n + 1) { table.le32(pos + it * 4) }
                val pcd = pos + (n + 1) * 4
                val fcs = IntArray(n)
                val compressed = BooleanArray(n)
                for (i in 0 until n) {
                    val raw = table.le32(pcd + i * 8 + 2)
                    compressed[i] = raw and 0x40000000 != 0
                    val fc = raw and 0x3FFFFFFF
                    fcs[i] = if (compressed[i]) fc / 2 else fc
                }
                return Pieces(cps, fcs, compressed)
            }
        }
    }

    /** Title and author from the SummaryInformation property set. */
    private object SummaryInfo {
        fun read(bytes: ByteArray): Map<Int, String> {
            if (bytes.size < 48) return emptyMap()
            val section = bytes.le32(44)
            if (section < 0 || section + 8 > bytes.size) return emptyMap()
            val count = bytes.le32(section + 4)
            val offsets = (0 until count.coerceAtMost(256)).mapNotNull { i ->
                val at = section + 8 + i * 8
                if (at + 8 > bytes.size) null else bytes.le32(at) to bytes.le32(at + 4)
            }.toMap()
            val codepage = offsets[CODEPAGE]?.let { bytes.le16(section + it + 4) }
            val charset = runCatching { if (codepage == 65001) Charsets.UTF_8 else Charset.forName("windows-$codepage") }.getOrDefault(CP1252)
            val out = mutableMapOf<Int, String>()
            for (id in listOf(TITLE, AUTHOR)) {
                val at = section + (offsets[id] ?: continue)
                if (at + 8 > bytes.size || bytes.le32(at) != VT_LPSTR) continue
                val length = bytes.le32(at + 4)
                if (length <= 0 || at + 8 + length > bytes.size) continue
                String(bytes, at + 8, length, charset).trimEnd('\u0000').trim().ifEmpty { null }?.let { out[id] = it }
            }
            return out
        }
    }

    private const val FIELD_BEGIN = '\u0013'
    private const val FIELD_SEPARATOR = '\u0014'
    private const val FIELD_END = '\u0015'
    private const val CODEPAGE = 1
    private const val TITLE = 2
    private const val AUTHOR = 4
    private const val VT_LPSTR = 0x1E
    private val CP1252: Charset = Charset.forName("windows-1252")
}

/** An OLE2 compound file: a little file system of streams, as DOC, XLS and others are. */
internal class CompoundFile private constructor(
    private val data: ByteArray,
    private val sectorSize: Int,
    private val fat: IntArray,
    private val miniFat: IntArray,
    private val miniStream: ByteArray,
    private val miniCutoff: Int,
    private val entries: Map<String, Pair<Int, Long>>,
) {
    fun stream(name: String): ByteArray? {
        val (start, size) = entries[name] ?: return null
        if (size > Limits.DOCUMENT_BYTES * 4) throw Limits.tooLarge(name, Limits.DOCUMENT_BYTES * 4)
        return if (size < miniCutoff) chain(miniStream, MINI_SECTOR, miniFat, start, size.toInt())
        else chain(data, sectorSize, fat, start, size.toInt(), offset = sectorSize)
    }

    companion object {
        private const val MINI_SECTOR = 64
        private const val END = -2

        fun read(raf: RandomAccessFile): CompoundFile {
            if (raf.length() > Limits.TXT_BYTES * 2) throw Limits.tooLarge("The document", Limits.TXT_BYTES * 2)
            val data = ByteArray(raf.length().toInt()).also { raf.seek(0); raf.readFully(it) }
            if (data.size < 512 || !data.copyOf(8).contentEquals(DocParser.SIGNATURE)) throw BookParseException("Not a compound file")
            val sectorSize = 1 shl data.le16(0x1E)
            if (sectorSize != 512 && sectorSize != 4096) throw BookParseException("Bad sector size")
            fun sector(n: Int) = sectorSize + n * sectorSize

            // The FAT's own sectors: 109 in the header, the rest in a chain of DIFAT sectors.
            val fatSectors = mutableListOf<Int>()
            for (i in 0 until 109) data.le32(0x4C + i * 4).takeIf { it >= 0 }?.let { fatSectors += it }
            var difat = data.le32(0x44)
            var guard = 0
            while (difat >= 0 && guard++ < 10_000) {
                val at = sector(difat)
                if (at + sectorSize > data.size) break
                for (i in 0 until sectorSize / 4 - 1) data.le32(at + i * 4).takeIf { it >= 0 }?.let { fatSectors += it }
                difat = data.le32(at + sectorSize - 4)
            }
            val fat = IntArray(fatSectors.size * sectorSize / 4)
            for ((k, s) in fatSectors.withIndex()) for (i in 0 until sectorSize / 4) {
                val at = sector(s) + i * 4
                fat[k * sectorSize / 4 + i] = if (at + 4 <= data.size) data.le32(at) else END
            }

            val directory = chain(data, sectorSize, fat, data.le32(0x30), -1, offset = sectorSize)
            val entries = mutableMapOf<String, Pair<Int, Long>>()
            var rootStart = END
            var rootSize = 0L
            for (i in 0 until directory.size / 128) {
                val at = i * 128
                val nameLength = directory.le16(at + 0x40)
                val type = directory[at + 0x42].toInt()
                if (nameLength < 2 || nameLength > 64) continue
                val name = String(directory, at, nameLength - 2, Charsets.UTF_16LE)
                val start = directory.le32(at + 0x74)
                val size = directory.le32(at + 0x78).toLong() and 0xFFFFFFFFL
                when (type) {
                    5 -> { rootStart = start; rootSize = size }
                    2 -> entries.putIfAbsent(name, start to size)
                }
            }
            val miniFatBytes = chain(data, sectorSize, fat, data.le32(0x3C), -1, offset = sectorSize)
            val miniFat = IntArray(miniFatBytes.size / 4) { miniFatBytes.le32(it * 4) }
            val miniStream = if (rootStart >= 0) chain(data, sectorSize, fat, rootStart, rootSize.toInt(), offset = sectorSize) else ByteArray(0)
            return CompoundFile(data, sectorSize, fat, miniFat, miniStream, data.le32(0x38), entries)
        }

        /** The bytes of a sector chain from [start]; [size] -1 for the whole chain. */
        private fun chain(data: ByteArray, sectorSize: Int, table: IntArray, start: Int, size: Int, offset: Int = 0): ByteArray {
            val out = java.io.ByteArrayOutputStream(if (size > 0) size else sectorSize)
            var s = start
            var guard = 0
            while (s >= 0 && s < table.size && guard++ < table.size + 1) {
                val at = offset + s * sectorSize
                if (at >= data.size) break
                out.write(data, at, minOf(sectorSize, data.size - at))
                if (size in 0..out.size()) break
                s = table[s]
            }
            val bytes = out.toByteArray()
            return if (size in 0 until bytes.size) bytes.copyOf(size) else bytes
        }
    }
}

internal fun ByteArray.le16(at: Int): Int = if (at < 0 || at + 2 > size) 0 else (this[at].toInt() and 0xFF) or ((this[at + 1].toInt() and 0xFF) shl 8)

internal fun ByteArray.le32(at: Int): Int =
    if (at < 0 || at + 4 > size) 0
    else (this[at].toInt() and 0xFF) or ((this[at + 1].toInt() and 0xFF) shl 8) or
        ((this[at + 2].toInt() and 0xFF) shl 16) or ((this[at + 3].toInt() and 0xFF) shl 24)
