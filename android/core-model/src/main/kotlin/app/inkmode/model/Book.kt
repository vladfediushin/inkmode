package app.inkmode.model

/**
 * A book reduced to plain structure: chapters of blocks. Publisher styling is dropped on import,
 * so every format ends up in this same shape and goes through one layout engine.
 */
class Book(
    val meta: BookMeta,
    val chapters: List<Chapter>,
    val toc: List<TocEntry>,
    val resources: ResourceProvider = ResourceProvider.None,
    /** Where each footnote starts, by the key its markers carry in [Span.ref]. */
    val notes: Map<String, Position> = emptyMap(),
    /**
     * For a fixed-layout book, the engine that draws its pages; its chapters are then one per page,
     * each holding a single [Block.FixedPage]. Null for a book of text.
     */
    val fixed: FixedDocument? = null,
) {
    /** Character offsets where each chapter starts in the whole book; the last item is the total length. */
    private val chapterStarts: IntArray = IntArray(chapters.size + 1).also { starts ->
        for (i in chapters.indices) starts[i + 1] = starts[i] + chapters[i].length
    }

    val length: Int get() = chapterStarts[chapters.size]

    /** Offset of [position] counted in characters from the start of the book. */
    fun charIndexOf(position: Position): Int {
        require(position.chapter in chapters.indices) { "No chapter ${position.chapter}" }
        return chapterStarts[position.chapter] + chapters[position.chapter].charIndexOf(position.block, position.offset)
    }

    /** The position of the character [charIndex] counts from the start of the book: the reverse of [charIndexOf]. */
    fun positionAt(charIndex: Int): Position {
        if (chapters.isEmpty()) return Position.START
        val chapter = lastStartAtOrBefore(chapterStarts, chapters.size, charIndex)
        val (block, offset) = chapters[chapter].blockAt(charIndex - chapterStarts[chapter])
        return clamp(Position(chapter, block, offset))
    }

    /**
     * The paragraphs of the note [ref], to show over the page: from where it starts up to a heading,
     * the next note, the end of its chapter, or a length that would no longer fit a short popup.
     * A heading the note starts with (its title, often just the number) is left out.
     */
    fun note(ref: String): List<Block.Paragraph> {
        val start = notes[ref] ?: return emptyList()
        val blocks = chapters.getOrNull(start.chapter)?.blocks ?: return emptyList()
        val next = notes.values.filter { it.chapter == start.chapter && it.block > start.block }.minOfOrNull { it.block } ?: blocks.size
        val out = mutableListOf<Block.Paragraph>()
        var length = 0
        for (i in start.block until minOf(next, blocks.size)) {
            when (val block = blocks[i]) {
                is Block.Heading -> if (out.isNotEmpty()) break
                is Block.Paragraph -> {
                    out += block
                    length += block.length
                }
                else -> Unit
            }
            if (out.size >= MAX_NOTE_PARAGRAPHS || length >= MAX_NOTE_LENGTH) break
        }
        return out
    }

    /**
     * Places where [query] occurs, in reading order, at most [limit]: case does not matter, nor ё
     * against е. Each with a few words around it for the list of results.
     */
    fun search(query: String, limit: Int = MAX_HITS): List<SearchHit> {
        val needle = foldForSearch(query.trim())
        if (needle.isEmpty()) return emptyList()
        val hits = mutableListOf<SearchHit>()
        for ((c, chapter) in chapters.withIndex()) {
            for ((b, block) in chapter.blocks.withIndex()) {
                val text = when (block) {
                    is Block.Paragraph -> block.text
                    is Block.Heading -> block.text
                    else -> continue
                }
                // Folding keeps the length, so offsets in it are offsets in the text.
                val folded = foldForSearch(text)
                var from = 0
                while (true) {
                    val at = folded.indexOf(needle, from)
                    if (at < 0) break
                    hits += hitAt(Position(c, b, at), text, at, at + needle.length)
                    if (hits.size >= limit) return hits
                    from = at + needle.length
                }
            }
        }
        return hits
    }

    private fun hitAt(position: Position, text: String, start: Int, end: Int): SearchHit {
        var from = maxOf(0, start - SNIPPET_AROUND)
        var to = minOf(text.length, end + SNIPPET_AROUND)
        // Whole words at both ends.
        if (from > 0) text.indexOf(' ', from).takeIf { it in from until start }?.let { from = it + 1 }
        if (to < text.length) text.lastIndexOf(' ', to).takeIf { it >= end }?.let { to = it }
        val prefix = if (from > 0) "…" else ""
        val suffix = if (to < text.length) "…" else ""
        val snippet = prefix + text.substring(from, to).replace('\n', ' ') + suffix
        return SearchHit(position, snippet, prefix.length + start - from, prefix.length + end - from)
    }

    /** Share of the book before [position], from 0 to 1. Counted in characters, so no pagination is needed. */
    fun progress(position: Position): Float =
        if (length == 0) 0f else charIndexOf(position).toFloat() / length

    /** Brings a stored position back into range, for example after the book was re-imported differently. */
    fun clamp(position: Position): Position {
        if (chapters.isEmpty()) return Position.START
        val chapter = position.chapter.coerceIn(0, chapters.lastIndex)
        val blocks = chapters[chapter].blocks
        if (blocks.isEmpty()) return Position(chapter, 0, 0)
        val block = position.block.coerceIn(0, blocks.lastIndex)
        val offset = position.offset.coerceIn(0, maxOf(0, blocks[block].length - 1))
        return Position(chapter, block, offset)
    }
}

