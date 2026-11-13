package app.inkmode.layout

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

class DashBindingTest {

    @Test
    fun `a spaced dash gets a no-break space and keeps offsets`() {
        val b = DashBinding.of("Он сказал — и ушёл.")
        assertEquals("Он сказал — и ушёл.", b.text)
        assertEquals(12, b.toSource(12))
        assertEquals(12, b.toDisplay(12))
    }

    @Test
    fun `an unspaced dash gets a word joiner and offsets map both ways`() {
        val source = "Antichrist—I really—truly"
        val b = DashBinding.of(source)
        assertEquals("Antichrist⁠—I really⁠—truly", b.text)
        // "I" is at 11 in the source and 12 on screen.
        assertEquals(12, b.toDisplay(11))
        assertEquals(11, b.toSource(12))
        // The dash itself maps to its joiner, so a span over the dash covers both.
        assertEquals(10, b.toDisplay(10))
        assertEquals(source.length, b.toSource(b.text.length))
        assertEquals(b.text.length, b.toDisplay(source.length))
    }

    @Test
    fun `text without dashes is untouched`() {
        val source = "Plain text."
        assertSame(source, DashBinding.of(source).text)
    }

    @Test
    fun `a dash at the start of a paragraph is left alone`() {
        assertEquals("— Реплика.", DashBinding.of("— Реплика.").text)
    }
}
