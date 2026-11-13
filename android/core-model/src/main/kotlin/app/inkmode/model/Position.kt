package app.inkmode.model

/**
 * A place in the book that survives any change of font, size or screen: a character, not a page.
 * The reader keeps the position of the first character on the current page.
 */
data class Position(
    val chapter: Int,
    val block: Int,
    /** Character offset inside the block text. */
    val offset: Int,
) : Comparable<Position> {

    override fun compareTo(other: Position): Int = compareValuesBy(this, other, { it.chapter }, { it.block }, { it.offset })

    /** Compact form for storage, e.g. "3:120:45". */
    fun serialize(): String = "$chapter:$block:$offset"

    companion object {
        val START = Position(0, 0, 0)

        fun parse(value: String?): Position? {
            val parts = value?.split(':') ?: return null
            if (parts.size != 3) return null
            val numbers = parts.map { it.toIntOrNull() ?: return null }
            if (numbers.any { it < 0 }) return null
            return Position(numbers[0], numbers[1], numbers[2])
        }
    }
}
