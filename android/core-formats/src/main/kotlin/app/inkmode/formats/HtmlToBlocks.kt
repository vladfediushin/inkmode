package app.inkmode.formats

import app.inkmode.model.Block
import app.inkmode.model.ParagraphKind
import app.inkmode.model.Span
import app.inkmode.model.SpanStyle
import org.jsoup.nodes.Element
import org.jsoup.nodes.TextNode

/**
 * Turns one XHTML document into blocks. Only structure survives: paragraphs, headings,
 * emphasis, footnote markers, images. Publisher CSS is ignored on purpose.
 *
 * @param resolve turns an `src`/`href` from this document into a path inside the book.
 */
internal class HtmlToBlocks(private val resolve: (String) -> String) {

    val blocks = mutableListOf<Block>()

    /** Element id → index of the block it starts at, for table-of-contents links. */
    val anchors = mutableMapOf<String, Int>()

    /** Where footnote markers point, resolved like any href: the keys of the book's notes. */
    val noteRefs = mutableSetOf<String>()

    /** Block indices where the document asks for a new page (MOBI `mbp:pagebreak`), ascending. */
    val pageBreaks = mutableListOf<Int>()

    private val text = StringBuilder()
    private val spans = mutableListOf<Span>()
    private val pendingIds = mutableListOf<String>()
    private var headingLevel = 0

    fun convert(body: Element): HtmlToBlocks {
        visitChildren(body, ParagraphKind.NORMAL, 0)
        flush(ParagraphKind.NORMAL)
        // Ids at the very end point past the last block; keep them on the last one.
        pendingIds.forEach { anchors.putIfAbsent(it, maxOf(0, blocks.lastIndex)) }
        return this
    }

    private fun visitChildren(element: Element, kind: ParagraphKind, depth: Int) {
        for (child in element.childNodes()) {
            when (child) {
                is TextNode -> appendText(child.wholeText)
                is Element -> visitElement(child, kind, depth + 1)
            }
        }
    }

    private fun visitElement(element: Element, kind: ParagraphKind, depth: Int) {
        val name = element.normalName().substringAfter(':')
        if (name in SKIPPED || isBoilerplate(element)) return
        if (depth > MAX_DEPTH) {
            // Real books nest a few levels; thousands would overflow the stack, so deeper content is plain text.
            appendText(element.wholeText())
            return
        }
        val image = when (name) {
            "img", "image" -> element
            "svg" -> element.selectFirst("image")
            else -> null
        }
        val heading = HEADING.matches(name) && headingLevel == 0
        // Text before a block ends there, so an id on the block points at the block, not at that text.
        if (heading || image != null || name == "hr" || name in BLOCK_TAGS) flush(kind)
        element.id().takeIf { it.isNotEmpty() }?.let { pendingIds += it }

        when {
            name == "pagebreak" -> {
                flush(kind)
                if (blocks.isNotEmpty() && pageBreaks.lastOrNull() != blocks.size) pageBreaks += blocks.size
                // jsoup does not know the tag is empty: written as <mbp:pagebreak/>, it wraps what follows.
                visitChildren(element, kind, depth)
            }
            name == "br" -> appendLineBreak()
            image != null -> addImage(image)
            name == "svg" -> Unit
            name == "hr" -> addBlock(Block.Separator)
            heading -> {
                headingLevel = name[1].digitToInt()
                visitChildren(element, kind, depth)
                flush(kind)
                headingLevel = 0
            }
            name in BLOCK_TAGS -> {
                val inner = kindOf(element, name, kind)
                visitChildren(element, inner, depth)
                flush(inner)
            }
            else -> {
                val style = inlineStyle(element, name)
                val start = text.length
                visitChildren(element, kind, depth)
                if (style != null && text.length > start) {
                    val ref = if (style == SpanStyle.FOOTNOTE_REF) element.attr("href").takeIf { it.isNotEmpty() }?.let(resolve) else null
                    ref?.let { noteRefs += it }
                    spans += Span(start, text.length, style, ref)
                }
            }
        }
    }

