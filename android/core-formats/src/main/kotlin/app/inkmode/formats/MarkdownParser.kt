package app.inkmode.formats

import app.inkmode.model.Block
import app.inkmode.model.Book
import app.inkmode.model.BookMeta
import app.inkmode.model.ParagraphKind
import app.inkmode.model.Span
import app.inkmode.model.SpanStyle

/**
 * Markdown, as books and notes are written in it: headings, paragraphs, emphasis, quotes, lists,
 * rules, footnotes (`[^1]`). Links keep their text; pictures, HTML and code formatting are dropped.
 */
internal object MarkdownParser {

    fun parse(text: String, fallbackTitle: String): Book {
        val lines = text.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val notes = mutableMapOf<String, MutableList<String>>()
        val body = mutableListOf<String>()
        var currentNote: MutableList<String>? = null
        for (line in lines) {
            val definition = NOTE_DEFINITION.find(line)
            when {
                definition != null -> currentNote = mutableListOf(definition.groupValues[2]).also { notes[definition.groupValues[1]] = it }
                currentNote != null && line.startsWith("    ") -> currentNote += line.trim()
                else -> {
                    if (line.isNotBlank()) currentNote = null
                    if (currentNote == null) body += line
                }
            }
        }

        val blocks = mutableListOf<Block>()
        val paragraph = StringBuilder()
        var kind = ParagraphKind.NORMAL
        var fence = false
        fun flush() {
            val raw = paragraph.toString().trim()
            paragraph.setLength(0)
            if (raw.isNotEmpty()) blocks += paragraphs(raw, kind)
            kind = ParagraphKind.NORMAL
        }
        for (line in body) {
            val trimmed = line.trim()
            if (trimmed.startsWith("```") || trimmed.startsWith("~~~")) {
                flush()
                fence = !fence
                continue
            }
            if (fence) {
                if (paragraph.isNotEmpty()) paragraph.append('\n')
                paragraph.append(line)
                continue
            }
            val heading = HEADING.find(line)
            when {
                trimmed.isEmpty() -> flush()
                heading != null -> {
                    flush()
                    val level = heading.groupValues[1].length
                    val (text, spans) = styled(heading.groupValues[2].trimEnd('#', ' '))
                    if (text.isNotEmpty()) blocks += Block.Heading(text, level.coerceAtMost(3), spans)
                }
                RULE.matches(trimmed) -> {
                    flush()
                    blocks += Block.Separator
                }
                trimmed.startsWith(">") -> {
                    if (kind != ParagraphKind.QUOTE) flush()
                    kind = ParagraphKind.QUOTE
                    if (paragraph.isNotEmpty()) paragraph.append(' ')
                    paragraph.append(trimmed.trimStart('>', ' '))
                }
                LIST_ITEM.containsMatchIn(line) || ORDERED.containsMatchIn(line) -> {
                    // Each item a paragraph of its own; a bullet for the unnumbered ones.
                    flush()
                    paragraph.append(if (LIST_ITEM.containsMatchIn(line)) "• " + LIST_ITEM.replace(line, "") else line.trim())
                }
                else -> {
                    if (paragraph.isNotEmpty()) paragraph.append(if (line.endsWith("  ")) '\n' else ' ')
                    paragraph.append(trimmed)
                }
            }
        }
        flush()

        val docs = mutableListOf<List<Block>>(blocks)
        val anchors = mutableMapOf<String, FlatBook.Anchor>()
        if (notes.isNotEmpty()) {
            val noteBlocks = mutableListOf<Block>(Block.Heading("Notes", 1))
            for ((label, text) in notes) {
                anchors[noteRef(label)] = FlatBook.Anchor(1, noteBlocks.size)
                val (noteText, spans) = styled("$label ${text.joinToString(" ")}")
                noteBlocks += Block.Paragraph(noteText, listOf(Span(0, label.length, SpanStyle.BOLD)) + spans)
            }
            docs += noteBlocks
        }
        if (blocks.isEmpty()) throw BookParseException("Markdown has no readable content")
        val meta = BookMeta(blocks.firstNotNullOfOrNull { (it as? Block.Heading)?.takeIf { h -> h.level == 1 }?.text } ?: fallbackTitle)
        return FlatBook.of(meta, docs, anchors)
    }

    private fun paragraphs(raw: String, kind: ParagraphKind): List<Block> {
        val (text, spans) = styled(raw)
        return ParagraphSplitter.split(text, spans, kind)
    }

    /**
     * Inline markup to text and spans: `**bold**`, `*italic*` or `_italic_`, `[^n]` note markers,
     * `[text](url)` links as their text; images and `code` marks dropped.
     */
    private fun styled(raw: String): Pair<String, List<Span>> {
        val out = StringBuilder()
        val spans = mutableListOf<Span>()
        val open = mutableMapOf<String, Int>()
        var i = 0
        while (i < raw.length) {
            val rest = raw.substring(i)
            val note = NOTE_REF.matchAt(raw, i)
            val image = IMAGE.matchAt(raw, i)
            val link = LINK.matchAt(raw, i)
            when {
                rest.startsWith("\\") && i + 1 < raw.length -> { Dashes.append(out, raw[i + 1]); i += 2 }
                note != null -> {
                    val start = out.length
                    out.append(note.groupValues[1])
                    spans += Span(start, out.length, SpanStyle.FOOTNOTE_REF, noteRef(note.groupValues[1]))
                    i += note.value.length
                }
                image != null -> i += image.value.length
                link != null -> {
                    val (text, inner) = styled(link.groupValues[1])
                    val start = out.length
                    out.append(text)
                    spans += inner.map { it.copy(start = it.start + start, end = it.end + start) }
                    i += link.value.length
                }
                rest.startsWith("**") || rest.startsWith("__") -> { toggle(open, rest.substring(0, 2), out.length, spans, SpanStyle.BOLD); i += 2 }
                (rest.startsWith("*") || rest.startsWith("_")) && emphasisAt(raw, i) -> { toggle(open, rest.substring(0, 1), out.length, spans, SpanStyle.ITALIC); i += 1 }
                rest.startsWith("`") -> i += 1
                else -> { Dashes.append(out, raw[i]); i++ }
            }
        }
        return out.toString() to spans.filter { it.end > it.start && it.end <= out.length }
    }

    /** An underscore inside a word (snake_case) is a letter, not emphasis. */
    private fun emphasisAt(raw: String, i: Int): Boolean {
        if (raw[i] != '_') return true
        val before = raw.getOrNull(i - 1)
        val after = raw.getOrNull(i + 1)
        return !(before != null && before.isLetterOrDigit() && after != null && after.isLetterOrDigit())
    }

    private fun toggle(open: MutableMap<String, Int>, mark: String, at: Int, spans: MutableList<Span>, style: SpanStyle) {
        val start = open.remove(mark)
        if (start == null) open[mark] = at else spans += Span(start, at, style)
    }

    private fun noteRef(label: String) = "md-note:$label"

    private val HEADING = Regex("^ {0,3}(#{1,6})\\s+(.*)$")
    private val RULE = Regex("^([-*_])( *\\1){2,}$")
    private val LIST_ITEM = Regex("^\\s*([-*+])\\s+")
    private val ORDERED = Regex("^\\s*\\d+[.)]\\s+")
    private val NOTE_DEFINITION = Regex("^\\[\\^([^\\]]+)]:\\s*(.*)$")
    private val NOTE_REF = Regex("\\[\\^([^\\]]+)]")
    private val IMAGE = Regex("!\\[[^\\]]*]\\([^)]*\\)")
    private val LINK = Regex("\\[([^\\]]+)]\\([^)]*\\)")
}
