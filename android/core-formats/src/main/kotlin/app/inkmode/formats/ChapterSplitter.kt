package app.inkmode.formats

import app.inkmode.model.Block
import app.inkmode.model.ParagraphKind
import app.inkmode.model.SpanStyle

/**
 * Splits one source document into chapters. Many books put several chapters in one file, and a chapter
 * is laid out as a whole, so one huge document (a TXT without headings, a giant EPUB file) would make
 * opening the book slow.
 *
 * A new part starts before each top-level heading that follows real content, and wherever a part
 * would grow beyond [MAX_CHARS]. Each part starts on a new page, so a forced cut leaves the page
 * before it short; to make that look meant, the cut goes before the last section start in the second
 * half of the part (a section number, a "* * *", a short bold line), if there is one.
 */
internal object ChapterSplitter {

    const val MAX_CHARS = 50_000

    /** Content needed before a heading for it to start a new part, so "BOOK ONE" + "CHAPTER I" stay together. */
    const val MIN_CHARS_BEFORE_HEADING = 2_000

    /** Ranges of block indices, one per part. Always at least one range, even for no blocks. */
    fun split(blocks: List<Block>, maxChars: Int = MAX_CHARS): List<IntRange> {
        if (blocks.isEmpty()) return listOf(IntRange(0, -1))
        val parts = mutableListOf<IntRange>()
        var start = 0
        var chars = 0
        // The last section start in the second half of the current part, and the characters before it.
        var section = -1
        var charsBeforeSection = 0
        for (i in blocks.indices) {
            val block = blocks[i]
            val headingCut = block is Block.Heading && block.level <= 2 && chars >= MIN_CHARS_BEFORE_HEADING
            val sizeCut = chars + block.length > maxChars
            if (i > start && (headingCut || sizeCut)) {
                val at = if (!headingCut && section > start) section else i
                parts += start until at
                chars = if (at == i) 0 else chars - charsBeforeSection
                start = at
                section = -1
            }
            if (i > start && chars >= maxChars / 2 && startsSection(block)) {
                section = i
                charsBeforeSection = chars
            }
            chars += block.length
        }
        parts += start until blocks.size
        return parts
    }

    private fun startsSection(block: Block): Boolean = when (block) {
        is Block.Heading, Block.Separator -> true
        is Block.Paragraph -> block.text.length <= SECTION_MAX_CHARS && (
            block.kind == ParagraphKind.CENTERED || SECTION_MARK.matches(block.text) ||
                block.spans.filter { it.style == SpanStyle.BOLD }.sumOf { it.end - it.start } >= block.text.trim().length
            )
        is Block.Image, Block.FixedPage -> false
    }

    private const val SECTION_MAX_CHARS = 80

    /** "11", "XII", "* * *", "§ 3". */
    private val SECTION_MARK = Regex("[\\p{N}IVXLCDMivxlcdm*§·•.\\s—–-]+")
}
