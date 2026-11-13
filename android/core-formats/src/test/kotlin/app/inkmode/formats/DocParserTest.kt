package app.inkmode.formats

import app.inkmode.model.Block
import app.inkmode.model.SpanStyle
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/** On files LibreOffice saved as Word 97: from pandoc's DOCX (rich) and from a TXT (plain). */
class DocParserTest {

    private fun resource(name: String): File {
        val url = assertNotNull(javaClass.getResource("/doc/$name"))
        val file = File.createTempFile("test", ".doc").apply { deleteOnExit() }
        url.openStream().use { input -> file.outputStream().use { input.copyTo(it) } }
        return file
    }

    @Test
    fun `doc is detected by the compound file signature`() {
        assertEquals(SourceFormat.DOC, BookParser.detect(resource("plain.doc")))
    }

    @Test
    fun `plain doc gives its paragraphs`() {
        val book = BookParser.parse(resource("plain.doc"), "plain.doc")
        val texts = book.chapters.flatMap { it.blocks }.filterIsInstance<Block.Paragraph>().map { it.text }
        assertEquals(listOf("Первый абзац обычного текста.", "Второй абзац, с длинным текстом для проверки."), texts)
    }

    @Test
    fun `doc metadata, text and footnotes`() {
        val book = BookParser.parse(resource("rich.doc"), "rich.doc")
        assertEquals("Записки охотника", book.meta.title)
        assertEquals(listOf("Иван Тургенев"), book.meta.authors)
        assertEquals(listOf("Глава первая", "Глава вторая"), book.toc.filter { it.title.startsWith("Глава") }.map { it.title })
        assert(book.chapters.flatMap { it.blocks }.contains(Block.Heading("Глава первая", 1)))
        val paragraphs = book.chapters.flatMap { it.blocks }.filterIsInstance<Block.Paragraph>()
        val p = paragraphs.first { it.text.startsWith("Обычный") }
        assertEquals("Обычный текст, жирный и курсив, сноска1 и ещё текст.", p.text)
        val ref = p.spans.single { it.style == SpanStyle.FOOTNOTE_REF }.ref
        assertEquals(listOf("1 Текст сноски."), book.note(assertNotNull(ref)).map { it.text })
    }
}
