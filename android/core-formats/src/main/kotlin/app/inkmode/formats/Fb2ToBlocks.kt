package app.inkmode.formats

import app.inkmode.model.Block
import app.inkmode.model.ParagraphKind
import app.inkmode.model.Span
import app.inkmode.model.SpanStyle
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode

/**
 * Turns one FB2 `body` into blocks. FB2 is already pure structure, so unlike [HtmlToBlocks] nothing is
 * guessed from classes: every tag maps to one kind of block or span. The body arrives one top-level
 * element at a time, so a big book never sits in memory as a whole DOM.
 *
 * @param notesTitle null for the main text; for a notes or comments body, the title it gets if it has none.
 */
internal class Fb2ToBlocks(private val notesTitle: String?) {

    val isNotes: Boolean get() = notesTitle != null

    val blocks = mutableListOf<Block>()

    /** Block indices where chapters start: each top-level section of the main text is a chapter of its own. */
    val chapterStarts = mutableListOf(0)

    /** Contents entries by the index of their heading block. */
    val toc = mutableListOf<TocMark>()

    /** Ids inside a notes body: links to them are footnote markers. */
    val ids = mutableSetOf<String>()

    /** Of a notes body: each id by the index of the block its top-level section starts at. */
    val noteStarts = mutableMapOf<String, Int>()

    /** Coverpage image from the description, shown before the first element unless the body starts with it. */
    var cover: String? = null

    /**
     * Links without `type="note"` by block index: whether they point to a note is known only after
     * the notes body is read.
     */
    private val links = mutableMapOf<Int, MutableList<Link>>()

    /** Elements being converted inside one another; see [MAX_DEPTH]. */
    private var nesting = 0
    private var stanzasInPoem = 0
    private var stanzaGap = false

    class TocMark(val title: String, val level: Int, val block: Int)

    private class Link(val start: Int, val end: Int, val target: String)

    private val text = StringBuilder()
    private val spans = mutableListOf<Span>()
    private val pendingLinks = mutableListOf<Link>()

    /** A child of `body`, complete with its subtree. */
    fun add(element: Element) {
        val name = element.fb2Name
        cover?.let { id ->
            if (name != "image" || imageId(element) != id) blocks += Block.Image(id)
            cover = null
        }
        if (notesTitle != null) {
            if (blocks.isEmpty() && name != "title") addTitle(notesTitle)
            element.select("[id]").forEach {
                ids += it.id()
                noteStarts.putIfAbsent(it.id(), blocks.size)
            }
        }
        when {
            name == "title" -> bodyTitle(element)
            name == "section" && !isNotes -> {
                chapterStarts += blocks.size
                section(element, 1)
                chapterStarts += blocks.size
            }
            name == "section" -> section(element, 1)
            else -> block(element, ParagraphKind.NORMAL)
        }
    }

    /** Adds footnote markers to links that turned out to point into a notes body. */
    fun markNoteLinks(noteIds: Set<String>) {
        for ((index, candidates) in links) {
            val markers = candidates.filter { it.target in noteIds }.map { Span(it.start, it.end, SpanStyle.FOOTNOTE_REF, it.target) }
            if (markers.isEmpty()) continue
            blocks[index] = when (val block = blocks[index]) {
                is Block.Paragraph -> block.copy(spans = (block.spans + markers).withoutStackedSuperscript())
                is Block.Heading -> block.copy(spans = (block.spans + markers).withoutStackedSuperscript())
                else -> block
            }
        }
        links.clear()
    }

    private fun bodyTitle(title: Element) {
        titleLines(title)
        val heading = takeHeading(1)
        when {
            notesTitle == null -> heading?.let { blocks += it }
            heading != null -> {
                toc += TocMark(heading.text.replace('\n', ' '), 0, blocks.size)
                blocks += heading
            }
            blocks.isEmpty() -> addTitle(notesTitle)
        }
    }

    private fun addTitle(title: String) {
        toc += TocMark(title, 0, blocks.size)
        blocks += Block.Heading(title, 1)
    }

    private fun section(element: Element, depth: Int) {
        if (nesting > MAX_DEPTH) return plainText(element, ParagraphKind.NORMAL)
        nesting++
        for (child in element.childNodes()) {
            if (child !is Element) {
                blockNode(child, ParagraphKind.NORMAL)
                continue
            }
            when (child.fb2Name) {
                "title" -> if (isNotes) noteTitle(child) else sectionTitle(child, depth)
                "section" -> section(child, depth + 1)
                else -> block(child, ParagraphKind.NORMAL)
            }
        }
        // A note label with nothing after it.
        flush(ParagraphKind.NORMAL)
        nesting--
    }

