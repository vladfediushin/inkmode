package app.inkmode.formats

import java.io.File
import java.nio.charset.Charset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class BookParserTest {

    private val russian = """
        — Все счастливые семьи похожи друг на друга, каждая несчастливая семья несчастлива по-своему.
        Все смешалось в доме Облонских. Жена узнала, что муж был в связи с бывшею в их доме француженкою-гувернанткой,
        и объявила мужу, что не может жить с ним в одном доме.
    """.trimIndent()

    private fun file(bytes: ByteArray) = File.createTempFile("book", ".bin").apply { deleteOnExit(); writeBytes(bytes) }

    private fun ascii(s: String) = s.toByteArray(Charsets.ISO_8859_1)

    private fun assertUnsupported(bytes: ByteArray) {
        val f = file(bytes)
        assertFailsWith<UnsupportedFormatException> { BookParser.detect(f) }
        assertFailsWith<UnsupportedFormatException> { BookParser.parse(f) }
    }

    @Test
    fun `known non-book formats are rejected by their signature`() {
        val text = ascii("\n1 0 obj << /Type /Catalog >> endobj\n").let { line -> (1..50).fold(ByteArray(0)) { acc, _ -> acc + line } }
        assertUnsupported(ascii("%PDF-1.7\n") + text)
        assertUnsupported(ascii("AT&TFORM") + ascii("....DJVUINFO") + text)
        assertUnsupported(ascii("%!PS-Adobe-3.0\n%%Title: book\n") + text)
        assertUnsupported(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()) + text)
        assertUnsupported(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) + text)
        assertUnsupported(ascii("GIF89a") + text)
        assertUnsupported(ascii("RIFF") + byteArrayOf(1, 2, 3, 4) + ascii("WEBPVP8 ") + text)
        assertEquals("PDF", BookParser.knownFormat(ascii("%PDF-1.4")))
        assertEquals(null, BookParser.knownFormat(ascii("RIFF....WAVE")))
    }

    @Test
    fun `binary data without NUL bytes is not text`() {
        assertUnsupported(ByteArray(4000) { (1 + it % 30).toByte() })
        assertUnsupported(ascii("Header line\n") + ByteArray(1000) { if (it % 4 == 0) 'a'.code.toByte() else (1 + it % 7).toByte() })
    }

    @Test
    fun `plain text in any encoding is still text`() {
        val encodings = listOf(
            russian.toByteArray(Charsets.UTF_8),
            byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + russian.toByteArray(Charsets.UTF_8),
            byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + russian.toByteArray(Charsets.UTF_16LE),
            byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + russian.toByteArray(Charsets.UTF_16BE),
            russian.toByteArray(Charset.forName("windows-1251")),
            russian.toByteArray(Charset.forName("KOI8-R")),
            ascii("Old DOS text\r\n\twith a tab and an end-of-file mark\r\n\u001A"),
            ascii("%PDF is mentioned, but not at the start.\n%!PS too."),
            ByteArray(0),
        )
        for (bytes in encodings) assertEquals(SourceFormat.TXT, BookParser.detect(file(bytes)))
        // Where the head is cut in the middle of a character, the text is still text.
        val long = ("Ж".repeat(4097) + "\n").toByteArray(Charsets.UTF_8)
        assertEquals(SourceFormat.TXT, BookParser.detect(file(ascii("x") + long)))
    }
}
