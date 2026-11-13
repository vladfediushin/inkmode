package app.inkmode.formats

import app.inkmode.model.Block
import app.inkmode.model.Book
import app.inkmode.model.BookMeta
import app.inkmode.model.ParagraphKind
import app.inkmode.model.Span
import app.inkmode.model.SpanStyle
import java.io.File
import java.util.zip.ZipFile
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.TextNode
import org.jsoup.parser.Parser

/**
 * OpenDocument text (ODT, from LibreOffice and others): headings by outline level, paragraphs,
 * lists, tables as lines, bold, italic, raised and lowered text from the automatic styles,
 * pictures, footnotes. Fonts and layout are dropped.
 */
internal object OdtParser {

    const val CONTENT_PATH = "content.xml"
    private const val MIMETYPE = "application/vnd.oasis.opendocument.text"

    /** Whether [zip] is an ODT: its mimetype entry says so. */
    fun isOdt(zip: ZipFile): Boolean {
        val entry = zip.getEntry("mimetype") ?: return false
        return zip.getInputStream(entry).use { String(it.readUpTo(64), Charsets.US_ASCII).trim() } == MIMETYPE
    }

    fun parse(file: File, fallbackTitle: String): Book = try {
        ZipFile(file).use { zip -> Reader(zip, file, fallbackTitle).read() }
    } catch (e: BookParseException) {
        throw e
    } catch (e: Exception) {
        throw BookParseException("Broken ODT: ${e.message}", e)
    }

    private class TextStyle(val bold: Boolean, val italic: Boolean, val shift: SpanStyle?, val centered: Boolean)

    private class Reader(private val zip: ZipFile, private val file: File, private val fallbackTitle: String) {
        private val budget = ReadBudget()
        private val styles = mutableMapOf<String, TextStyle>()
        private val main = mutableListOf<Block>()
        private val notes = mutableListOf<Block>()
        private val anchors = mutableMapOf<String, FlatBook.Anchor>()
        private val text = StringBuilder()
        private val spans = mutableListOf<Span>()
        private var noteCount = 0
        private var inNote = false
        private var depth = 0

        fun read(): Book {
            val content = xml(CONTENT_PATH) ?: throw BookParseException("No $CONTENT_PATH")
            for (doc in listOfNotNull(xml("styles.xml"), content)) {
                for (style in doc.select("style|style")) {
                    val props = style.selectFirst("style|text-properties")
                    val para = style.selectFirst("style|paragraph-properties")
                    val position = props?.attr("style:text-position").orEmpty()
                    styles[style.attr("style:name")] = TextStyle(
                        bold = props?.attr("fo:font-weight") == "bold",
                        italic = props?.attr("fo:font-style") == "italic",
                        shift = when {
                            position.startsWith("super") || position.startsWith("33%") -> SpanStyle.SUPERSCRIPT
                            position.startsWith("sub") || position.startsWith("-33%") -> SpanStyle.SUBSCRIPT
                            else -> null
                        },
                        centered = para?.attr("fo:text-align") == "center",
                    )
                }
            }
            val body = content.selectFirst("office|text") ?: throw BookParseException("ODT has no text")
            blocks(body)
            val meta = xml("meta.xml")
            fun metaText(query: String) = meta?.selectFirst(query)?.text()?.trim()?.ifEmpty { null }
            val language = metaText("dc|language")
            val docs = mutableListOf<List<Block>>(main)
            if (anchors.isNotEmpty()) docs += listOf(Block.Heading(if (language?.startsWith("ru") == true) "Примечания" else "Notes", 1)) + notes
            if (main.isEmpty()) throw BookParseException("ODT has no readable content")
            return FlatBook.of(
                BookMeta(
                    title = metaText("dc|title") ?: main.firstNotNullOfOrNull { (it as? Block.Heading)?.text } ?: fallbackTitle,
                    authors = listOfNotNull(metaText("meta|initial-creator") ?: metaText("dc|creator")),
                    language = language,
                ),
                docs,
                // The notes chapter starts with its heading.
                anchors.mapValues { (_, a) -> FlatBook.Anchor(a.doc, a.block + 1) },
                EpubParser.resources(file),
            )
        }

        private fun out() = if (inNote) notes else main

