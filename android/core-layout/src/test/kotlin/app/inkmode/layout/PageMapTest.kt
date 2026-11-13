package app.inkmode.layout

import app.inkmode.model.Position
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PageMapTest {

    private val map = PageMap(
        listOf(
            listOf(Position(0, 0, 0), Position(0, 3, 0), Position(0, 7, 20)),
            emptyList(),
            listOf(Position(2, 0, 0), Position(2, 4, 10)),
        ),
    )

    @Test
    fun `pages are counted across chapters, empty ones included`() {
        assertEquals(5, map.pageCount)
        assertEquals(0, map.indexOf(PageRef(0, 0)))
        assertEquals(2, map.indexOf(PageRef(0, 2)))
        assertEquals(3, map.indexOf(PageRef(2, 0)))
        assertEquals(4, map.indexOf(PageRef(2, 1)))
    }

    @Test
    fun `a position belongs to the last page starting at or before it`() {
        assertEquals(0, map.indexOf(Position(0, 2, 99)))
        assertEquals(1, map.indexOf(Position(0, 3, 0)))
        assertEquals(2, map.indexOf(Position(0, 9, 0)))
        assertEquals(4, map.indexOf(Position(2, 4, 10)))
        assertEquals(3, map.indexOf(Position(1, 0, 0)), "an empty chapter points to the page after it")
    }

    @Test
    fun `a page index leads to where that page starts`() {
        assertEquals(Position(0, 7, 20), map.startOf(2))
        assertEquals(Position(2, 0, 0), map.startOf(3))
        assertEquals(Position(2, 4, 10), map.startOf(99), "clamped to the last page")
        assertEquals(Position(0, 0, 0), map.startOf(-1))
        assertNull(PageMap(listOf(emptyList())).startOf(0))
    }
}
