package app.inkmode.formats

import app.inkmode.model.Block
import app.inkmode.model.Book
import app.inkmode.model.BookMeta
import app.inkmode.model.ParagraphKind
import app.inkmode.model.Span
import app.inkmode.model.SpanStyle
import java.io.File
import java.nio.charset.Charset

/**
 * RTF: paragraphs, bold, italic, raised and lowered text, headings by style or outline level,
 * footnotes, title and author. Fonts, colours, tables' borders and pictures are skipped. Text in
 * single-byte code pages (`\ansicpg`) and in `\u` escapes both become Unicode.
 */
internal object RtfParser {

    fun parse(file: File, fallbackTitle: String): Book {
        val bytes = file.inputStream().use { it.readBounded(Limits.TXT_BYTES, "RTF file", file.length()) }
        return Reader(bytes, fallbackTitle).read()
    }

    /** Formatting that groups save and restore. */
    private data class State(
        val bold: Boolean = false,
        val italic: Boolean = false,
        val shift: SpanStyle? = null,
        /** Skipped text: font tables, pictures, the info group's own fields are read apart. */
        val skip: Boolean = false,
        /** Characters to drop after a `\u` escape: its fallback for readers without Unicode. */
        val uc: Int = 1,
        val style: Int = 0,
        val outline: Int = -1,
        val centered: Boolean = false,
        /** Inside `{\footnote …}`: text goes to the note. */
        val footnote: Boolean = false,
        /** Inside `{\title …}` or `{\author …}`. */
        val field: String? = null,
    )

    private class Flow {
        val blocks = mutableListOf<Block>()
        val text = StringBuilder()
        val spans = mutableListOf<Span>()
        var runStart = 0
        var runState = State()
    }

    private class Reader(private val bytes: ByteArray, private val fallbackTitle: String) {
        private var pos = 0
        private var charset: Charset = Charsets.ISO_8859_1
        private var state = State()
        private val stack = ArrayDeque<State>()
        private val headingStyles = mutableMapOf<Int, Int>()
        private val fields = mutableMapOf<String, StringBuilder>()
        private val main = Flow()
        private val notes = Flow()
        private var noteCount = 0
        private val noteStarts = mutableMapOf<String, Int>()
        private var pendingSkip = 0
        private var depth = 0

        fun read(): Book {
            while (pos < bytes.size) {
                when (val c = bytes[pos].toInt().toChar()) {
                    '{' -> { pos++; open() }
                    '}' -> { pos++; close() }
                    '\\' -> { pos++; control() }
                    '\r', '\n' -> pos++
                    else -> {
                        pos++
                        if (pendingSkip > 0) pendingSkip-- else text(byteChar(c))
                    }
                }
            }
            flush(main)
            flush(notes)
            val docs = mutableListOf<List<Block>>(main.blocks)
            if (noteStarts.isNotEmpty()) docs += listOf(Block.Heading(notesTitle(), 1)) + notes.blocks
            val meta = BookMeta(
                title = fields["title"]?.toString()?.trim()?.ifEmpty { null }
                    ?: main.blocks.firstNotNullOfOrNull { (it as? Block.Heading)?.text?.replace('\n', ' ') }
                    ?: fallbackTitle,
                authors = listOfNotNull(fields["author"]?.toString()?.trim()?.ifEmpty { null }),
            )
            // The notes chapter starts with its heading, so each note is one block further on.
            val anchors = noteStarts.mapValues { (_, block) -> FlatBook.Anchor(1, block + 1) }
            if (main.blocks.isEmpty() && notes.blocks.isEmpty()) throw BookParseException("RTF has no readable content")
            return FlatBook.of(meta, docs.filter { it.isNotEmpty() }.ifEmpty { listOf(main.blocks) }, anchors)
        }

        private fun notesTitle() = if (charset.name().contains("1251")) "Примечания" else "Notes"

        private fun open() {
            if (++depth > MAX_DEPTH) throw BookParseException("RTF nested too deeply")
            stack.addLast(state)
            // "{\*\destination …}": a part this reader does not know, to be skipped as a whole.
            if (bytes.startsWith(pos, "\\*")) state = state.copy(skip = true)
        }