/** A document of fixed pages, opened by its engine; closed when the book is. Sizes in points. */
interface FixedDocument : AutoCloseable {
    val pageCount: Int

    /** Width and height of page [index] as it is shown: without what is cut off, rotated as the file says. */
    fun pageSize(index: Int): PageSize
}

data class PageSize(val width: Float, val height: Float)

data class BookMeta(
    val title: String,
    val authors: List<String> = emptyList(),
    /** BCP 47 tag such as "ru" or "en-US", used for line breaking and hyphenation. */
    val language: String? = null,
    /** The cover image, as a path for [Book.resources]; null when the book has none. */
    val cover: String? = null,
)

class Chapter(
    val title: String?,
    val blocks: List<Block>,
) {
    private val blockStarts: IntArray = IntArray(blocks.size + 1).also { starts ->
        for (i in blocks.indices) starts[i + 1] = starts[i] + blocks[i].length
    }

    val length: Int get() = blockStarts[blocks.size]

    /** The block holding the character [charIndex] counts from the start of the chapter, and the offset in it. */
    fun blockAt(charIndex: Int): Pair<Int, Int> {
        if (blocks.isEmpty()) return 0 to 0
        val block = lastStartAtOrBefore(blockStarts, blocks.size, charIndex)
        return block to charIndex - blockStarts[block]
    }

    fun charIndexOf(block: Int, offset: Int): Int {
        if (blocks.isEmpty()) return 0
        val b = block.coerceIn(0, blocks.lastIndex)
        return blockStarts[b] + offset.coerceIn(0, blocks[b].length)
    }
}

data class TocEntry(
    val title: String,
    val position: Position,
    /** Nesting depth, 0 for top-level entries. */
    val level: Int = 0,
)

/** Images and other binary parts of the book, looked up by the path used in [Block.Image]. */
fun interface ResourceProvider {
    fun open(path: String): ByteArray?

    companion object {
        val None = ResourceProvider { null }
    }
}

/** A place [Book.search] found: the match is [start, end) of [snippet]. */
data class SearchHit(val position: Position, val snippet: String, val start: Int, val end: Int)

/** Lower case, ё as е: one character for one, so offsets stay the same. */
internal fun foldForSearch(text: String): String {
    val out = CharArray(text.length)
    for (i in text.indices) {
        val c = text[i].lowercaseChar()
        out[i] = if (c == 'ё') 'е' else c
    }
    return String(out)
}

private const val MAX_HITS = 300
private const val SNIPPET_AROUND = 40
private const val MAX_NOTE_PARAGRAPHS = 12
private const val MAX_NOTE_LENGTH = 4000

/**
 * The last of the first [count] items of the ascending [starts] that is at most [value], or 0. Of
 * several equal starts (empty items) it picks the last: the item that actually holds [value].
 */
private fun lastStartAtOrBefore(starts: IntArray, count: Int, value: Int): Int {
    var low = 0
    var high = count - 1
    while (low < high) {
        val mid = (low + high + 1) / 2
        if (starts[mid] <= value) low = mid else high = mid - 1
    }
    return low
}
