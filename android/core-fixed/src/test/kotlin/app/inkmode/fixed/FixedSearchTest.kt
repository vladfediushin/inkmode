package app.inkmode.fixed

import kotlin.test.Test
import kotlin.test.assertEquals

class FixedSearchTest {

    private val lines = listOf(
        PageLine("Старый город засыпал под шум", 100f),
        PageLine("дождя, и читатель листал стра-", 120f),
        PageLine("ницы ЁЛКИ.", 140f),
    )

    @Test
    fun findsAcrossLinesIgnoringCaseAndYo() {
        val found = FixedSearch.page(lines, "шум дождя", 10)
        assertEquals(1, found.size)
        assertEquals(100f, found[0].y)
        assertEquals(1, FixedSearch.page(lines, "елки", 10).size)
    }

    @Test
    fun joinsHyphenatedWords() {
        val found = FixedSearch.page(lines, "страницы", 10).single()
        assertEquals(120f, found.y)
        assertEquals("страницы", found.snippet.substring(found.start, found.end))
    }

    @Test
    fun firstWordsStartAtTheScreen() {
        assertEquals("дождя, и читатель…", FixedSearch.firstWords(lines, 120f, 20))
    }
}