        private fun close() {
            if (state.footnote && stack.lastOrNull()?.footnote == false) flush(notes)
            endRun(flowOf(state))
            state = stack.removeLastOrNull() ?: State()
            depth--
            startRun()
        }

        private fun control() {
            if (pos >= bytes.size) return
            val c = bytes[pos].toInt().toChar()
            if (!c.isLetter()) {
                pos++
                when (c) {
                    '\'' -> {
                        val hex = String(bytes, pos, minOf(2, bytes.size - pos), Charsets.ISO_8859_1)
                        pos += hex.length
                        val value = hex.toIntOrNull(16) ?: return
                        if (pendingSkip > 0) pendingSkip-- else text(String(byteArrayOf(value.toByte()), charset)[0])
                    }
                    '~' -> text(' ')
                    '_' -> text('‑')
                    '-' -> Unit
                    '\\', '{', '}' -> text(c)
                    '\n', '\r' -> paragraph()
                    '*' -> state = state.copy(skip = true)
                }
                return
            }
            val start = pos
            while (pos < bytes.size && bytes[pos].toInt().toChar().isLetter()) pos++
            val word = String(bytes, start, pos - start, Charsets.ISO_8859_1)
            var param: Int? = null
            val numStart = pos
            if (pos < bytes.size && (bytes[pos].toInt().toChar() == '-' || bytes[pos].toInt().toChar().isDigit())) {
                pos++
                while (pos < bytes.size && bytes[pos].toInt().toChar().isDigit()) pos++
                param = String(bytes, numStart, pos - numStart, Charsets.ISO_8859_1).toIntOrNull()
            }
            if (pos < bytes.size && bytes[pos].toInt().toChar() == ' ') pos++
            word(word, param)
        }

        private fun word(word: String, param: Int?) {
            when (word) {
                "ansicpg" -> param?.let { cp -> runCatching { Charset.forName("windows-$cp") }.getOrNull()?.let { charset = it } }
                "par" -> paragraph()
                "line" -> text('\n')
                "tab" -> text(' ')
                "cell" -> text(' ')
                "row" -> paragraph()
                "emdash" -> text('—')
                "endash" -> text('–')
                "lquote" -> text('‘')
                "rquote" -> text('’')
                "ldblquote" -> text('“')
                "rdblquote" -> text('”')
                "bullet" -> text('•')
                "u" -> param?.let { code ->
                    text((if (code < 0) code + 65536 else code).toChar())
                    pendingSkip = state.uc
                }
                "uc" -> state = state.copy(uc = param ?: 1)
                "pard" -> state = state.copy(style = 0, outline = -1, centered = false)
                "plain" -> setFormat(state.copy(bold = false, italic = false, shift = null))
                "b" -> setFormat(state.copy(bold = param != 0))
                "i" -> setFormat(state.copy(italic = param != 0))
                "super" -> setFormat(state.copy(shift = SpanStyle.SUPERSCRIPT))
                "sub" -> setFormat(state.copy(shift = SpanStyle.SUBSCRIPT))
                "nosupersub" -> setFormat(state.copy(shift = null))
                "s" -> state = state.copy(style = param ?: 0)
                "outlinelevel" -> state = state.copy(outline = param ?: -1)
                "qc" -> state = state.copy(centered = true)
                "ql", "qj", "qr" -> state = state.copy(centered = false)
                "stylesheet" -> readStylesheet()
                "fonttbl", "colortbl", "pict", "header", "footer", "headerl", "headerr", "footerl", "footerr",
                "object", "fldinst", "listtable", "listoverridetable", "revtbl", "rsidtbl", "generator", "xmlnstbl",
                "themedata", "colorschememapping", "latentstyles", "datastore", "background" -> state = state.copy(skip = true)
                "info" -> state = state.copy(skip = true)
                "title", "author" -> state = state.copy(skip = false, field = word).also { fields[word] = StringBuilder() }
                "footnote" -> footnote()
            }
        }

