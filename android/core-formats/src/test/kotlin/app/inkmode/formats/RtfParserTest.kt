package app.inkmode.formats

import app.inkmode.model.Block
import app.inkmode.model.ParagraphKind
import app.inkmode.model.SpanStyle
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class RtfParserTest {

    /** As Word writes it, trimmed: cp1251 bytes in \'hh, Unicode in \u, a heading style, a footnote. */
    private val rtf = buildString {
        append("{\\rtf1\\ansi\\ansicpg1251\\deff0")
        append("{\\fonttbl{\\f0\\froman Times New Roman;}}")
        append("{\\colortbl;\\red0\\green0\\blue0;}")
        append("{\\stylesheet{\\s0 Normal;}{\\s1\\outlinelevel0 heading 1;}}")
        append("{\\info{\\title \\'c7\\'e0\\'ef\\'e8\\'f1\\'ea\\'e8}{\\author Ivan Turgenev}}")
        append("\\pard\\plain\\s1 \\'c3\\'eb\\'e0\\'e2\\'e0 1\\par\n")
        append("\\pard\\plain \\'d2\\'e5\\'ea\\'f1\\'f2 -- {\\b \\'e6\\'e8\\'f0\\'ed\\'fb\\'e9} \\u1105\\'3f \\i \\'ea\\'f3\\'f0\\'f1\\'e8\\'e2\\i0  H{\\sub 2}O")
        append("{\\super\\chftn}{\\footnote\\pard\\plain{\\super\\chftn} \\'d1\\'ed\\'ee\\'f1\\'ea\\'e0.}.\\par\n")
        append("\\pard\\qc * * *\\par\n")
        append("{\\*\\generator Riched20;}{\\pict\\pngblip 89504e47}")
        append("}")
    }

    private fun parse() = BookParser.parse(File.createTempFile("test", ".rtf").apply { deleteOnExit(); writeBytes(rtf.toByteArray(Charsets.ISO_8859_1)) })

    @Test
    fun `rtf is detected by its signature`() {
        val file = File.createTempFile("test", ".rtf").apply { deleteOnExit(); writeBytes(rtf.toByteArray(Charsets.ISO_8859_1)) }
        assertEquals(SourceFormat.RTF, BookParser.detect(file))
    }

    @Test
    fun `rtf text, code page, unicode, styles and headings`() {
        val book = parse()
        assertEquals("Записки", book.meta.title)
        assertEquals(listOf("Ivan Turgenev"), book.meta.authors)
        val blocks = book.chapters[0].blocks
        assertEquals(Block.Heading("Глава 1", 1), blocks[0])
        assertEquals(listOf("Глава 1"), book.toc.filter { it.level == 0 }.map { it.title }.take(1))

        val p = blocks[1] as Block.Paragraph
        assertEquals("Текст — жирный ё курсив H2O1.", p.text)
        fun styled(style: SpanStyle) = p.spans.filter { it.style == style }.map { p.text.substring(it.start, it.end) }
        assertEquals(listOf("жирный"), styled(SpanStyle.BOLD))
        assertEquals(listOf("курсив"), styled(SpanStyle.ITALIC))
        assertEquals(listOf("2"), styled(SpanStyle.SUBSCRIPT))
        assertEquals(listOf("1"), styled(SpanStyle.FOOTNOTE_REF))

        assertEquals(ParagraphKind.CENTERED, (blocks[2] as Block.Paragraph).kind)
        assertEquals(3, blocks.size)
    }

    @Test
    fun `rtf footnotes lead to their text`() {
        val book = parse()
        val ref = (book.chapters[0].blocks[1] as Block.Paragraph).spans.single { it.style == SpanStyle.FOOTNOTE_REF }.ref
        assertEquals(listOf("1 Сноска."), book.note(assertNotNull(ref)).map { it.text })
    }
}
