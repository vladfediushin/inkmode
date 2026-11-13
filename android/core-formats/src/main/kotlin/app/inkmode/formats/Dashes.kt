package app.inkmode.formats

/**
 * Plain-text typography from old archives: "--" and a spaced "-" stand for a dash, and Russian
 * dialogue lines start with "-- " or "- ". Shown as typed, they look like a typewriter, not a book.
 * Works character by character, so parsers that track span offsets while appending stay consistent.
 */
internal object Dashes {

    private const val DASH = '—'

    /** "1977--1979" is a range, set with the shorter en dash. */
    private const val RANGE_DASH = '–'

    /**
     * Appends [ch] to [text], turning "--", " - " and a leading "- " into a dash. "--" right after a digit
     * becomes an en dash: it is decided before the next character is seen, and a range is far more likely
     * there than a break in the sentence. Dashes already in the text are never changed.
     */
    fun append(text: StringBuilder, ch: Char) {
        val last = text.lastOrNull()
        when {
            ch == '-' && last == '-' && text.getOrNull(text.length - 2) != '-' ->
                text.setCharAt(text.length - 1, if (text.getOrNull(text.length - 2)?.isDigit() == true) RANGE_DASH else DASH)
            ch.isWhitespace() && last == '-' && (text.length == 1 || text[text.length - 2].isWhitespace()) -> {
                text.setCharAt(text.length - 1, DASH)
                text.append(ch)
            }
            else -> text.append(ch)
        }
    }

    fun normalize(source: String): String {
        if ('-' !in source) return source
        val out = StringBuilder(source.length)
        for (ch in source) append(out, ch)
        // A paragraph that is just "-" or ends in " -" has no following space to trigger the rule.
        if (out.lastOrNull() == '-' && (out.length == 1 || out[out.length - 2].isWhitespace())) out.setCharAt(out.length - 1, DASH)
        return out.toString()
    }
}