        /** Each `{\sN …heading N;}` of the stylesheet: which styles are headings, and of what level. */
        private fun readStylesheet() {
            val end = groupEnd(pos)
            val sheet = String(bytes, pos, end - pos, Charsets.ISO_8859_1)
            for (match in STYLE_ENTRY.findAll(sheet)) {
                val id = match.groupValues[1].toIntOrNull() ?: continue
                val level = HEADING_NAME.find(match.groupValues[2])?.groupValues?.get(1)?.toIntOrNull() ?: continue
                headingStyles[id] = level
            }
            state = state.copy(skip = true)
        }

        private fun footnote() {
            noteCount++
            val ref = "footnote:$noteCount"
            val label = noteCount.toString()
            // The marker in the text, then the note's own text in the notes flow.
            val flow = main
            endRun(flow)
            val start = flow.text.length
            flow.text.append(label)
            flow.spans += Span(start, flow.text.length, SpanStyle.FOOTNOTE_REF, ref)
            startRun()
            flush(notes)
            noteStarts[ref] = notes.blocks.size
            notes.text.append(label).append(' ')
            notes.spans += Span(0, label.length, SpanStyle.BOLD)
            state = state.copy(footnote = true, skip = false, shift = null)
            startRun()
        }

        private fun setFormat(next: State) {
            endRun(flowOf(state))
            state = next
            startRun()
        }

        private fun startRun() {
            val flow = flowOf(state)
            flow.runStart = flow.text.length
            flow.runState = state
        }

        private fun endRun(flow: Flow) {
            val end = flow.text.length
            val run = flow.runState
            if (end > flow.runStart) {
                if (run.bold) flow.spans += Span(flow.runStart, end, SpanStyle.BOLD)
                if (run.italic) flow.spans += Span(flow.runStart, end, SpanStyle.ITALIC)
                run.shift?.let { flow.spans += Span(flow.runStart, end, it) }
            }
            flow.runStart = end
        }

        private fun flowOf(s: State) = if (s.footnote) notes else main

        private fun text(c: Char) {
            val field = state.field
            if (field != null) {
                fields[field]?.append(c)
                return
            }
            if (state.skip) return
            val flow = flowOf(state)
            // Runs of spaces collapse, as in HTML: a note's label brings its own.
            if (c == ' ' && (flow.text.isEmpty() || flow.text.last() == ' ' || flow.text.last() == '\n')) return
            Dashes.append(flow.text, c)
        }

        private fun byteChar(c: Char): Char = if (c.code < 0x80) c else String(byteArrayOf(c.code.toByte()), charset)[0]

        private fun paragraph() {
            if (state.skip || state.field != null) return
            flush(flowOf(state))
        }

        private fun flush(flow: Flow) {
            endRun(flow)
            val raw = flow.text
            var end = raw.length
            while (end > 0 && raw[end - 1].isWhitespace()) end--
            val content = raw.substring(0, end)
            val spans = flow.spans.mapNotNull { s -> minOf(s.end, end).let { e -> if (e > s.start) s.copy(end = e) else null } }.withoutStackedSuperscript()
            raw.setLength(0)
            flow.spans.clear()
            flow.runStart = 0
            flow.runState = state
            if (content.isBlank()) return
            val level = headingStyles[state.style] ?: if (state.outline in 0..8) state.outline + 1 else 0
            if (level > 0 && flow === main) flow.blocks += Block.Heading(content, level.coerceAtMost(3), spans)
            else flow.blocks += ParagraphSplitter.split(content, spans, if (state.centered) ParagraphKind.CENTERED else ParagraphKind.NORMAL)
        }

        /** Index just after the `}` that closes the group the reader is in. */
        private fun groupEnd(from: Int): Int {
            var level = 1
            var i = from
            while (i < bytes.size) {
                when (bytes[i].toInt().toChar()) {
                    '\\' -> i++
                    '{' -> level++
                    '}' -> if (--level == 0) return i
                }
                i++
            }
            return bytes.size
        }

        private fun ByteArray.startsWith(at: Int, prefix: String): Boolean =
            at + prefix.length <= size && prefix.indices.all { this[at + it].toInt().toChar() == prefix[it] }
    }

    private const val MAX_DEPTH = 500
    private val STYLE_ENTRY = Regex("""\{[^{}]*?\\s(\d+)[^{}]*?\s([^\\;{}]+);""")
    private val HEADING_NAME = Regex("heading\\s*([1-9])", RegexOption.IGNORE_CASE)
}
