package app.inkmode.layout

/**
 * Keeps dashes from starting a line. A line that begins with "—" reads like dialogue and breaks the
 * sentence visually; book typesetting keeps the dash with the word before it.
 *
 * Two cases:
 * - "слово — слово": the space before the dash becomes a no-break space. Same length, offsets unchanged.
 * - "word—word": the line breaker may break before an unspaced dash, so a word joiner (U+2060) is
 *   inserted before it. That shifts offsets, so the result maps positions back to the original text.
 */
class DashBinding private constructor(
    val text: String,
    /** Indices in [text] where a joiner was inserted, ascending. */
    private val inserted: IntArray,
) {
    /** Offset in the original text for an offset in [text]. */
    fun toSource(displayOffset: Int): Int = displayOffset - countBefore(displayOffset)

    /** Offset in [text] for an offset in the original text; a joiner counts as part of the dash after it. */
    fun toDisplay(sourceOffset: Int): Int {
        var shift = 0
        for ((k, index) in inserted.withIndex()) {
            if (index - k < sourceOffset) shift++ else break
        }
        return sourceOffset + shift
    }

    private fun countBefore(displayOffset: Int): Int {
        var low = 0
        var high = inserted.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (inserted[mid] < displayOffset) low = mid + 1 else high = mid
        }
        return low
    }

    companion object {
        private const val WORD_JOINER = '⁠'
        private const val NO_BREAK_SPACE = ' '

        fun of(source: String): DashBinding {
            if (source.none { it in DASHES }) return DashBinding(source, IntArray(0))
            val out = StringBuilder(source.length + 4)
            val inserted = ArrayList<Int>()
            for (i in source.indices) {
                val ch = source[i]
                if (ch in DASHES && i > 0) {
                    val prev = source[i - 1]
                    if (prev == ' ') {
                        out.setCharAt(out.length - 1, NO_BREAK_SPACE)
                    } else if (!prev.isWhitespace() && prev != WORD_JOINER) {
                        inserted += out.length
                        out.append(WORD_JOINER)
                    }
                }
                out.append(ch)
            }
            return DashBinding(out.toString(), inserted.toIntArray())
        }

        private const val DASHES = "—–"
    }
}
