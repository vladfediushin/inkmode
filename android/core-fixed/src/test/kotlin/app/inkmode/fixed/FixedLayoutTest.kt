package app.inkmode.fixed

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FixedLayoutTest {

    /** A4-like pages, 600 × 800 points, on a 600 × 1000 px screen: scale 1, a page taller than nothing. */
    private fun pages(vararg heights: Float) = { i: Int -> PageRect(0f, 0f, 600f, heights[i]) }

    @Test
    fun pagedScreensOverlapByATenthAndLastEndsAtBottom() {
        val layout = FixedLayout(1, pages(2500f), 600, 1000, FixedMode.PAGED)
        // Steps of 900, the last pressed to the bottom: 0, 900, 1500.
        assertEquals(listOf(0f, 900f, 1500f), layout.pagedTops(0))
    }

    @Test
    fun pagedEveryPageStartsAtTheTop() {
        val layout = FixedLayout(2, pages(1500f, 1500f), 600, 1000, FixedMode.PAGED)
        var s = layout.first()
        val seen = mutableListOf(s.page to s.top)
        while (true) {
            s = layout.next(s) ?: break
            seen += s.page to s.top
        }
        assertEquals(listOf(0 to 0f, 0 to 500f, 1 to 0f, 1 to 500f), seen)
        // And back the same way.
        var b = layout.previous(s)!!
        assertEquals(1 to 0f, b.page to b.top)
        b = layout.previous(b)!!
        assertEquals(0 to 500f, b.page to b.top)
    }

    @Test
    fun pagedShortPageIsWholeAndCentred() {
        val layout = FixedLayout(1, pages(400f), 600, 1000, FixedMode.PAGED)
        val s = layout.first()
        assertNull(layout.next(s))
        assertNull(layout.previous(s))
        assertEquals(300f, s.pieces.single().y)
    }

    @Test
    fun pagedFindsTheScreenHoldingAPlace() {
        val layout = FixedLayout(1, pages(2500f), 600, 1000, FixedMode.PAGED)
        assertEquals(900f, layout.find(0, 1000f).top)
        assertEquals(1500f, layout.find(0, 2400f).top)
        assertEquals(0f, layout.find(0, 0f).top)
    }

    @Test
    fun widthFitScalesPages() {
        val layout = FixedLayout(1, { PageRect(0f, 0f, 300f, 1000f) }, 600, 1000, FixedMode.PAGED)
        assertEquals(2f, layout.scale(0))
        // 1000 points at scale 2 is 2000 px: screens of 500 points, steps of 450.
        assertEquals(listOf(0f, 450f, 500f), layout.pagedTops(0))
    }

    @Test
    fun cropMovesWhereScreensStart() {
        val layout = FixedLayout(1, { PageRect(50f, 100f, 350f, 900f) }, 600, 1000, FixedMode.PAGED)
        val s = layout.first()
        assertEquals(100f, s.top)
        assertEquals(2f, layout.scale(0))
    }

    @Test
    fun continuousStepsAcrossPageEdges() {
        val layout = FixedLayout(3, pages(800f, 800f, 800f), 600, 1000, FixedMode.CONTINUOUS, gap = 0f)
        val first = layout.first()
        assertEquals(2, first.pieces.size)
        val second = layout.next(first)!!
        // 900 px down the strip: 100 points into the second page.
        assertEquals(1 to 100f, second.page to second.top)
        val third = layout.next(second)!!
        // The strip is 2400 long; the last screen starts at 1400 = page 1, 600.
        assertEquals(1 to 600f, third.page to third.top)
        assertNull(layout.next(third))
        val back = layout.previous(third)!!
        // 900 up from 1400 is 500: page 0.
        assertEquals(0 to 500f, back.page to back.top)
        assertEquals(0 to 0f, layout.previous(back)!!.let { it.page to it.top })
    }

    @Test
    fun continuousWholeBookOnOneScreen() {
        val layout = FixedLayout(2, pages(300f, 300f), 600, 1000, FixedMode.CONTINUOUS, gap = 10f)
        val s = layout.first()
        assertNull(layout.next(s))
        assertEquals(2, s.pieces.size)
        assertEquals(310f, s.pieces[1].y)
    }

    @Test
    fun continuousFindClampsToTheLastScreen() {
        val layout = FixedLayout(2, pages(800f, 800f), 600, 1000, FixedMode.CONTINUOUS)
        val s = layout.find(1, 700f)
        assertEquals(0 to 600f, s.page to s.top)
        assertTrue(layout.next(s) == null)
    }
}

class FixedScrollTest {
    @Test
    fun scrollMovesByPixelsAndStopsAtBothEnds() {
        val layout = FixedLayout(2, { PageRect(0f, 0f, 600f, 800f) }, 600, 1000, FixedMode.SCROLL)
        var s = layout.first()
        s = layout.scrollBy(s, 250f)
        kotlin.test.assertEquals(0 to 250f, s.page to s.top)
        s = layout.scrollBy(s, 5000f)
        // The strip is 1600 long: the last screen starts at 600.
        kotlin.test.assertEquals(0 to 600f, s.page to s.top)
        kotlin.test.assertTrue(layout.isAtEnd(s))
        s = layout.scrollBy(s, -5000f)
        kotlin.test.assertEquals(0 to 0f, s.page to s.top)
        kotlin.test.assertTrue(!layout.isAtEnd(s))
    }

    private fun pages(vararg heights: Float) = { i: Int -> PageRect(0f, 0f, 600f, heights[i]) }

    @Test
    fun breaksFallBetweenPagesNotColumns() {
        val layout = FixedLayout(3, pages(600f, 600f, 600f), 600, 1000, FixedMode.SCROLL, gap = 10f)
        // Page 0 whole, the gap at 600, page 1 from 610 to the bottom.
        assertEquals(listOf(600f), layout.breaks(layout.first()))
        // Columns: parts 0 and 1 are one page, part 2 the next.
        val columns = FixedLayout(3, pages(300f, 300f, 600f), 600, 1000, FixedMode.SCROLL, gap = 10f, pageOf = { it / 2 }, columns = true)
        assertEquals(listOf(610f), columns.breaks(columns.first()))
        val paged = FixedLayout(2, pages(600f, 600f), 600, 1000, FixedMode.PAGED, gap = 10f)
        assertEquals(emptyList(), paged.breaks(paged.first()))
    }
}
