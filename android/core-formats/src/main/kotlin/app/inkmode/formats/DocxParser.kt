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
import org.jsoup.parser.Parser

/**
 * Word documents (DOCX): paragraphs with their heading styles, bold, italic, raised and lowered
 * text, pictures, footnotes. Fonts, sizes, colours and page setup are dropped, as publisher CSS is.
 */
internal object DocxParser {

    const val DOCUMENT_PATH = "word/document.xml"

    fun parse(file: File, fallbackTitle: String): Book = try {
        ZipFile(file).use { zip -> Reader(zip, file, fallbackTitle).read() }
    } catch (e: BookParseException) {
        throw e
    } catch (e: Exception) {
        throw BookParseException("Broken DOCX: ${e.message}", e)
    }

    private class Reader(private val zip: ZipFile, private val file: File, private val fallbackTitle: String) {

        private val budget = ReadBudget()
        private val styles = mutableMapOf<String, String>()
        private val images = mutableMapOf<String, String>()
        /** Footnote ids in the order their references appear: the number each note shows. */
        private val footnoteNumbers = linkedMapOf<String, Int>()

        fun read(): Book {
            val document = xml(DOCUMENT_PATH) ?: throw BookParseException("No $DOCUMENT_PATH")
            xml("word/styles.xml")?.select("w|style")?.forEach { style ->
                val id = style.attr("w:styleId")
                val name = style.selectFirst("w|name")?.attr("w:val")
                if (id.isNotEmpty() && name != null) styles[id] = name.lowercase()
            }
            xml("word/_rels/document.xml.rels")?.select("Relationship")?.forEach { rel ->
                if (rel.attr("Type").endsWith("/image") && rel.attr("TargetMode") != "External") {
                    images[rel.attr("Id")] = EpubParser.resolvePath("word", rel.attr("Target"))
                }
            }
            val body = document.selectFirst("w|body") ?: throw BookParseException("DOCX has no body")
            val main = Converter().apply { container(body) }.blocks

            val notesTitle = if (core("dc|language")?.startsWith("ru") == true) "Примечания" else "Notes"
            val notes = Converter()
            val anchors = mutableMapOf<String, FlatBook.Anchor>()
            if (footnoteNumbers.isNotEmpty()) {
                val footnotes = xml("word/footnotes.xml")?.select("w|footnote")?.associateBy { it.attr("w:id") }.orEmpty()
                notes.blocks += Block.Heading(notesTitle, 1)
                for ((id, number) in footnoteNumbers) {
                    val note = footnotes[id] ?: continue
                    anchors[ref(id)] = FlatBook.Anchor(1, notes.blocks.size)
                    notes.label = number.toString()
                    notes.container(note)
                }
            }
            val meta = BookMeta(
                title = core("dc|title") ?: main.firstNotNullOfOrNull { (it as? Block.Heading)?.text?.replace('\n', ' ') } ?: fallbackTitle,
                authors = listOfNotNull(core("dc|creator")),
                language = core("dc|language"),
            )
            val docs = if (anchors.isEmpty()) listOf(main) else listOf(main, notes.blocks)
            return FlatBook.of(meta, docs, anchors, EpubParser.resources(file))
        }

        private var coreXml: Document? = null
        private var coreRead = false

        private fun core(query: String): String? {
            if (!coreRead) {
                coreRead = true
                coreXml = xml("docProps/core.xml")
            }
            return coreXml?.selectFirst(query)?.text()?.trim()?.ifEmpty { null }
        }

