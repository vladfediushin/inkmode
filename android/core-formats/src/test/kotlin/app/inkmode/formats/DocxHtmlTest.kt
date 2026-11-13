package app.inkmode.formats

import app.inkmode.model.Block
import app.inkmode.model.ParagraphKind
import app.inkmode.model.SpanStyle
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class DocxHtmlTest {

    private val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte())

    private val document = """
        <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
        <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"
            xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"
            xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
          <w:body>
            <w:p><w:pPr><w:pStyle w:val="Title1"/></w:pPr><w:r><w:t>Записки</w:t></w:r></w:p>
            <w:p><w:pPr><w:pStyle w:val="H2"/></w:pPr><w:r><w:t>Глава первая</w:t></w:r></w:p>
            <w:p>
              <w:r><w:t xml:space="preserve">Обычный -- текст, </w:t></w:r>
              <w:r><w:rPr><w:i/></w:rPr><w:t>курсив</w:t></w:r>
              <w:r><w:t xml:space="preserve"> и </w:t></w:r>
              <w:r><w:rPr><w:b w:val="0"/></w:rPr><w:t>не жирный</w:t></w:r>
              <w:r><w:t>H</w:t></w:r><w:r><w:rPr><w:vertAlign w:val="subscript"/></w:rPr><w:t>2</w:t></w:r><w:r><w:t>O</w:t></w:r>
              <w:r><w:rPr><w:rStyle w:val="FootnoteReference"/></w:rPr><w:footnoteReference w:id="2"/></w:r>
              <w:del><w:r><w:delText>удалено</w:delText></w:r></w:del>
            </w:p>
            <w:p><w:r><w:drawing><a:blip r:embed="rId5"/></w:drawing></w:r></w:p>
            <w:p><w:pPr><w:jc w:val="center"/></w:pPr><w:r><w:t>* * *</w:t></w:r></w:p>
            <w:tbl><w:tr><w:tc><w:p><w:r><w:t>A</w:t></w:r></w:p></w:tc><w:tc><w:p><w:r><w:t>B</w:t></w:r></w:p></w:tc></w:tr></w:tbl>
            <w:p/>
          </w:body>
        </w:document>
    """.trimIndent()

    private val styles = """
        <w:styles xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
          <w:style w:styleId="Title1"><w:name w:val="Title"/></w:style>
          <w:style w:styleId="H2"><w:name w:val="heading 2"/></w:style>
        </w:styles>
    """.trimIndent()

    private val footnotes = """
        <w:footnotes xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
          <w:footnote w:type="separator" w:id="-1"><w:p><w:r><w:separator/></w:r></w:p></w:footnote>
          <w:footnote w:id="2"><w:p><w:r><w:footnoteRef/></w:r><w:r><w:t xml:space="preserve"> Текст сноски.</w:t></w:r></w:p></w:footnote>
        </w:footnotes>
    """.trimIndent()

    private val rels = """
        <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
          <Relationship Id="rId5" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/image" Target="media/image1.png"/>
        </Relationships>
    """.trimIndent()

    private val core = """
        <cp:coreProperties xmlns:cp="http://schemas.openxmlformats.org/package/2006/metadata/core-properties" xmlns:dc="http://purl.org/dc/elements/1.1/">
          <dc:title>Записки охотника</dc:title><dc:creator>Иван Тургенев</dc:creator><dc:language>ru-RU</dc:language>
        </cp:coreProperties>
    """.trimIndent()

    private fun docx(): File {
        val file = File.createTempFile("test", ".docx").apply { deleteOnExit() }
        ZipOutputStream(file.outputStream()).use { zip ->
            fun put(name: String, bytes: ByteArray) {
                zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry()
            }
            put("[Content_Types].xml", "<Types/>".toByteArray())
            put("word/document.xml", document.toByteArray())
            put("word/styles.xml", styles.toByteArray())
            put("word/footnotes.xml", footnotes.toByteArray())
            put("word/_rels/document.xml.rels", rels.toByteArray())
            put("word/media/image1.png", png)
            put("docProps/core.xml", core.toByteArray())
        }
        return file
    }

    @Test
    fun `docx is detected by its document part`() {
        assertEquals(SourceFormat.DOCX, BookParser.detect(docx()))
    }

    @Test
    fun `docx metadata, headings, styles and contents`() {
        val book = BookParser.parse(docx())
        assertEquals("Записки охотника", book.meta.title)
        assertEquals(listOf("Иван Тургенев"), book.meta.authors)
        val blocks = book.chapters[0].blocks
        assertEquals(Block.Heading("Записки", 1), blocks[0])
        assertEquals(Block.Heading("Глава первая", 2), blocks[1])
        assertEquals(listOf("Записки", "Глава первая", "Примечания"), book.toc.map { it.title })

        val p = blocks[2] as Block.Paragraph
        assertEquals("Обычный — текст, курсив и не жирныйH2O1", p.text)
        fun styled(style: SpanStyle) = p.spans.filter { it.style == style }.map { p.text.substring(it.start, it.end) }
        assertEquals(listOf("курсив"), styled(SpanStyle.ITALIC))
        assertEquals(emptyList(), styled(SpanStyle.BOLD))
        assertEquals(listOf("2"), styled(SpanStyle.SUBSCRIPT))
        assertEquals(listOf("1"), styled(SpanStyle.FOOTNOTE_REF))

        assertEquals(Block.Image("word/media/image1.png"), blocks[3])
        assertContentEquals(png, assertNotNull(book.resources.open("word/media/image1.png")))
        assertEquals(ParagraphKind.CENTERED, (blocks[4] as Block.Paragraph).kind)
        assertEquals("A | B", (blocks[5] as Block.Paragraph).text)
        assertEquals(6, blocks.size)
    }

    @Test
    fun `docx footnotes become a notes chapter the markers lead to`() {
        val book = BookParser.parse(docx())
        val ref = (book.chapters[0].blocks[2] as Block.Paragraph).spans.single { it.style == SpanStyle.FOOTNOTE_REF }.ref
        assertEquals(listOf("1 Текст сноски."), book.note(assertNotNull(ref)).map { it.text })
        assertEquals(Block.Heading("Примечания", 1), book.chapters.last().blocks[0])
    }

    @Test
    fun `html page with title, headings and in-page notes`() {
        val html = """
            <!DOCTYPE html>
            <html lang="en"><head><meta charset="utf-8"><title>A Page</title><meta name="author" content="Ann Writer"></head>
            <body><h1>Start</h1><p>Text<a href="#n1">1</a> and <img src="pic.png" alt="x"> more.</p>
            <h2>Part</h2><p>Second.</p><p id="n1">1. The note.</p></body></html>
        """.trimIndent()
        val file = File.createTempFile("page", ".html").apply { deleteOnExit(); writeText(html) }
        assertEquals(SourceFormat.HTML, BookParser.detect(file))
        val book = BookParser.parse(file)
        assertEquals("A Page", book.meta.title)
        assertEquals(listOf("Ann Writer"), book.meta.authors)
        assertEquals("en", book.meta.language)
        assertEquals(listOf("Start", "Part"), book.toc.map { it.title })
        val blocks = book.chapters.flatMap { it.blocks }
        assert(blocks.none { it is Block.Image }) { "pictures are not in the file" }
        val ref = blocks.filterIsInstance<Block.Paragraph>().first().spans.single { it.style == SpanStyle.FOOTNOTE_REF }.ref
        assertEquals(listOf("1. The note."), book.note(assertNotNull(ref)).map { it.text })
    }
}
