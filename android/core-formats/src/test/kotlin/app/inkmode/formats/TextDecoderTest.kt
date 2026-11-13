package app.inkmode.formats

import java.nio.charset.Charset
import kotlin.test.Test
import kotlin.test.assertEquals

class TextDecoderTest {

    private val russian = """
        Все счастливые семьи похожи друг на друга, каждая несчастливая семья несчастлива по-своему.
        Все смешалось в доме Облонских. Жена узнала, что муж был в связи с бывшею в их доме француженкою-гувернанткой,
        и объявила мужу, что не может жить с ним в одном доме. Положение это продолжалось уже третий день
        и мучительно чувствовалось и самими супругами, и всеми членами семьи, и домочадцами.
    """.trimIndent()

    @Test
    fun `utf-8 without bom`() = assertEquals(russian, TextDecoder.decode(russian.toByteArray(Charsets.UTF_8)))

    @Test
    fun `utf-8 with bom drops the bom`() {
        val bytes = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + russian.toByteArray()
        assertEquals(russian, TextDecoder.decode(bytes))
    }

    @Test
    fun `utf-16 little endian with bom`() {
        val bytes = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + russian.toByteArray(Charsets.UTF_16LE)
        assertEquals(russian, TextDecoder.decode(bytes))
    }

    @Test
    fun `windows-1251 is detected`() {
        assertEquals(russian, TextDecoder.decode(russian.toByteArray(Charset.forName("windows-1251"))))
    }

    @Test
    fun `koi8-r is detected`() {
        assertEquals(russian, TextDecoder.decode(russian.toByteArray(Charset.forName("KOI8-R"))))
    }
}
