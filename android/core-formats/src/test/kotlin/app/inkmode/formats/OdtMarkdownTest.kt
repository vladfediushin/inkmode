package app.inkmode.formats

import app.inkmode.model.Block
import app.inkmode.model.ParagraphKind
import app.inkmode.model.SpanStyle
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class OdtMarkdownTest {

    private val content = """
        <office:document-content xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0"
            xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0" xmlns:style="urn:oasis:names:tc:opendocument:xmlns:style:1.0"
            xmlns:fo="urn:oasis:names:tc:opendocument:xmlns:xsl-fo-compatible:1.0" xmlns:draw="urn:oasis:names:tc:opendocument:xmlns:drawing:1.0"
            xmlns:xlink="http://www.w3.org/1999/xlink" xmlns:table="urn:oasis:names:tc:opendocument:xmlns:table:1.0">
          <office:automatic-styles>
            <style:style style:name="T1" style:family="text"><style:text-properties fo:font-weight="bold"/></style:style>
            <style:style style:name="T2" style:family="text"><style:text-properties fo:font-style="italic"/></style:style>
            <style:style style:name="T3" style:family="text"><style:text-properties style:text-position="super 58%"/></style:style>
            <style:style style:name="P1" style:family="paragraph"><style:paragraph-properties fo:text-align="center"/></style:style>
          </office:automatic-styles>
          <office:body><office:text>
            <text:h text:outline-level="1">Часть первая</text:h>
            <text:p>Текст -- <text:span text:style-name="T1">жирный</text:span>,<text:s/><text:span text:style-name="T2">курсив</text:span>, x<text:span text:style-name="T3">2</text:span><text:note text:id="ftn1" text:note-class="footnote"><text:note-citation>1</text:note-citation><text:note-body><text:p>Сноска.</text:p></text:note-body></text:note>.</text:p>
            <text:list><text:list-item><text:p>Пункт</text:p></text:list-item></text:list>
            <text:p text:style-name="P1">* * *</text:p>
            <text:p><draw:frame><draw:image xlink:href="Pictures/a.png"/></draw:frame></text:p>
          </office:text></office:body>
        </office:document-content>
    """.trimIndent()

    private val meta = """
        <office:document-meta xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0" xmlns:dc="http://purl.org/dc/elements/1.1/"
            xmlns:meta="urn:oasis:names:tc:opendocument:xmlns:meta:1.0">
          <office:meta><dc:title>Документ</dc:title><meta:initial-creator>Анна</meta:initial-creator><dc:language>ru-RU</dc:language></office:meta>
        </office:document-meta>
    """.trimIndent()

    private fun odt(): File {
        val file = File.createTempFile("test", ".odt").apply { deleteOnExit() }
        ZipOutputStream(file.outputStream()).use { zip ->
            fun put(name: String, bytes: ByteArray) {
                zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry()
            }
            put("mimetype", "application/vnd.oasis.opendocument.text".toByteArray())
            put("content.xml", content.toByteArray())
            put("meta.xml", meta.toByteArray())
            put("Pictures/a.png", byteArrayOf(1, 2, 3))
        }
        return file
    }

    @Test
    fun `odt headings, styles, lists, pictures and notes`() {
        val file = odt()
        assertEquals(SourceFormat.ODT, BookParser.detect(file))
        val book = BookParser.parse(file)
        assertEquals("Документ", book.meta.title)
        assertEquals(listOf("Анна"), book.meta.authors)
        val blocks = book.chapters[0].blocks
        assertEquals(Block.Heading("Часть первая", 1), blocks[0])
        val p = blocks[1] as Block.Paragraph
        assertEquals("Текст — жирный, курсив, x21.", p.text)
        fun styled(style: SpanStyle) = p.spans.filter { it.style == style }.map { p.text.substring(it.start, it.end) }
        assertEquals(listOf("жирный"), styled(SpanStyle.BOLD))
        assertEquals(listOf("курсив"), styled(SpanStyle.ITALIC))
        assertEquals(listOf("2"), styled(SpanStyle.SUPERSCRIPT))
        val ref = p.spans.single { it.style == SpanStyle.FOOTNOTE_REF }.ref
        assertEquals(listOf("1 Сноска."), book.note(assertNotNull(ref)).map { it.text })
        assertEquals("• Пункт", (blocks[2] as Block.Paragraph).text)
        assertEquals(ParagraphKind.CENTERED, (blocks[3] as Block.Paragraph).kind)
        assertEquals(Block.Image("Pictures/a.png"), blocks[4])
    }

    @Test
    fun `markdown is told by its name and keeps its structure`() {
        val md = """
            # Book Title

            Some *italic*, **bold** and a [link](http://x) with snake_case kept.
            A soft line break joins.

            > A quote
            > goes on.

            - one
            1. first

            ---

            A note[^a].

            [^a]: The note text.
        """.trimIndent()
        val file = File.createTempFile("notes", ".md").apply { deleteOnExit(); writeText(md) }
        assertEquals(SourceFormat.MARKDOWN, BookParser.detect(file))
        assertEquals(SourceFormat.TXT, BookParser.detect(file, "notes.txt"))
        val book = BookParser.parse(file)
        assertEquals("Book Title", book.meta.title)
        val blocks = book.chapters[0].blocks
        assertEquals(Block.Heading("Book Title", 1), blocks[0])
        val p = blocks[1] as Block.Paragraph
        assertEquals("Some italic, bold and a link with snake_case kept. A soft line break joins.", p.text)
        assertEquals(listOf("italic"), p.spans.filter { it.style == SpanStyle.ITALIC }.map { p.text.substring(it.start, it.end) })
        assertEquals(listOf("bold"), p.spans.filter { it.style == SpanStyle.BOLD }.map { p.text.substring(it.start, it.end) })
        assertEquals(Block.Paragraph("A quote goes on.", kind = ParagraphKind.QUOTE), blocks[2])
        assertEquals("• one", (blocks[3] as Block.Paragraph).text)
        assertEquals("1. first", (blocks[4] as Block.Paragraph).text)
        assertEquals(Block.Separator, blocks[5])
        val note = blocks[6] as Block.Paragraph
        assertEquals("A notea.", note.text)
        val ref = note.spans.single { it.style == SpanStyle.FOOTNOTE_REF }.ref
        assertEquals(listOf("a The note text."), book.note(assertNotNull(ref)).map { it.text })
    }
}