        /** Blocks of one flow of text: the body, or one footnote. */
        private inner class Converter {
            val blocks = mutableListOf<Block>()
            /** The number the next paragraph starts with, in bold: set for each footnote. */
            var label: String? = null

            private val text = StringBuilder()
            private val spans = mutableListOf<Span>()
            private var nesting = 0

            fun container(element: Element) {
                if (nesting++ > MAX_DEPTH) return
                for (child in element.children()) {
                    when (child.normalName()) {
                        "w:p" -> paragraph(child)
                        "w:tbl" -> child.select("w|tr").forEach(::row)
                        "w:sdt", "w:sdtcontent", "w:customxml", "w:ins", "w:smarttag" -> container(child)
                    }
                }
                nesting--
            }

            private fun row(row: Element) {
                for ((i, cell) in row.select("> w|tc").withIndex()) {
                    if (i > 0) appendText(" | ")
                    for (p in cell.select("w|p")) inline(p)
                }
                flush(ParagraphKind.NORMAL, 0)
            }

            private fun paragraph(p: Element) {
                val properties = p.selectFirst("> w|pPr")
                val style = properties?.selectFirst("> w|pStyle")?.attr("w:val")?.let { styles[it] ?: it.lowercase() }.orEmpty()
                val outline = properties?.selectFirst("> w|outlineLvl")?.attr("w:val")?.toIntOrNull()
                val level = when {
                    style == "title" -> 1
                    HEADING.matches(style) -> style.filter(Char::isDigit).toIntOrNull() ?: 1
                    outline != null && outline < 9 -> outline + 1
                    else -> 0
                }
                val kind = when {
                    "quote" in style -> ParagraphKind.QUOTE
                    properties?.selectFirst("> w|jc")?.attr("w:val") == "center" -> ParagraphKind.CENTERED
                    else -> ParagraphKind.NORMAL
                }
                label?.let {
                    text.append(it).append(' ')
                    spans += Span(0, it.length, SpanStyle.BOLD)
                    label = null
                }
                inline(p)
                flush(kind, level)
            }

            /** Runs in document order, through hyperlinks, insertions and fields; deletions are skipped. */
            private fun inline(element: Element) {
                for (child in element.children()) {
                    when (child.normalName()) {
                        "w:r" -> run(child)
                        "w:hyperlink", "w:ins", "w:smarttag", "w:fldsimple", "w:sdt", "w:sdtcontent", "w:customxml" -> inline(child)
                    }
                }
            }

            private fun run(r: Element) {
                val properties = r.selectFirst("> w|rPr")
                val styles = buildList {
                    if (properties.isOn("w|b")) add(SpanStyle.BOLD)
                    if (properties.isOn("w|i")) add(SpanStyle.ITALIC)
                    when (properties?.selectFirst("> w|vertAlign")?.attr("w:val")) {
                        "superscript" -> add(SpanStyle.SUPERSCRIPT)
                        "subscript" -> add(SpanStyle.SUBSCRIPT)
                    }
                }
                val start = text.length
                for (child in r.children()) {
                    when (child.normalName()) {
                        "w:t" -> appendText(child.wholeText())
                        "w:tab" -> appendText(" ")
                        "w:br", "w:cr" -> if (child.attr("w:type").isEmpty() || child.attr("w:type") == "textWrapping") appendLineBreak()
                        "w:nobreakhyphen" -> text.append('‑')
                        "w:footnotereference" -> footnote(child.attr("w:id"))
                        "w:drawing", "w:pict" -> picture(child)
                    }
                }
                if (text.length > start) for (style in styles) spans += Span(start, text.length, style)
            }

            private fun footnote(id: String) {
                if (id.isEmpty()) return
                val number = footnoteNumbers.getOrPut(id) { footnoteNumbers.size + 1 }
                val start = text.length
                text.append(number)
                spans += Span(start, text.length, SpanStyle.FOOTNOTE_REF, ref(id))
            }

            private fun picture(element: Element) {
                val id = element.selectFirst("a|blip")?.attr("r:embed")?.ifEmpty { null }
                    ?: element.selectFirst("v|imagedata")?.attr("r:id")?.ifEmpty { null }
                    ?: return
                val path = images[id] ?: return
                // A picture splits the paragraph: the reader shows pictures as blocks of their own.
                flush(ParagraphKind.NORMAL, 0)
                blocks += Block.Image(path)
            }

            /** Runs of spaces collapse to one, as in HTML: documents pad with them, and a note's label adds its own. */
            private fun appendText(raw: String) {
                for (ch in raw) {
                    if (ch.isWhitespace() && ch != NBSP) {
                        if (text.isNotEmpty() && text.last() != ' ' && text.last() != '\n') Dashes.append(text, ' ')
                    } else {
                        Dashes.append(text, ch)
                    }
                }
            }

            private fun appendLineBreak() {
                if (text.isEmpty()) return
                if (text.last() == ' ') text.setLength(text.length - 1)
                text.append('\n')
            }

            private fun flush(kind: ParagraphKind, level: Int) {
                var end = text.length
                while (end > 0 && text[end - 1].isWhitespace()) end--
                var begin = 0
                while (begin < end && text[begin].isWhitespace()) begin++
                val content = text.substring(begin, end)
                val clipped = spans.mapNotNull { s ->
                    val from = (s.start - begin).coerceAtLeast(0)
                    val to = (s.end - begin).coerceAtMost(content.length)
                    if (to > from) s.copy(start = from, end = to) else null
                }.withoutStackedSuperscript()
                text.setLength(0)
                spans.clear()
                if (content.isEmpty()) return
                if (level > 0) blocks += Block.Heading(content, level.coerceAtMost(3), clipped)
                else blocks += ParagraphSplitter.split(content, clipped, kind)
            }
        }

        /** A toggle such as `<w:b/>`: on unless its value says off. */
        private fun Element?.isOn(query: String): Boolean {
            val toggle = this?.selectFirst("> $query") ?: return false
            return toggle.attr("w:val").lowercase() !in setOf("0", "false", "off", "none")
        }

        private fun xml(path: String): Document? {
            val entry = zip.getEntry(path) ?: return null
            val bytes = zip.getInputStream(entry).use { it.readBounded(Limits.DOCUMENT_BYTES, path, entry.size) }
            budget.spend(bytes.size.toLong())
            return Jsoup.parse(String(bytes, Charsets.UTF_8), "", Parser.xmlParser())
        }
    }

    private fun ref(id: String) = "footnote:$id"

    private const val MAX_DEPTH = 100
    private const val NBSP = '\u00A0'
    private val HEADING = Regex("heading ?[1-9]")
}
