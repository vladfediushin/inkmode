package app.inkmode.formats

import app.inkmode.model.Block
import app.inkmode.model.Book
import app.inkmode.model.BookMeta
import java.io.File
import app.inkmode.model.ResourceProvider
import org.jsoup.Jsoup
import org.jsoup.nodes.Document

/**
 * A single HTML file, as saved from a browser or exported by an editor. Pictures are not part of
 * the file, so they are left out; notes are found by their in-page links, as in an EPUB.
 */
internal object HtmlParser {

    fun parse(file: File, fallbackTitle: String): Book {
        val bytes = file.inputStream().use { it.readBounded(Limits.DOCUMENT_BYTES, "HTML file", file.length()) }
        val doc = Jsoup.parse(TextDecoder.decode(bytes))
        return fromHtml(doc, fallbackTitle)
    }

    /**
     * A book from one HTML document. Without [keepImages] pictures are dropped, having nowhere to come
     * from; the other parameters override what the document itself says.
     */
    fun fromHtml(
        doc: Document,
        fallbackTitle: String,
        resolve: (String) -> String = { it },
        resources: ResourceProvider = ResourceProvider.None,
        keepImages: Boolean = false,
        title: String? = null,
        authors: List<String> = emptyList(),
        language: String? = null,
        cover: String? = null,
    ): Book {
        val converted = HtmlToBlocks(resolve).convert(doc.body())
        val blocks = if (keepImages) converted.blocks.toList() else converted.blocks.filter { it !is Block.Image }
        if (blocks.isEmpty()) throw BookParseException("HTML has no readable content")
        // Indices shift where images were dropped.
        val kept = IntArray(converted.blocks.size + 1)
        var count = 0
        for ((i, block) in converted.blocks.withIndex()) {
            kept[i] = count
            if (keepImages || block !is Block.Image) count++
        }
        kept[converted.blocks.size] = count
        // The document's own page breaks start new chapters, which begin on a new page, as in the original.
        val starts = (listOf(0) + converted.pageBreaks.map { kept[it] }).filter { it < blocks.size }.distinct()
        val docs = starts.mapIndexed { i, start -> blocks.subList(start, starts.getOrElse(i + 1) { blocks.size }) }
        val notes = converted.noteRefs.mapNotNull { ref ->
            if (!ref.startsWith('#')) return@mapNotNull null
            val index = converted.anchors[ref.substring(1)] ?: return@mapNotNull null
            val block = kept[index].coerceAtMost(blocks.lastIndex)
            val doc = starts.indexOfLast { it <= block }
            ref to FlatBook.Anchor(doc, block - starts[doc])
        }.toMap()
        val meta = BookMeta(
            title = title ?: doc.title().trim().ifEmpty { null }
                ?: blocks.firstNotNullOfOrNull { (it as? Block.Heading)?.text?.replace('\n', ' ') }
                ?: fallbackTitle,
            authors = authors.ifEmpty { doc.select("meta[name=author]").map { it.attr("content").trim() }.filter { it.isNotEmpty() } },
            language = language ?: doc.selectFirst("html")?.attr("lang")?.trim()?.ifEmpty { null },
            cover = cover,
        )
        return FlatBook.of(meta, docs, notes, resources)
    }
}
