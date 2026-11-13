package app.inkmode

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CustomFontsTest {

    private fun font(name: String) = File("src/main/assets/fonts/$name").readBytes()

    @Test
    fun familyNameComesFromTheFont() {
        assertEquals("Literata", CustomFonts.familyName(font("Literata.ttf")))
        assertEquals("Literata", CustomFonts.familyName(font("Literata-Italic.ttf")))
        assertEquals("Source Sans 3", CustomFonts.familyName(font("SourceSans3.ttf")))
    }

    @Test
    fun notAFontHasNoName() {
        assertNull(CustomFonts.familyName("PK\u0003\u0004 not a font at all".toByteArray()))
        assertNull(CustomFonts.familyName(ByteArray(0)))
    }

    @Test
    fun headOfAFontIsEnoughOrNull() {
        val head = font("Literata.ttf").copyOf(2000)
        // Either the name table is inside the head, or the answer is null: never an exception.
        val name = CustomFonts.familyName(head)
        assert(name == null || name == "Literata")
    }
}