    private fun sectionTitle(title: Element, depth: Int) {
        titleLines(title)
        val heading = takeHeading(depth.coerceAtMost(3)) ?: return
        toc += TocMark(heading.text.replace('\n', ' '), depth - 1, blocks.size)
        blocks += heading
    }

    /**
     * A note is usually titled with just its number. A heading per note would scatter a page of short
     * notes, so the number starts the note's first paragraph instead, in bold.
     */
    private fun noteTitle(title: Element) {
        flush(ParagraphKind.NORMAL)
        titleLines(title)
        val trimmed = text.trim()
        if (trimmed.length > MAX_NOTE_LABEL || '\n' in trimmed) {
            takeHeading(3)?.let { blocks += it }
            return
        }
        val label = take() ?: return
        spans.clear()
        pendingLinks.clear()
        text.append(label).append(' ')
        spans += Span(0, label.length, SpanStyle.BOLD)
    }

    private fun blockNode(node: Node, kind: ParagraphKind) {
        when (node) {
            is Element -> block(node, kind)
            is TextNode -> if (!node.isBlank) {
                appendText(node.wholeText)
                flush(kind)
            }
        }
    }

    private fun block(element: Element, kind: ParagraphKind) {
        if (nesting > MAX_DEPTH) return plainText(element, kind)
        nesting++
        when (element.fb2Name) {
            "p", "text-author", "date" -> paragraph(element, kind)
            "subtitle" -> paragraph(element, if (kind == ParagraphKind.NORMAL) ParagraphKind.CENTERED else kind)
            "v" -> paragraph(element, verseKind(kind))
            "poem" -> {
                stanzasInPoem = 0
                children(element, kind)
            }
            "stanza" -> {
                stanzaGap = stanzasInPoem++ > 0
                children(element, kind)
            }
            "empty-line" -> Unit
            "image" -> image(element)
            "epigraph" -> children(element, ParagraphKind.EPIGRAPH)
            "cite" -> children(element, if (kind == ParagraphKind.EPIGRAPH) kind else ParagraphKind.QUOTE)
            // A poem or stanza title, or a section title in an unexpected place.
            "title" -> {
                titleLines(element)
                flush(if (kind == ParagraphKind.NORMAL || kind == ParagraphKind.POEM) ParagraphKind.CENTERED else kind)
            }
            "table" -> element.getAllElements().filter { it.fb2Name == "tr" }.forEach { row(it, kind) }
            in CONTAINERS -> children(element, kind)
            // Unknown tags: keep their text, as blocks if they wrap blocks.
            else -> if (element.children().any { it.fb2Name in BLOCKS }) children(element, kind) else paragraph(element, kind)
        }
        nesting--
    }

    /** Real books nest a few levels; thousands would overflow the stack, so deeper content is kept as plain text. */
    private fun plainText(element: Element, kind: ParagraphKind) {
        appendText(element.wholeText())
        flush(kind)
    }

    /** Verse keeps the epigraph look inside an epigraph; the first line of a later stanza gets a gap above. */
    private fun verseKind(kind: ParagraphKind): ParagraphKind = when {
        kind == ParagraphKind.EPIGRAPH -> kind
        stanzaGap -> ParagraphKind.POEM_STANZA.also { stanzaGap = false }
        else -> ParagraphKind.POEM
    }

    private fun children(element: Element, kind: ParagraphKind) {
        for (child in element.childNodes()) blockNode(child, kind)
    }

    private fun paragraph(element: Element, kind: ParagraphKind) {
        for (child in element.childNodes()) inline(child, kind)
        flush(kind)
    }

    /** Tables are rare in fiction and the reader has no table layout: each row becomes a paragraph. */
    private fun row(row: Element, kind: ParagraphKind) {
        for ((i, cell) in row.children().withIndex()) {
            if (i > 0) appendText(" | ")
            for (child in cell.childNodes()) inline(child, kind)
        }
        flush(kind)
    }

    /** The lines of a title, one per `p`, joined with line breaks into one heading. */
    private fun titleLines(title: Element) {
        for (child in title.childNodes()) {
            if (child is Element && child.fb2Name == "empty-line") continue
            if (child is Element && child.fb2Name in setOf("p", "subtitle")) appendLineBreak()
            inline(child, ParagraphKind.NORMAL)
        }
    }

    private fun image(element: Element) {
        val id = imageId(element) ?: return
        flush(ParagraphKind.NORMAL)
        blocks += Block.Image(id, element.attr("alt").ifEmpty { element.attr("title") }.ifEmpty { null })
    }

    private fun inline(node: Node, kind: ParagraphKind) {
        when (node) {
            is TextNode -> appendText(node.wholeText)
            is Element -> if (nesting > MAX_DEPTH) appendText(node.wholeText()) else inlineElement(node, kind)
        }
    }

