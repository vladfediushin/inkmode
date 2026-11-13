package app.inkmode.formats

import app.inkmode.model.Block
import app.inkmode.model.Book
import app.inkmode.model.BookMeta
import app.inkmode.model.Chapter
import app.inkmode.model.Position
import app.inkmode.model.ResourceProvider
import app.inkmode.model.TocEntry

/**
 * A book from documents that are plain runs of blocks, with no contents of their own (HTML, DOCX):
 * chapters cut by [ChapterSplitter], contents from the first two heading levels.
 */
internal object FlatBook {

    /** Where a note starts: the document and the block index in it. */
    class Anchor(val doc: Int, val block: Int)

    /**
     * @param docs the main text, then for example the notes; each starts a chapter of its own.
     * @param notes footnote keys of [app.inkmode.model.Span.ref] by where the note starts.
     */
    fun of(meta: BookMeta, docs: List<List<Block>>, notes: Map<String, Anchor> = emptyMap(), resources: ResourceProvider = ResourceProvider.None): Book {
        val chapters = mutableListOf<Chapter>()
        val toc = mutableListOf<TocEntry>()
        val docPositions = mutableListOf<(Int) -> Position>()
        for (blocks in docs) {
            if (blocks.isEmpty()) {
                docPositions += { Position(maxOf(0, chapters.lastIndex), 0, 0) }
                continue
            }
            val parts = ChapterSplitter.split(blocks)
            val first = chapters.size
            for (range in parts) chapters += Chapter(null, blocks.subList(range.first, range.last + 1).toList())
            val positionOf = { index: Int ->
                val part = parts.indexOfLast { it.first <= index }.coerceAtLeast(0)
                Position(first + part, index - parts[part].first, 0)
            }
            docPositions += positionOf
            for ((index, block) in blocks.withIndex()) {
                if (block is Block.Heading && block.level <= 2) toc += TocEntry(block.text.replace('\n', ' '), positionOf(index), block.level - 1)
            }
        }
        if (chapters.isEmpty()) throw BookParseException("Nothing to read")
        val titled = chapters.mapIndexed { index, chapter ->
            val title = toc.firstOrNull { it.position.chapter == index && it.position.block == 0 }?.title
                ?: chapter.blocks.firstNotNullOfOrNull { (it as? Block.Heading)?.text?.replace('\n', ' ') }
            Chapter(title, chapter.blocks)
        }
        val positions = notes.mapNotNull { (ref, anchor) -> docPositions.getOrNull(anchor.doc)?.let { ref to it(anchor.block) } }.toMap()
        return Book(meta, titled, toc, resources, positions)
    }
}
