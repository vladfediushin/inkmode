package app.inkmode.fixed

/**
 * Search in the text of fixed pages, as [app.inkmode.model.Book.search] does in a book of text:
 * case does not matter, nor ё against е. A page's lines are joined with spaces, so a phrase
 * broken across lines is found; a word hyphenated at the end of a line is joined back.
 */
object FixedSearch {

    /** A place found on a page: [y] points down it, with a snippet whose [start, end) is the match. */
    data class Found(val y: Float, val snippet: String, val start: Int, val end: Int)

    fun page(lines: List<PageLine>, query: String, limit: Int): List<Found> {
        val needle = fold(query.trim())
        if (needle.isEmpty() || lines.isEmpty()) return emptyList()
        val text = StringBuilder()
        val starts = IntArray(lines.size)
        for ((i, line) in lines.withIndex()) {
            if (text.isNotEmpty()) {
                // "сло-" + "во" is one word again.
                if (text.endsWith("-") && text.length >= 2 && text[text.length - 2].isLetter() && line.text.firstOrNull()?.isLowerCase() == true) {
                    text.setLength(text.length - 1)
                } else {
                    text.append(' ')
                }
            }
            starts[i] = text.length
            text.append(line.text)
        }
        val folded = fold(text.toString())
        val out = mutableListOf<Found>()
        var from = 0
        while (out.size < limit) {
            val at = folded.indexOf(needle, from)
            if (at < 0) break
            val line = starts.indexOfLast { it <= at }.coerceAtLeast(0)
            out += snippet(text.toString(), at, at + needle.length, lines[line].y)
            from = at + needle.length
        }
        return out
    }

    /** The first words of the text from [y] down: what a bookmark shows. */
    fun firstWords(lines: List<PageLine>, y: Float, length: Int): String {
        val text = lines.filter { it.y >= y - 1f }.joinToString(" ") { it.text }.trim()
        if (text.length <= length) return text
        val cut = text.lastIndexOf(' ', length).takeIf { it > length / 2 } ?: length
        return text.substring(0, cut).trimEnd() + "…"
    }

    private fun snippet(text: String, start: Int, end: Int, y: Float): Found {
        var from = maxOf(0, start - AROUND)
        var to = minOf(text.length, end + AROUND)
        if (from > 0) text.indexOf(' ', from).takeIf { it in from until start }?.let { from = it + 1 }
        if (to < text.length) text.lastIndexOf(' ', to).takeIf { it >= end }?.let { to = it }
        val prefix = if (from > 0) "…" else ""
        val suffix = if (to < text.length) "…" else ""
        return Found(y, prefix + text.substring(from, to) + suffix, prefix.length + start - from, prefix.length + end - from)
    }

    /** Lower case, ё as е: one character for one, so offsets stay the same. */
    private fun fold(text: String): String {
        val out = CharArray(text.length)
        for (i in text.indices) {
            val c = text[i].lowercaseChar()
            out[i] = if (c == 'ё') 'е' else c
        }
        return String(out)
    }

    private const val AROUND = 40
}