    /** Character by character through [Dashes], as in FB2: EPUBs made from old text files keep its "--" too. */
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

    private fun addImage(element: Element) {
        val src = element.attr("src").ifEmpty { element.attr("xlink:href") }.ifEmpty { element.attr("href") }
        if (src.isEmpty()) return
        // An image inside a paragraph splits it (the text before it is already flushed): images are blocks of their own.
        addBlock(Block.Image(resolve(src), element.attr("alt").ifEmpty { null }))
    }

    private fun flush(kind: ParagraphKind) {
        var end = text.length
        while (end > 0 && text[end - 1].isWhitespace() && text[end - 1] != NBSP) end--
        if (end == 0) {
            text.setLength(0)
            spans.clear()
            return
        }
        val content = text.substring(0, end)
        val clipped = spans.mapNotNull { s ->
            val e = minOf(s.end, end)
            if (e > s.start) s.copy(end = e) else null
        }.withoutStackedSuperscript()
        text.setLength(0)
        spans.clear()
        if (headingLevel > 0) {
            addBlock(Block.Heading(content, headingLevel.coerceAtMost(3), clipped))
        } else {
            ParagraphSplitter.split(content, clipped, kind).forEach(::addBlock)
        }
    }

    private fun addBlock(block: Block) {
        blocks += block
        pendingIds.forEach { anchors.putIfAbsent(it, blocks.lastIndex) }
        pendingIds.clear()
    }

    private fun kindOf(element: Element, name: String, parent: ParagraphKind): ParagraphKind {
        val cls = element.className().lowercase()
        return when {
            name == "blockquote" -> if (parent == ParagraphKind.EPIGRAPH) parent else ParagraphKind.QUOTE
            "epigraph" in cls -> ParagraphKind.EPIGRAPH
            POEM_CLASS.containsMatchIn(cls) -> ParagraphKind.POEM
            "center" in cls || element.attr("align").equals("center", ignoreCase = true) || name == "center" ->
                ParagraphKind.CENTERED
            else -> parent
        }
    }

    private fun inlineStyle(element: Element, name: String): SpanStyle? = when (name) {
        "em", "i", "cite", "dfn", "var" -> SpanStyle.ITALIC
        "strong", "b" -> SpanStyle.BOLD
        "sup" -> SpanStyle.SUPERSCRIPT
        "sub" -> SpanStyle.SUBSCRIPT
        "a" -> if (isNoteRef(element)) SpanStyle.FOOTNOTE_REF else null
        else -> null
    }

    private fun isNoteRef(a: Element): Boolean {
        if ("noteref" in a.attr("epub:type")) return true
        val href = a.attr("href")
        if ('#' !in href) return false
        val label = a.text().trim()
        return label.length in 1..4 && NOTE_LABEL.matches(label)
    }

    /** Project Gutenberg wraps books in license text; it is not part of the book. */
    private fun isBoilerplate(element: Element): Boolean =
        element.id() == "pg-header" || element.id() == "pg-footer" || element.hasClass("pg-boilerplate")

    private companion object {
        const val NBSP = ' '
        const val MAX_DEPTH = 200
        val HEADING = Regex("h[1-6]")
        val POEM_CLASS = Regex("poem|verse|stanza|poetry")
        val NOTE_LABEL = Regex("[\\[(]?[0-9*†‡a-z]{1,3}[\\])]?")
        val SKIPPED = setOf("head", "script", "style", "title", "template", "noscript")
        val BLOCK_TAGS = setOf(
            "p", "div", "section", "article", "header", "footer", "main", "aside", "nav", "body",
            "blockquote", "li", "ul", "ol", "dl", "dt", "dd", "table", "thead", "tbody", "tfoot", "tr", "td", "th",
            "figure", "figcaption", "pre", "address", "center", "hgroup",
        )
    }
}
