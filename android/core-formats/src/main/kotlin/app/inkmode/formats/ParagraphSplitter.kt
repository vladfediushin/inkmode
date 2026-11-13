package app.inkmode.formats

import app.inkmode.model.Block
import app.inkmode.model.ParagraphKind
import app.inkmode.model.Span

/**
 * Cuts paragraphs too long to lay out as one block. A block is laid out whole, so one paragraph of
 * millions of characters (a TXT on one line, a `<pre>`, a `<p>` full of `<br>`) would be one huge
 * layout that [ChapterSplitter] cannot cut. Cuts fall on line breaks, else after sentences, else
 * between words; parts after the first are [ParagraphKind.CONTINUATION] so no indent shows up mid-paragraph.
 */
internal object ParagraphSplitter {

    const val MAX_CHARS = 8_000

    fun split(text: String, spans: List<Span>, kind: ParagraphKind, maxChars: Int = MAX_CHARS): List<Block.Paragraph> {
        if (text.length <= maxChars) return listOf(Block.Paragraph(text, spans, kind))
        return parts(text, maxChars).mapIndexed { part, range ->
            Block.Paragraph(text.substring(range), spans.within(range), kindOf(kind, part))
        }
    }

    /** Ranges of [text], one per part, without the whitespace they were cut at. */
    fun parts(text: String, maxChars: Int = MAX_CHARS): List<IntRange> {
        if (text.length <= maxChars) return listOf(text.indices)
        val parts = mutableListOf<IntRange>()
        var start = 0
        while (start < text.length) {
            val cut = if (text.length - start <= maxChars) text.length else cutBefore(text, start, start + maxChars)
            var end = cut
            while (end > start && text[end - 1].isWhitespace()) end--
            if (end > start) parts += start until end
            start = cut
            while (start < text.length && text[start].isWhitespace()) start++
        }
        return parts
    }

    fun kindOf(kind: ParagraphKind, part: Int): ParagraphKind = when {
        part == 0 -> kind
        kind == ParagraphKind.NORMAL -> ParagraphKind.CONTINUATION
        // The gap above a stanza belongs to its first line only.
        kind == ParagraphKind.POEM_STANZA -> ParagraphKind.POEM
        else -> kind
    }

    /** Where to end a part that starts at [start] and may not reach [limit]; parts are at least half the maximum. */
    private fun cutBefore(text: String, start: Int, limit: Int): Int {
        val min = start + (limit - start) / 2
        val lineBreak = text.lastIndexOf('\n', limit - 1)
        if (lineBreak > min) return lineBreak
        var space = -1
        for (i in limit - 1 downTo min + 1) {
            if (text[i] != ' ') continue
            if (endsSentence(text, i)) return i
            if (space < 0) space = i
        }
        if (space >= 0) return space
        return if (text[limit - 1].isHighSurrogate()) limit - 1 else limit
    }

    /** A space after ".", "!", "?" or "…", possibly followed by a closing quote or bracket. */
    private fun endsSentence(text: String, space: Int): Boolean {
        var i = space - 1
        if (i > 0 && text[i] in CLOSERS) i--
        return i >= 0 && text[i] in SENTENCE_ENDS
    }

    private const val SENTENCE_ENDS = ".!?…"
    private const val CLOSERS = "\"'»”’)]"
}

/** The spans that overlap [range], moved to offsets inside it. */
internal fun List<Span>.within(range: IntRange): List<Span> = mapNotNull { span ->
    val start = maxOf(span.start, range.first)
    val end = minOf(span.end, range.last + 1)
    if (end > start) span.copy(start = start - range.first, end = end - range.first) else null
}