        private fun blocks(parent: Element) {
            if (depth++ > MAX_DEPTH) return
            for (child in parent.children()) {
                when (child.normalName()) {
                    "text:h" -> paragraph(child, child.attr("text:outline-level").toIntOrNull() ?: 1)
                    "text:p" -> paragraph(child, 0)
                    "text:list" -> child.select("> text|list-item").forEach { item ->
                        text.append("• ")
                        blocks(item)
                    }
                    "table:table" -> child.select("table|table-row").forEach { row ->
                        for ((i, cell) in row.select("> table|table-cell").withIndex()) {
                            if (i > 0) text.append(" | ")
                            for (p in cell.select("text|p")) inline(p)
                        }
                        flush(0, false)
                    }
                    "text:section", "text:list-item", "text:list-header" -> blocks(child)
                }
            }
            depth--
        }

        private fun paragraph(p: Element, level: Int) {
            inline(p)
            flush(level, styles[p.attr("text:style-name")]?.centered == true)
        }

        private fun inline(element: Element) {
            for (node in element.childNodes()) {
                when (node) {
                    is TextNode -> append(node.wholeText)
                    is Element -> when (node.normalName()) {
                        "text:s" -> repeat((node.attr("text:c").toIntOrNull() ?: 1).coerceAtMost(8)) { append(" ") }
                        "text:tab" -> append(" ")
                        "text:line-break" -> text.append('\n')
                        "text:span" -> {
                            val start = text.length
                            inline(node)
                            styles[node.attr("text:style-name")]?.let { style ->
                                if (text.length > start) {
                                    if (style.bold) spans += Span(start, text.length, SpanStyle.BOLD)
                                    if (style.italic) spans += Span(start, text.length, SpanStyle.ITALIC)
                                    style.shift?.let { spans += Span(start, text.length, it) }
                                }
                            }
                        }
                        "text:a", "text:bookmark-ref", "text:reference-ref" -> inline(node)
                        "text:note" -> note(node)
                        "draw:frame" -> node.selectFirst("draw|image")?.attr("xlink:href")?.takeIf { it.isNotEmpty() && "://" !in it }?.let { href ->
                            flush(0, false)
                            out() += Block.Image(href.removePrefix("./"))
                        }
                    }
                }
            }
        }

        /** The marker here, the note's text into the notes chapter. */
        private fun note(note: Element) {
            if (inNote) return
            noteCount++
            val label = note.selectFirst("text|note-citation")?.text()?.trim()?.ifEmpty { null } ?: noteCount.toString()
            val ref = "odt-note:$noteCount"
            val start = text.length
            text.append(label)
            spans += Span(start, text.length, SpanStyle.FOOTNOTE_REF, ref)
            // The note body is set apart; the paragraph around the marker goes on afterwards.
            val savedText = text.toString()
            val savedSpans = spans.toList()
            text.setLength(0)
            spans.clear()
            inNote = true
            anchors[ref] = FlatBook.Anchor(1, notes.size)
            text.append(label).append(' ')
            spans += Span(0, label.length, SpanStyle.BOLD)
            note.selectFirst("text|note-body")?.let { blocks(it) }
            flush(0, false)
            inNote = false
            text.append(savedText)
            spans += savedSpans
        }

        private fun append(raw: String) {
            for (ch in raw) Dashes.append(text, ch)
        }

        private fun flush(level: Int, centered: Boolean) {
            var end = text.length
            while (end > 0 && text[end - 1].isWhitespace()) end--
            val content = text.substring(0, end)
            val clipped = spans.mapNotNull { s -> minOf(s.end, end).let { e -> if (e > s.start) s.copy(end = e) else null } }.withoutStackedSuperscript()
            text.setLength(0)
            spans.clear()
            if (content.isBlank()) return
            val target = out()
            if (level > 0 && !inNote) target += Block.Heading(content, level.coerceAtMost(3), clipped)
            else target += ParagraphSplitter.split(content, clipped, if (centered) ParagraphKind.CENTERED else ParagraphKind.NORMAL)
        }

        private fun xml(path: String): Document? {
            val entry = zip.getEntry(path) ?: return null
            val bytes = zip.getInputStream(entry).use { it.readBounded(Limits.DOCUMENT_BYTES, path, entry.size) }
            budget.spend(bytes.size.toLong())
            return Jsoup.parse(String(bytes, Charsets.UTF_8), "", Parser.xmlParser())
        }
    }

    private const val MAX_DEPTH = 100
}
