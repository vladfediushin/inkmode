package app.inkmode.formats

import app.inkmode.model.Block
import app.inkmode.model.Book
import app.inkmode.model.BookMeta
import app.inkmode.model.Chapter
import app.inkmode.model.ParagraphKind
import app.inkmode.model.Position
import app.inkmode.model.TocEntry

/**
 * Plain text comes in two shapes: one paragraph per line, or hard-wrapped lines with blank lines
 * between paragraphs (Project Gutenberg and other old archives). Chapters are guessed from
 * short lines like "Chapter 3" or "Глава 3".
 */
object TxtParser {

    fun parse(text: String, title: String): Book {
        // lines() splits at \r\n, \n and \r alike, without normalised copies of the whole text.
        val lines = stripGutenbergBoilerplate(text.lines())
        val paragraphs = if (isHardWrapped(lines)) joinWrappedLines(lines) else lines.map { it.trim() }.filter { it.isNotEmpty() }

        val chapters = mutableListOf<Chapter>()
        val toc = mutableListOf<TocEntry>()
        var currentTitle: String? = null
        var current = mutableListOf<Block>()

        fun closeChapter() {
            if (current.isEmpty()) return
            ChapterSplitter.split(current).forEachIndexed { part, range ->
                chapters += Chapter(if (part == 0) currentTitle else null, current.subList(range.first, range.last + 1).toList())
            }
            current = mutableListOf()
        }

        for (paragraph in paragraphs.map { if (isSeparator(it)) it else Dashes.normalize(it) }) {
            when {
                isSeparator(paragraph) -> current += Block.Separator
                isChapterHeading(paragraph) -> {
                    closeChapter()
                    currentTitle = paragraph
                    toc += TocEntry(paragraph, Position(chapters.size, 0, 0))
                    current += Block.Heading(paragraph, level = 2)
                }
                else -> current += ParagraphSplitter.split(paragraph, emptyList(), ParagraphKind.NORMAL)
            }
        }
        closeChapter()

        if (chapters.isEmpty()) chapters += Chapter(null, emptyList())
        return Book(BookMeta(title), chapters, toc)
    }

    /**
     * Hard-wrapped text has short lines, regular blank lines and paragraphs that span several lines.
     * One-line-per-paragraph text has long lines and either few blank lines or one after every line.
     */
    internal fun isHardWrapped(lines: List<String>): Boolean {
        var nonEmpty = 0
        var blank = 0
        var groups = 0
        var inGroup = false
        val lengths = ArrayList<Int>()
        for (line in lines) {
            if (line.isBlank()) {
                blank++
                inGroup = false
            } else {
                nonEmpty++
                lengths += line.trimEnd().length
                if (!inGroup) groups++
                inGroup = true
            }
        }
        if (groups == 0) return false
        lengths.sort()
        val p90 = lengths[(lengths.size * 9) / 10]
        return nonEmpty.toFloat() / groups >= 1.5f &&
            blank.toFloat() / (blank + nonEmpty) >= 0.08f &&
            p90 <= MAX_WRAPPED_LINE
    }

    private fun joinWrappedLines(lines: List<String>): List<String> {
        val result = mutableListOf<String>()
        val current = StringBuilder()
        for (line in lines) {
            if (line.isBlank()) {
                if (current.isNotEmpty()) result += current.toString()
                current.clear()
            } else {
                if (current.isNotEmpty()) current.append(' ')
                current.append(line.trim())
            }
        }
        if (current.isNotEmpty()) result += current.toString()
        return result
    }

    private fun stripGutenbergBoilerplate(lines: List<String>): List<String> {
        val start = lines.indexOfFirst { it.startsWith("*** START OF") }
        val end = lines.indexOfFirst { it.startsWith("*** END OF") }
        return if (start >= 0 && end > start) lines.subList(start + 1, end) else lines
    }

    /**
     * "Chapter 3", "Глава первая", "Book One: The Beginning" — but not a sentence that merely
     * starts with "Part of…": after the keyword comes a number or at most a few words.
     */
    internal fun isChapterHeading(line: String): Boolean {
        if (line.length > MAX_HEADING_LENGTH) return false
        if (ROMAN_NUMERAL.matches(line)) return true
        val match = CHAPTER_WORD.matchEntire(line) ?: return false
        val rest = match.groupValues[2].trim().trimEnd('.', ':')
        return rest.isEmpty() || NUMBER_START.containsMatchIn(rest) || rest.split(WHITESPACE).size <= 3
    }

    private fun isSeparator(line: String) = SEPARATOR.matches(line)

    private const val MAX_HEADING_LENGTH = 80
    private const val MAX_WRAPPED_LINE = 100

    private val CHAPTER_WORD = Regex(
        "^(глава|часть|книга|том|пролог|эпилог|предисловие|послесловие|" +
            "chapter|part|book|volume|prologue|epilogue|preface|introduction|afterword)" +
            "(\\s+(.*)|[.:]?)$",
        setOf(RegexOption.IGNORE_CASE),
    )
    private val ROMAN_NUMERAL = Regex("^[IVXLC]{1,7}\\.?$")
    private val NUMBER_START = Regex("^(\\d+|[IVXLCDM]+)\\b")
    private val WHITESPACE = Regex("\\s+")
    private val SEPARATOR = Regex("^[*\\s]{3,}$|^[-—–]{3,}$")
}
