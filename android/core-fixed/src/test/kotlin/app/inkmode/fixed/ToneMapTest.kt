package app.inkmode.fixed

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ToneMapTest {

    private val night = ToneMap(background = 0xFF1C1B19.toInt(), text = 0xFFB8B2A7.toInt())

    @Test
    fun nightTurnsWhiteToBackgroundAndBlackToText() {
        assertEquals(0xFF1C1B19.toInt(), night.map(0xFFFFFFFF.toInt()))
        assertEquals(0xFFB8B2A7.toInt(), night.map(0xFF000000.toInt()))
    }

    @Test
    fun colouredInkKeepsItsHue() {
        val red = night.map(0xFFCC0000.toInt())
        val r = (red shr 16) and 0xFF
        val g = (red shr 8) and 0xFF
        assertTrue(r > g + 60, "still red: ${Integer.toHexString(red)}")
    }

    @Test
    fun keptPicturesAndTransparencyAreLeftAlone() {
        val width = 4
        val pixels = IntArray(8) { 0xFFFFFFFF.toInt() }
        pixels[3] = 0
        night.apply(pixels, width, listOf(PixelRect(0, 0, 4, 2)), keep = listOf(PixelRect(0, 1, 4, 2)))
        assertEquals(0xFF1C1B19.toInt(), pixels[0])
        assertEquals(0, pixels[3])
        assertEquals(0xFFFFFFFF.toInt(), pixels[4])
    }

    @Test
    fun colourPictureIsKeptLineDrawingIsNot() {
        val w = 20
        val colour = IntArray(400) { 0xFF2060E0.toInt() }
        assertEquals(1, ToneMap.keptParts(colour, w, PixelRect(0, 0, 20, 20), pageArea = 10_000).size)
        val drawing = IntArray(400) { if (it % 7 == 0) 0xFF000000.toInt() else 0xFFFFFFFF.toInt() }
        assertEquals(0, ToneMap.keptParts(drawing, w, PixelRect(0, 0, 20, 20), pageArea = 10_000).size)
        val photo = IntArray(400) { 0xFF000000.toInt() or ((it % 140 + 60) * 0x010101) }
        assertEquals(1, ToneMap.keptParts(photo, w, PixelRect(0, 0, 20, 20), pageArea = 10_000).size)
    }

    @Test
    fun greyScanIsTonedInTilesItsColourPlateKept() {
        val w = 96
        val pixels = IntArray(96 * 96) { 0xFFC8C8C8.toInt() }
        // A colour plate in the top-left tile.
        for (y in 0 until 48) for (x in 0 until 48) pixels[y * w + x] = 0xFFE03020.toInt()
        val kept = ToneMap.keptParts(pixels, w, PixelRect(0, 0, 96, 96), pageArea = 96 * 96)
        assertEquals(listOf(PixelRect(0, 0, 48, 48)), kept)
    }

    @Test
    fun aPictureInAScanIsKeptWholeAndItsPaperEdgesAreNot() {
        val w = 192
        val pixels = IntArray(192 * 192) { 0xFFF0F0F0.toInt() }
        // A blue picture from 30 to 150 each way, with a grey patch in its middle.
        for (y in 30 until 150) for (x in 30 until 150) pixels[y * w + x] = 0xFF2050C0.toInt()
        for (y in 70 until 110) for (x in 70 until 110) pixels[y * w + x] = 0xFF808080.toInt()
        val kept = ToneMap.keptParts(pixels, w, PixelRect(0, 0, 192, 192), pageArea = 192 * 192)
        assertEquals(listOf(PixelRect(30, 30, 150, 150)), kept)
    }
}