    private fun inlineElement(node: Element, kind: ParagraphKind) {
        nesting++
        when (val name = node.fb2Name) {
            "image" -> {
                // An image inside a paragraph splits it: the reader shows images as their own blocks.
                flush(kind)
                image(node)
            }
            "a" -> link(node, kind)
            else -> {
                val start = text.length
                for (child in node.childNodes()) inline(child, kind)
                val style = STYLES[name]
                if (style != null && text.length > start) spans += Span(start, text.length, style)
            }
        }
        nesting--
    }

    private fun link(a: Element, kind: ParagraphKind) {
        val start = text.length
        for (child in a.childNodes()) inline(child, kind)
        val target = a.attrAnyPrefix("href")?.takeIf { it.startsWith('#') }?.substring(1) ?: return
        if (text.length == start) return
        if (a.attr("type") == "note") {
            spans += Span(start, text.length, SpanStyle.FOOTNOTE_REF, target)
        } else {
            pendingLinks += Link(start, text.length, target)
        }
    }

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
        if (text.isNotEmpty() && text.last() != '\n') text.append('\n')
    }

    /** Ends the paragraph collected so far; a very long one becomes several blocks, see [ParagraphSplitter]. */
    private fun flush(kind: ParagraphKind) {
        val content = take() ?: return
        val parts = ParagraphSplitter.parts(content)
        val clipped = takeSpans(content.length, parts)
        for ((part, range) in parts.withIndex()) {
            blocks += Block.Paragraph(content.substring(range), clipped.within(range), ParagraphSplitter.kindOf(kind, part))
        }
    }

    private fun takeHeading(level: Int): Block.Heading? {
        val content = take() ?: return null
        return Block.Heading(content, level, takeSpans(content.length))
    }

    /** The text collected so far without trailing whitespace, or null if there is none. */
    private fun take(): String? {
        var end = text.length
        while (end > 0 && text[end - 1].isWhitespace() && text[end - 1] != NBSP) end--
        val content = text.substring(0, end)
        text.setLength(0)
        if (content.isEmpty()) {
            spans.clear()
            pendingLinks.clear()
            return null
        }
        return content
    }

    /**
     * Spans of the text about to be added, clipped to its end. Its links are kept for [markNoteLinks],
     * under the block each of [parts] becomes.
     */
    private fun takeSpans(end: Int, parts: List<IntRange> = listOf(0 until end)): List<Span> {
        val clipped = spans.mapNotNull { s -> minOf(s.end, end).let { e -> if (e > s.start) s.copy(end = e) else null } }
            .withoutStackedSuperscript()
        for ((part, range) in parts.withIndex()) {
            for (link in pendingLinks) {
                val start = maxOf(link.start, range.first)
                val e = minOf(link.end, range.last + 1)
                if (e > start) links.getOrPut(blocks.size + part) { mutableListOf() } += Link(start - range.first, e - range.first, link.target)
            }
        }
        spans.clear()
        pendingLinks.clear()
        return clipped
    }

    private companion object {
        const val NBSP = '\u00A0'
        const val MAX_NOTE_LABEL = 12
        const val MAX_DEPTH = 200
        val STYLES = mapOf(
            "emphasis" to SpanStyle.ITALIC,
            "strong" to SpanStyle.BOLD,
            "sup" to SpanStyle.SUPERSCRIPT,
            "sub" to SpanStyle.SUBSCRIPT,
            // Not FB2, but found in files converted from HTML.
            "i" to SpanStyle.ITALIC,
            "em" to SpanStyle.ITALIC,
            "b" to SpanStyle.BOLD,
        )
        val CONTAINERS = setOf("poem", "stanza", "annotation", "section", "div")
        val BLOCKS = setOf(
            "p", "v", "subtitle", "text-author", "date", "empty-line", "image", "epigraph", "cite",
            "poem", "stanza", "title", "table", "section", "annotation",
        )
    }
}

/** Tag name without its namespace prefix: files use `fb:`, `l:`, `xlink:` or none at all. */
internal val Element.fb2Name: String get() = normalName().substringAfter(':')

/** An attribute under any namespace prefix, e.g. `l:href` and `xlink:href` alike. */
internal fun Element.attrAnyPrefix(name: String): String? =
    attributes().firstOrNull { it.key == name || it.key.endsWith(":$name") }?.value

/** The binary id an `image` refers to by `#id`; external images are not supported. */
internal fun imageId(image: Element): String? {
    val href = image.attrAnyPrefix("href")?.trim().orEmpty()
    return when {
        href.startsWith('#') -> href.substring(1).ifEmpty { null }
        href.isNotEmpty() && ':' !in href && '/' !in href -> href
        else -> null
    }
}
