package app.inkmode.formats

import app.inkmode.model.Block
import app.inkmode.model.ParagraphKind
import app.inkmode.model.Position
import app.inkmode.model.SpanStyle
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EpubParserTest {

    private val container = """
        <?xml version="1.0"?>
        <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
          <rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles>
        </container>
    """.trimIndent()

    private val chapter1 = """
        <?xml version="1.0" encoding="utf-8"?>
        <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
        <head><title>One</title><style>p { color: red }</style></head>
        <body>
          <h1>Chapter&#160;One</h1>
          <p>Plain   text with <em>emphasis</em> and a note<a epub:type="noteref" href="notes.xhtml#n1">1</a>.</p>
          <div class="epigraph"><p>Quoted wisdom.</p></div>
          <p id="middle">Line one<br/>line two</p>
          <p><img src="../images/pic%201.png" alt="A picture"/></p>
          <hr/>
          <blockquote><p>A quote.</p></blockquote>
        </body></html>
    """.trimIndent()

    private val chapter2 = """
        <?xml version="1.0" encoding="utf-8"?>
        <html xmlns="http://www.w3.org/1999/xhtml"><head><title>Two</title></head>
        <body><section><h2>Chapter Two</h2><p>Second <strong>chapter</strong>.</p></section></body></html>
    """.trimIndent()

    private val notes = """
        <?xml version="1.0" encoding="utf-8"?>
        <html xmlns="http://www.w3.org/1999/xhtml"><head><title>Notes</title></head>
        <body><p id="n1">The note text.</p></body></html>
    """.trimIndent()

    private val nav = """
        <?xml version="1.0" encoding="utf-8"?>
        <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><head><title>Nav</title></head>
        <body><nav epub:type="toc"><ol>
          <li><a href="text/ch1.xhtml">One</a>
            <ol><li><a href="text/ch1.xhtml#middle">Middle of one</a></li></ol></li>
          <li><a href="text/ch2.xhtml">Two</a></li>
        </ol></nav></body></html>
    """.trimIndent()

    private fun opf(withNav: Boolean) = """
        <?xml version="1.0" encoding="utf-8"?>
        <package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id">
          <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
            <dc:title>Test Book</dc:title>
            <dc:creator>Jane Author</dc:creator>
            <dc:creator>John Coauthor</dc:creator>
            <dc:language>en</dc:language>
          </metadata>
          <manifest>
            ${if (withNav) """<item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>""" else ""}
            <item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>
            <item id="c1" href="text/ch1.xhtml" media-type="application/xhtml+xml"/>
            <item id="c2" href="text/ch2.xhtml" media-type="application/xhtml+xml"/>
            <item id="notes" href="text/notes.xhtml" media-type="application/xhtml+xml"/>
            <item id="img" href="images/pic 1.png" media-type="image/png"/>
            <item id="front" href="images/front.png" media-type="image/png" properties="cover-image"/>
          </manifest>
          <spine toc="ncx">
            <itemref idref="notes" linear="no"/>
            <itemref idref="c1"/>
            <itemref idref="c2"/>
          </spine>
        </package>
    """.trimIndent()

    private val ncx = """
        <?xml version="1.0" encoding="utf-8"?>
        <ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1"><navMap>
          <navPoint id="p1"><navLabel><text>NCX One</text></navLabel><content src="text/ch1.xhtml"/>
            <navPoint id="p2"><navLabel><text>NCX Middle</text></navLabel><content src="text/ch1.xhtml#middle"/></navPoint>
          </navPoint>
          <navPoint id="p3"><navLabel><text>NCX Two</text></navLabel><content src="text/ch2.xhtml"/></navPoint>
        </navMap></ncx>
    """.trimIndent()

    private val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte())

    private fun epub(withNav: Boolean): File {
        val file = File.createTempFile("test", ".epub").apply { deleteOnExit() }
        ZipOutputStream(file.outputStream()).use { zip ->
            fun put(name: String, bytes: ByteArray) {
                zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry()
            }
            put("mimetype", "application/epub+zip".toByteArray())
            put("META-INF/container.xml", container.toByteArray())
            put("OEBPS/content.opf", opf(withNav).toByteArray())
            if (withNav) put("OEBPS/nav.xhtml", nav.toByteArray())
            put("OEBPS/toc.ncx", ncx.toByteArray())
            put("OEBPS/text/ch1.xhtml", chapter1.toByteArray())
            put("OEBPS/text/ch2.xhtml", chapter2.toByteArray())
            put("OEBPS/text/notes.xhtml", notes.toByteArray())
            put("OEBPS/images/pic 1.png", png)
        }
        return file
    }

    @Test
    fun `epub 3 metadata, spine order and content`() {
        val book = BookParser.parse(epub(withNav = true))

        assertEquals("Test Book", book.meta.title)
        assertEquals(listOf("Jane Author", "John Coauthor"), book.meta.authors)
        assertEquals("en", book.meta.language)
        // Non-linear notes go after the linear chapters.
        assertEquals(3, book.chapters.size)
        assertEquals("The note text.", (book.chapters[2].blocks.single() as Block.Paragraph).text)

        val blocks = book.chapters[0].blocks
        assertEquals(Block.Heading("Chapter One", 1), blocks[0])

        val first = blocks[1] as Block.Paragraph
        assertEquals("Plain text with emphasis and a note1.", first.text)
        assertEquals(listOf(SpanStyle.ITALIC, SpanStyle.FOOTNOTE_REF), first.spans.map { it.style })
        assertEquals("emphasis", first.text.substring(first.spans[0].start, first.spans[0].end))

        assertEquals(ParagraphKind.EPIGRAPH, (blocks[2] as Block.Paragraph).kind)
        assertEquals("Line one\nline two", (blocks[3] as Block.Paragraph).text)
        assertEquals(Block.Image("OEBPS/images/pic 1.png", "A picture"), blocks[4])
        assertEquals(Block.Separator, blocks[5])
        assertEquals(ParagraphKind.QUOTE, (blocks[6] as Block.Paragraph).kind)

        assertIs<Block.Heading>(book.chapters[1].blocks[0])
    }

    @Test
    fun `epub 3 nav gives contents with nesting and anchors`() {
        val book = BookParser.parse(epub(withNav = true))
        assertEquals(listOf("One", "Middle of one", "Two"), book.toc.map { it.title })
        assertEquals(listOf(0, 1, 0), book.toc.map { it.level })
        assertEquals(listOf(Position(0, 0, 0), Position(0, 3, 0), Position(1, 0, 0)), book.toc.map { it.position })
        assertEquals("One", book.chapters[0].title)
        // A chapter missing from the contents takes its title from its first heading, or has none.
        assertEquals(null, book.chapters[2].title)
    }

    @Test
    fun `epub 2 falls back to ncx`() {
        val book = BookParser.parse(epub(withNav = false))
        assertEquals(listOf("NCX One", "NCX Middle", "NCX Two"), book.toc.map { it.title })
        assertEquals(Position(0, 3, 0), book.toc[1].position)
    }

    @Test
    fun `the cover is the image marked as such`() {
        assertEquals("OEBPS/images/front.png", BookParser.parse(epub(withNav = true)).meta.cover)
    }

    @Test
    fun `images are read from the archive`() {
        val book = BookParser.parse(epub(withNav = true))
        val image = book.chapters[0].blocks[4] as Block.Image
        assertContentEquals(png, assertNotNull(book.resources.open(image.resource)))
    }

    @Test
    fun `paths resolve against the document directory`() {
        assertEquals("OEBPS/images/a b.png", EpubParser.resolvePath("OEBPS/text", "../images/a%20b.png"))
        assertEquals("OEBPS/text/ch1.xhtml#x", EpubParser.resolvePath("OEBPS", "text/ch1.xhtml#x"))
        assertEquals("c.xhtml", EpubParser.resolvePath("", "./c.xhtml"))
    }

    @Test
    fun `unsupported files are rejected with a clear error`() {
        val binary = File.createTempFile("bin", ".dat").apply { deleteOnExit(); writeBytes(byteArrayOf(1, 0, 2, 0, 3)) }
        assertFailsWith<UnsupportedFormatException> { BookParser.parse(binary) }

        val zip = File.createTempFile("plain", ".zip").apply {
            deleteOnExit()
            ZipOutputStream(outputStream()).use { it.putNextEntry(ZipEntry("a.txt")); it.write(1); it.closeEntry() }
        }
        assertFailsWith<UnsupportedFormatException> { BookParser.parse(zip) }
    }

    @Test
    fun `title falls back to the file name`() {
        assertEquals("War and Peace", BookParser.titleFromFileName("/downloads/War_and_Peace.fb2.zip"))
        assertEquals("рец. на Masson, Peraza Lope 2014", BookParser.titleFromFileName("рец. на Masson, Peraza Lope 2014.rtf"))
        assertEquals("Vol. 2", BookParser.titleFromFileName("Vol. 2"))
    }

    /** An EPUB of [docs] in spine order, with [nav] as its contents and [files] besides. */
    private fun minimalEpub(vararg docs: Pair<String, String>, nav: String? = null, files: Map<String, ByteArray> = emptyMap()): File {
        val file = File.createTempFile("minimal", ".epub").apply { deleteOnExit() }
        val items = docs.withIndex().joinToString("") { (i, doc) -> """<item id="d$i" href="${doc.first}" media-type="application/xhtml+xml"/>""" }
        val navItem = if (nav != null) """<item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>""" else ""
        val spine = docs.indices.joinToString("") { """<itemref idref="d$it"/>""" }
        ZipOutputStream(file.outputStream()).use { zip ->
            fun put(name: String, bytes: ByteArray) {
                zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry()
            }
            put("META-INF/container.xml", """<container><rootfiles><rootfile full-path="content.opf"/></rootfiles></container>""".toByteArray())
            put("content.opf", """<package><metadata/><manifest>$navItem$items</manifest><spine>$spine</spine></package>""".toByteArray())
            nav?.let { put("nav.xhtml", it.toByteArray()) }
            for ((name, html) in docs) put(name, html.toByteArray())
            for ((name, bytes) in files) put(name, bytes)
        }
        return file
    }

    private fun nav(vararg hrefs: String) =
        "<html><body><nav epub:type=\"toc\"><ol>" + hrefs.joinToString("") { "<li><a href=\"$it\">$it</a></li>" } + "</ol></nav></body></html>"

    @Test
    fun `a stray percent in an href is taken literally`() {
        assertEquals("img/100%.png", EpubParser.resolvePath("img", "100%.png"))
        val book = BookParser.parse(
            minimalEpub("50%.xhtml" to "<html><body><p>Hello</p><img src=\"100%.png\"/></body></html>", nav = nav("50%.xhtml"), files = mapOf("100%.png" to png)),
        )
        assertEquals(Block.Image("100%.png"), book.chapters[0].blocks[1])
        assertContentEquals(png, book.resources.open("100%.png"))
        assertEquals(listOf(Position(0, 0, 0)), book.toc.map { it.position })
    }

    @Test
    fun `a note marker leads to the note it links to`() {
        val book = BookParser.parse(epub(withNav = true))
        val marker = (book.chapters[0].blocks[1] as Block.Paragraph).spans.single { it.style == SpanStyle.FOOTNOTE_REF }
        assertEquals("OEBPS/text/notes.xhtml#n1", marker.ref)
        assertEquals(listOf("The note text."), book.note(marker.ref!!).map { it.text })
    }

    @Test
    fun `a superscript inside or around a note marker is one marker`() {
        val html = "<html xmlns:epub=\"http://www.idpf.org/2007/ops\"><body>" +
            "<p>A<a epub:type=\"noteref\" href=\"n.xhtml#1\"><sup>1</sup></a> B<sup><a href=\"n.xhtml#2\">2</a></sup>" +
            " C<a epub:type=\"noteref\" href=\"n.xhtml#3\">[<sup>3</sup>]</a> x<sup>2</sup></p></body></html>"
        val p = BookParser.parse(minimalEpub("a.xhtml" to html)).chapters[0].blocks.single() as Block.Paragraph
        assertEquals("A1 B2 C[3] x2", p.text)
        assertEquals(
            listOf("1" to SpanStyle.FOOTNOTE_REF, "2" to SpanStyle.FOOTNOTE_REF, "[3]" to SpanStyle.FOOTNOTE_REF, "2" to SpanStyle.SUPERSCRIPT),
            p.spans.sortedBy { it.start }.map { p.text.substring(it.start, it.end) to it.style },
        )
    }

    @Test
    fun `subscripts and typewriter dashes`() {
        val html = "<html><body><p>-- Вода, H<sub>2</sub>O -- в 1977--1979 годах - <b>да</b>.</p></body></html>"
        val p = BookParser.parse(minimalEpub("a.xhtml" to html)).chapters[0].blocks.single() as Block.Paragraph
        assertEquals("— Вода, H2O — в 1977–1979 годах — да.", p.text)
        assertEquals(listOf("2" to SpanStyle.SUBSCRIPT, "да" to SpanStyle.BOLD), p.spans.map { p.text.substring(it.start, it.end) to it.style })
    }

    @Test
    fun `an id on a block points at the block, not at the text before it`() {
        val html = "<html><body><div>Loose intro<h2 id=\"c2\">Chapter Two</h2><p>Body<img id=\"fig\" src=\"a.png\"/></p></div></body></html>"
        val book = BookParser.parse(minimalEpub("a.xhtml" to html, nav = nav("a.xhtml#c2", "a.xhtml#fig")))
        val blocks = book.chapters[0].blocks
        assertEquals(listOf(Block.Paragraph("Loose intro"), Block.Heading("Chapter Two", 2), Block.Paragraph("Body"), Block.Image("a.png")), blocks)
        assertEquals(listOf(Position(0, 1, 0), Position(0, 3, 0)), book.toc.map { it.position })
    }

    @Test
    fun `thousands of nested elements do not overflow a background thread's stack`() {
        val html = "<html><body><p>" + "<span>".repeat(3000) + "deep" + "</span>".repeat(3000) + " end</p></body></html>"
        val file = minimalEpub("a.xhtml" to html)
        var result: Result<List<Block>>? = null
        val thread = Thread(null, { result = runCatching { BookParser.parse(file).chapters[0].blocks } }, "parse", 1L shl 20)
        thread.start()
        thread.join()
        assertEquals(listOf(Block.Paragraph("deep end")), result!!.getOrThrow())
    }

    @Test
    fun `a zip bomb is refused instead of filling memory`() {
        val spaces = " ".repeat(20 * 1024 * 1024)
        val bomb = minimalEpub("a.xhtml" to "<html><body><p>$spaces</p></body></html>")
        assertTrue(bomb.length() < 1024 * 1024)
        assertFailsWith<BookParseException> { BookParser.parse(bomb) }
    }

    @Test
    fun `an image too large to show is treated as missing`() {
        val file = minimalEpub("a.xhtml" to "<html><body><p>Text</p></body></html>", files = mapOf("huge.png" to ByteArray(31 * 1024 * 1024)))
        assertNull(EpubParser.resources(file).open("huge.png"))
    }
}
