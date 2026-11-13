package app.inkmode.fixed

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MarginsTest {

    private val white = 0xFFFFFFFF.toInt()
    private val black = 0xFF000000.toInt()

    private fun page(width: Int, height: Int, paper: Int = white, draw: (IntArray) -> Unit = {}): IntArray =
        IntArray(width * height) { paper }.also(draw)

    private fun IntArray.rect(width: Int, x0: Int, y0: Int, x1: Int, y1: Int, color: Int) {
        for (y in y0 until y1) for (x in x0 until x1) this[y * width + x] = color
    }

    @Test
    fun findsTheTextBlock() {
        val p = page(100, 200) { it.rect(100, 20, 30, 80, 170, black) }
        val box = assertNotNull(Margins.content(p, 100, 200))
        assertEquals(Box(0.2f, 0.15f, 0.8f, 0.85f), box)
    }

    @Test
    fun blankPageHasNoContent() {
        assertNull(Margins.content(page(100, 200), 100, 200))
    }

    @Test
    fun aSpeckIsNotContent() {
        val p = page(100, 200) {
            it.rect(100, 20, 30, 80, 170, black)
            it.rect(100, 2, 2, 3, 3, black)
        }
        assertEquals(0.2f, Margins.content(p, 100, 200)!!.left)
    }

    @Test
    fun scanShadowAndGreyPaperAreSkipped() {
        val grey = 0xFFC8C8C8.toInt()
        val p = page(100, 200, paper = grey) {
            // A dark band down the left edge, as a book's spine casts in a scan.
            it.rect(100, 0, 0, 6, 200, 0xFF202020.toInt())
            it.rect(100, 20, 30, 80, 170, 0xFF303030.toInt())
        }
        val box = assertNotNull(Margins.content(p, 100, 200))
        assertEquals(Box(0.2f, 0.15f, 0.8f, 0.85f), box)
    }

    @Test
    fun oneWidePageDoesNotUndoTheCrop() {
        val usual = Box(0.2f, 0.1f, 0.8f, 0.9f)
        val boxes = List(11) { usual } + Box(0.02f, 0.1f, 0.98f, 0.9f)
        val combined = assertNotNull(Margins.combine(boxes))
        assertTrue(combined.left > 0.15f && combined.right < 0.85f)
    }

    @Test
    fun sampleLeavesCoversOutAndSpreads() {
        val s = Margins.sample(300)
        assertEquals(12, s.size)
        assertEquals(2, s.first())
        assertEquals(298, s.last())
        assertEquals(listOf(0, 1, 2), Margins.sample(3))
    }

    @Test
    fun cropRoundTrips() {
        val crop = Crop(Box(0.1f, 0.2f, 0.9f, 0.8f), Box(0.15f, 0.2f, 0.95f, 0.8f))
        assertEquals(crop, Crop.decode(crop.encode()))
        assertEquals(crop.odd, crop.of(0))
        assertEquals(crop.even, crop.of(1))
    }

    @Test
    fun findsTheGutterOfTwoColumns() {
        val p = page(200, 200) {
            it.rect(200, 20, 20, 95, 180, black)
            it.rect(200, 105, 20, 180, 180, black)
            // A heading across both columns.
            it.rect(200, 20, 10, 180, 14, black)
        }
        val box = Margins.content(p, 200, 200)!!
        assertEquals(0.5f, Margins.split(p, 200, 200, box)!!, 0.02f)
    }

    @Test
    fun oneColumnHasNoGutter() {
        val p = page(200, 200) { it.rect(200, 20, 20, 180, 180, black) }
        assertNull(Margins.split(p, 200, 200, Margins.content(p, 200, 200)!!))
        // Text with a narrow picture on the left only: not two columns either.
        val q = page(200, 200) { it.rect(200, 20, 20, 60, 180, black) }
        assertNull(Margins.split(q, 200, 200, Box(0.1f, 0.1f, 0.9f, 0.9f)))
    }

    @Test
    fun aCoverIsAPictureAPageOfPrintIsNot() {
        // Dark above, blue below, white letters: a cover.
        val cover = page(100, 200) {
            it.rect(100, 0, 0, 100, 90, 0xFF231F20.toInt())
            it.rect(100, 0, 90, 100, 200, 0xFF0088D0.toInt())
            it.rect(100, 20, 30, 80, 40, white)
        }
        assertTrue(Margins.isPicture(cover, 100))
        val print = page(100, 200) { it.rect(100, 20, 30, 80, 170, black) }
        assertTrue(!Margins.isPicture(print, 100))
        // A grey scan of print: still paper.
        val scan = page(100, 200, paper = 0xFFC0C0C0.toInt()) { it.rect(100, 20, 30, 80, 60, black) }
        assertTrue(!Margins.isPicture(scan, 100))
    }

    @Test
    fun aFewShortLinesAreNotTwoColumns() {
        // A colophon: a handful of left-aligned lines of different lengths, much empty paper.
        val p = page(200, 300) {
            it.rect(200, 20, 40, 120, 46, black)
            it.rect(200, 20, 60, 170, 66, black)
            it.rect(200, 20, 80, 150, 86, black)
            it.rect(200, 20, 120, 110, 126, black)
            it.rect(200, 20, 140, 90, 146, black)
            it.rect(200, 20, 260, 60, 266, black)
        }
        assertNull(Margins.split(p, 200, 300, Margins.content(p, 200, 300)!!))
    }
}
