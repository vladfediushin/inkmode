package app.inkmode.formats

import app.inkmode.model.Block
import app.inkmode.model.Book
import app.inkmode.model.ParagraphKind
import app.inkmode.model.Position
import app.inkmode.model.Span
import app.inkmode.model.SpanStyle
import java.io.File
import java.nio.charset.Charset
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class Fb2ParserTest {

    private val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 1, 2, 3)
    private val jpeg = ByteArray(3000) { (it * 7).toByte() }

    /** Long enough that the chapter after it is split off into its own part. */
    private val longText = "Слово ".repeat(500).trim()

    private val fb2 = """
        <?xml version="1.0" encoding="utf-8"?>
        <FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0" xmlns:l="http://www.w3.org/1999/xlink">
          <description>
            <title-info>
              <genre>prose_classic</genre>
              <author><first-name>Лев</first-name><middle-name>Николаевич</middle-name><last-name>Толстой</last-name></author>
              <author><nickname>Козьма</nickname></author>
              <book-title> Война и мир </book-title>
              <annotation><p>Not part of the text.</p></annotation>
              <coverpage><image l:href="#cover.jpg"/></coverpage>
              <lang>ru</lang>
            </title-info>
            <document-info><author><nickname>maker</nickname></author></document-info>
          </description>
          <body>
            <title><p>Лев Толстой</p><p>Война и мир</p></title>
            <epigraph><p>Эпиграф к книге.</p></epigraph>
            <section>
              <title><p>Часть первая</p></title>
              <epigraph><p>Эпиграф части.</p><text-author>Автор эпиграфа</text-author></epigraph>
              <section>
                <title><p>Глава 1</p><empty-line/><p>Начало</p></title>
                <p>Текст с <emphasis>курсивом</emphasis>, <strong>жирным</strong>, x<sup>2</sup>,
                   сноской<a l:href="#n1" type="note">[1]</a> и ссылкой<a l:href="#n2">2</a>.</p>
                <p><strikethrough>зачёркнуто</strikethrough> и <code>код</code> и <a l:href="http://example.com">сайт</a></p>
                <subtitle>* * *</subtitle>
                <empty-line/>
                <empty-line/>
                <poem>
                  <title><p>Стихи</p></title>
                  <stanza><v>Первая строка,</v><v>вторая строка.</v></stanza>
                  <stanza><v>Третья.</v></stanza>
                </poem>
                <cite><p>Цитата.</p><text-author>Кто-то</text-author></cite>
                <table><tr><th>А</th><th>Б</th></tr><tr><td>1</td><td><emphasis>2</emphasis></td></tr></table>
                <image l:href="#pic.png" alt="Картинка"/>
                <p>$longText</p>
              </section>
              <section>
                <title><p>Глава 2</p></title>
                <p>Вторая глава.</p>
                <section><title><p>Подглава</p></title><p>Глубже.</p><section><title><p>Ещё глубже</p></title><p>Дно.</p></section></section>
              </section>
            </section>
            <section>
              <title><p>Часть вторая</p></title>
              <p>Текст второй части.</p>
            </section>
            <section><p>Раздел без заголовка.</p></section>
          </body>
          <body name="notes">
            <title><p>Примечания</p></title>
            <section id="n1"><title><p>1</p></title><p>Текст <emphasis>первой</emphasis> сноски.</p></section>
            <section id="n2"><title><p>2</p></title><p>Вторая сноска.</p><p>Её второй абзац.</p></section>
          </body>
          <binary id="cover.jpg" content-type="image/jpeg">${base64(jpeg)}</binary>
          <binary content-type="image/png" id="pic.png">
            ${base64(png)}
          </binary>
        </FictionBook>
    """.trimIndent()

    private fun base64(bytes: ByteArray) = Base64.getMimeEncoder().encodeToString(bytes)

    private fun file(bytes: ByteArray, suffix: String = ".fb2") =
        File.createTempFile("book", suffix).apply { deleteOnExit(); writeBytes(bytes) }

    private fun zip(vararg entries: Pair<String, ByteArray>) = File.createTempFile("book", ".zip").apply {
        deleteOnExit()
        Fb2Parser.documentCache(this).deleteOnExit()
        ZipOutputStream(outputStream()).use { zip ->
            for ((name, bytes) in entries) {
                zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry()
            }
        }
    }

    private val book: Book by lazy { BookParser.parse(file(fb2.toByteArray())) }

    private fun paragraphs(book: Book) = book.chapters.flatMap { it.blocks }.filterIsInstance<Block.Paragraph>()

    private fun paragraph(text: String) = paragraphs(book).first { it.text == text }

    @Test
    fun `metadata comes from title-info`() {
        assertEquals("Война и мир", book.meta.title)
        assertEquals(listOf("Лев Николаевич Толстой", "Козьма"), book.meta.authors)
        assertEquals("ru", book.meta.language)
    }

    @Test
    fun `top-level sections become chapters, with the body title and cover leading`() {
        val lead = book.chapters[0].blocks
        assertEquals(Block.Image("cover.jpg"), lead[0])
        assertEquals("cover.jpg", book.meta.cover)
        assertEquals(Block.Heading("Лев Толстой\nВойна и мир", 1), lead[1])
        assertEquals(Block.Paragraph("Эпиграф к книге.", kind = ParagraphKind.EPIGRAPH), lead[2])
        assertEquals(3, lead.size)

        val part1 = book.chapters[1].blocks
        assertEquals(Block.Heading("Часть первая", 1), part1[0])
        assertEquals(Block.Heading("Глава 1\nНачало", 2), part1[3])
        // The long first chapter pushes the second one into its own part.
        assertEquals(Block.Heading("Глава 2", 2), book.chapters[2].blocks[0])
        assertEquals(Block.Heading("Подглава", 3), book.chapters[2].blocks[2])
        assertEquals(Block.Heading("Ещё глубже", 3), book.chapters[2].blocks[4])
        assertEquals(Block.Heading("Часть вторая", 1), book.chapters[3].blocks[0])
        assertEquals(listOf(Block.Paragraph("Раздел без заголовка.")), book.chapters[4].blocks)
        assertEquals(6, book.chapters.size)

        assertEquals(listOf("Лев Толстой Война и мир", "Часть первая", "Глава 2", "Часть вторая", null, "Примечания"), book.chapters.map { it.title })
        assertTrue(paragraphs(book).none { "Not part of the text" in it.text })
    }

    @Test
    fun `contents has every titled section with its level and position after splitting`() {
        assertEquals(
            listOf("Часть первая", "Глава 1 Начало", "Глава 2", "Подглава", "Ещё глубже", "Часть вторая", "Примечания"),
            book.toc.map { it.title },
        )
        assertEquals(listOf(0, 1, 1, 2, 3, 0, 0), book.toc.map { it.level })
        assertEquals(
            listOf(Position(1, 0, 0), Position(1, 3, 0), Position(2, 0, 0), Position(2, 2, 0), Position(2, 4, 0), Position(3, 0, 0), Position(5, 0, 0)),
            book.toc.map { it.position },
        )
        for (entry in book.toc) {
            val heading = book.chapters[entry.position.chapter].blocks[entry.position.block] as Block.Heading
            assertEquals(entry.title, heading.text.replace('\n', ' '))
        }
    }

    @Test
    fun `inline styles and note references`() {
        val p = paragraphs(book).first { it.text.startsWith("Текст с") }
        assertEquals("Текст с курсивом, жирным, x2, сноской[1] и ссылкой2.", p.text)
        fun styled(style: SpanStyle) = p.spans.filter { it.style == style }.map { p.text.substring(it.start, it.end) }
        assertEquals(listOf("курсивом"), styled(SpanStyle.ITALIC))
        assertEquals(listOf("жирным"), styled(SpanStyle.BOLD))
        assertEquals(listOf("2"), styled(SpanStyle.SUPERSCRIPT))
        // One marked type="note", one found by its link into the notes body.
        assertEquals(listOf("[1]", "2"), styled(SpanStyle.FOOTNOTE_REF))
        assertEquals(listOf("n1", "n2"), p.spans.filter { it.style == SpanStyle.FOOTNOTE_REF }.map { it.ref })

        assertEquals(Block.Paragraph("зачёркнуто и код и сайт"), paragraph("зачёркнуто и код и сайт"))
    }

    @Test
    fun `a superscript note marker is one marker, and subscripts are kept`() {
        val doc = """
            <FictionBook xmlns:l="http://www.w3.org/1999/xlink"><body><section>
            <p>A<a l:href="#n1" type="note"><sup>1</sup></a> B<a l:href="#n2"><sup>2</sup></a> C<sup><a l:href="#n1">3</a></sup> H<sub>2</sub>O, x<sup>2</sup></p>
            </section></body><body name="notes"><section id="n1"><p>Один.</p></section><section id="n2"><p>Два.</p></section></body></FictionBook>
        """.trimIndent()
        val p = paragraphs(BookParser.parse(file(doc.toByteArray()))).first()
        assertEquals("A1 B2 C3 H2O, x2", p.text)
        assertEquals(
            listOf(
                "1" to SpanStyle.FOOTNOTE_REF, "2" to SpanStyle.FOOTNOTE_REF, "3" to SpanStyle.FOOTNOTE_REF,
                "2" to SpanStyle.SUBSCRIPT, "2" to SpanStyle.SUPERSCRIPT,
            ),
            p.spans.sortedBy { it.start }.map { p.text.substring(it.start, it.end) to it.style },
        )
    }

    @Test
    fun `epigraphs, poems, citations, subtitles and tables`() {
        assertEquals(ParagraphKind.EPIGRAPH, paragraph("Эпиграф части.").kind)
        assertEquals(ParagraphKind.EPIGRAPH, paragraph("Автор эпиграфа").kind)
        assertEquals(ParagraphKind.CENTERED, paragraph("* * *").kind)
        assertEquals(ParagraphKind.CENTERED, paragraph("Стихи").kind)
        assertEquals(ParagraphKind.POEM, paragraph("Первая строка,").kind)
        assertEquals(ParagraphKind.POEM, paragraph("вторая строка.").kind)
        assertEquals(ParagraphKind.POEM_STANZA, paragraph("Третья.").kind)
        assertEquals(ParagraphKind.QUOTE, paragraph("Цитата.").kind)
        assertEquals(ParagraphKind.QUOTE, paragraph("Кто-то").kind)
        assertEquals(ParagraphKind.NORMAL, paragraph("А | Б").kind)
        assertEquals(listOf(Span(4, 5, SpanStyle.ITALIC)), paragraph("1 | 2").spans)

        // Empty lines leave nothing behind: the subtitle is followed by the poem title.
        val blocks = book.chapters[1].blocks
        val subtitle = blocks.indexOf(paragraph("* * *"))
        assertEquals(paragraph("Стихи"), blocks[subtitle + 1])
    }

    @Test
    fun `notes form a chapter after the text, each note starting with its number`() {
        val notes = book.chapters.last().blocks
        assertEquals(Block.Heading("Примечания", 1), notes[0])
        assertEquals(
            Block.Paragraph("1 Текст первой сноски.", listOf(Span(0, 1, SpanStyle.BOLD), Span(8, 14, SpanStyle.ITALIC))),
            notes[1],
        )
        assertEquals(Block.Paragraph("2 Вторая сноска.", listOf(Span(0, 1, SpanStyle.BOLD))), notes[2])
        assertEquals(Block.Paragraph("Её второй абзац."), notes[3])
        assertEquals(4, notes.size)
    }

    @Test
    fun `a marker leads to its note, which ends where the next one starts`() {
        assertEquals(listOf("1 Текст первой сноски."), book.note("n1").map { it.text })
        assertEquals(listOf("2 Вторая сноска.", "Её второй абзац."), book.note("n2").map { it.text })
        assertEquals(emptyList(), book.note("missing"))
    }

    @Test
    fun `images are decoded from the binaries on demand`() {
        val image = book.chapters[1].blocks.filterIsInstance<Block.Image>().single()
        assertEquals(Block.Image("pic.png", "Картинка"), image)
        assertContentEquals(png, assertNotNull(book.resources.open("pic.png")))
        assertContentEquals(jpeg, assertNotNull(book.resources.open("cover.jpg")))
        assertNull(book.resources.open("missing.png"))
    }

    @Test
    fun `binaries are found in the raw bytes of any encoding`() {
        val doc = "<FictionBook><body><p>Я</p></body><binary id=\"a\" content-type=\"image/png\">${base64(png)}</binary></FictionBook>"
        for (charset in listOf(Charsets.UTF_8, Charset.forName("windows-1251"), Charsets.UTF_16LE, Charsets.UTF_16BE)) {
            assertContentEquals(png, Fb2Resources(file(doc.toByteArray(charset))).open("a"), charset.name())
        }
        val utf16 = BookParser.parse(file(byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + doc.toByteArray(Charsets.UTF_16LE)))
        assertEquals(Block.Paragraph("Я"), utf16.chapters[0].blocks[0])
        assertContentEquals(png, utf16.resources.open("a"))
    }

    private fun russian(declaration: String) = """
        <?xml version="1.0"$declaration?>
        <FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0">
          <description><title-info><book-title>Анна Каренина</book-title><lang>ru</lang></title-info></description>
          <body><section><title><p>Часть первая</p></title>
            <p>Все счастливые семьи похожи друг на друга, каждая несчастливая семья несчастлива по-своему.</p>
            <p>Всё смешалось в доме Облонских. Жена узнала, что муж был в связи с бывшею в их доме француженкою-гувернанткой.</p>
          </section></body>
        </FictionBook>
    """.trimIndent()

    private fun assertRussian(book: Book) {
        assertEquals("Анна Каренина", book.meta.title)
        assertEquals(Block.Heading("Часть первая", 1), book.chapters[0].blocks[0])
        assertEquals(
            "Все счастливые семьи похожи друг на друга, каждая несчастливая семья несчастлива по-своему.",
            (book.chapters[0].blocks[1] as Block.Paragraph).text,
        )
    }

    @Test
    fun `the declared encoding is honoured`() {
        for (name in listOf("windows-1251", "KOI8-R")) {
            assertRussian(BookParser.parse(file(russian(" encoding=\"$name\"").toByteArray(Charset.forName(name)))))
        }
    }

    @Test
    fun `a missing or wrong declaration falls back to detection`() {
        val cp1251 = Charset.forName("windows-1251")
        assertRussian(BookParser.parse(file(russian("").toByteArray(cp1251))))
        assertRussian(BookParser.parse(file(russian(" encoding=\"utf-8\"").toByteArray(cp1251))))
        // Converted to UTF-8 without updating the declaration.
        assertRussian(BookParser.parse(file(russian(" encoding=\"windows-1251\"").toByteArray())))
        val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
        assertRussian(BookParser.parse(file(bom + russian(" encoding=\"utf-8\"").toByteArray())))
    }

    @Test
    fun `fb2 zip is read from the archive`() {
        val archive = zip("readme.txt" to "hello".toByteArray(), "Tolstoy_War_and_Peace.fb2" to fb2.toByteArray())
        val zipped = BookParser.parse(archive, "War_and_Peace.fb2.zip")
        assertEquals("Война и мир", zipped.meta.title)
        assertEquals(book.toc, zipped.toc)
        assertEquals(book.chapters.map { it.blocks }, zipped.chapters.map { it.blocks })
        assertContentEquals(png, assertNotNull(zipped.resources.open("pic.png")))
        assertContentEquals(jpeg, assertNotNull(zipped.resources.open("cover.jpg")))
    }

    @Test
    fun `a zip with neither an epub nor an fb2 is unsupported`() {
        val archive = zip("book.txt" to "text".toByteArray(), "cover.png" to png, "book.fb2.bak" to fb2.toByteArray())
        assertFailsWith<UnsupportedFormatException> { BookParser.detect(archive) }
        assertFailsWith<UnsupportedFormatException> { BookParser.parse(archive) }
    }

    @Test
    fun `the format is detected from the content`() {
        assertEquals(SourceFormat.FB2, BookParser.detect(file(fb2.toByteArray(), ".txt")))
        assertEquals(SourceFormat.FB2_ZIP, BookParser.detect(zip("a/book.FB2" to fb2.toByteArray())))
        assertEquals(SourceFormat.TXT, BookParser.detect(file("Просто текст.".toByteArray(), ".fb2")))
    }

    @Test
    fun `fb2 is detected by its root element, not by a mention`() {
        val prefixed = """
            <?xml version="1.0" encoding="UTF-8"?>
            <!-- made by hand -->
            <fb:FictionBook xmlns:fb="http://www.gribuser.ru/xml/fictionbook/2.0" xmlns:xlink="http://www.w3.org/1999/xlink">
              <fb:body><fb:section><fb:p>Текст с <fb:emphasis>курсивом</fb:emphasis>.</fb:p>
                <fb:image xlink:href="#x.png"/></fb:section></fb:body>
              <fb:binary id="x.png" content-type="image/png">${base64(png)}</fb:binary>
            </fb:FictionBook>
        """.trimIndent()
        val book = BookParser.parse(file(prefixed.toByteArray()), "hand_made.fb2")
        assertEquals("hand made", book.meta.title)
        assertEquals(Block.Paragraph("Текст с курсивом.", listOf(Span(8, 16, SpanStyle.ITALIC))), book.chapters[0].blocks[0])
        assertEquals(Block.Image("x.png"), book.chapters[0].blocks[1])
        assertContentEquals(png, assertNotNull(book.resources.open("x.png")))

        val text = "A text that mentions <FictionBook> in passing.\n".repeat(30)
        assertTrue(paragraphs(BookParser.parse(file(text.toByteArray(), ".txt"))).first().text.startsWith("A text"))
    }

    @Test
    fun `sloppy files still give their text`() {
        val sloppy = """
            <?xml version="1.0" encoding="utf-8"?>
            <FictionBook>
              <body>
                <p>Абзац прямо в body.</p>
                <section>
                  Текст без абзаца.
                  <unknown-tag>Неизвестный тег.</unknown-tag>
                  <p>Неэкранированный & амперсанд&nbsp;и <foo>вложенный</foo> тег</p>
                  <div><p>Абзац в div.</p></div>
                </section>
              </body>
              <body name="notes"><section id="n1"><p>Сноска без заголовков.</p></section></body>
            </FictionBook>
        """.trimIndent()
        val book = BookParser.parse(file(sloppy.toByteArray()), "sloppy.fb2")
        assertEquals("sloppy", book.meta.title)
        assertEquals(
            listOf("Абзац прямо в body.", "Текст без абзаца.", "Неизвестный тег.", "Неэкранированный & амперсанд\u00A0и вложенный тег", "Абзац в div."),
            paragraphs(book).take(5).map { it.text },
        )
        // Without a title and language, the notes get a default English title.
        assertEquals(Block.Heading("Notes", 1), book.chapters.last().blocks[0])
        assertEquals("Notes", book.toc.single().title)
    }

    /** Runs [parse] on a 1 MB stack, as small as Android gives background threads. */
    private fun <T> onSmallStack(parse: () -> T): T {
        var result: Result<T>? = null
        val thread = Thread(null, { result = runCatching(parse) }, "parse", 1L shl 20)
        thread.start()
        thread.join()
        return result!!.getOrThrow()
    }

    @Test
    fun `thousands of nested elements do not overflow the stack`() {
        val inline = "<FictionBook><body><section><p>" + "<emphasis>".repeat(3000) + "deep" + "</emphasis>".repeat(3000) +
            " end</p></section></body></FictionBook>"
        val inlineBook = onSmallStack { BookParser.parse(file(inline.toByteArray())) }
        assertEquals("deep end", (inlineBook.chapters[0].blocks.single() as Block.Paragraph).text)

        val sections = "<FictionBook><body><section>" + "<section><cite>".repeat(1500) + "<p>Inner.</p>" +
            "</cite></section>".repeat(1500) + "</section></body></FictionBook>"
        val sectionBook = onSmallStack { BookParser.parse(file(sections.toByteArray())) }
        assertEquals("Inner.", (sectionBook.chapters.flatMap { it.blocks }.single() as Block.Paragraph).text)
    }

    @Test
    fun `a huge paragraph is cut into blocks and its note links follow the text`() {
        val words = "Слово. ".repeat(2000)
        val doc = """
            <FictionBook xmlns:l="http://www.w3.org/1999/xlink"><body><section>
            <p>$words<emphasis>курсив</emphasis> $words сноска<a l:href="#n1">1</a> конец.</p>
            </section></body><body name="notes"><section id="n1"><p>Сноска.</p></section></body></FictionBook>
        """.trimIndent()
        val book = BookParser.parse(file(doc.toByteArray()))
        val parts = book.chapters[0].blocks.filterIsInstance<Block.Paragraph>()
        assertTrue(parts.size >= 2)
        assertTrue(parts.all { it.length <= ParagraphSplitter.MAX_CHARS })
        assertEquals(listOf(ParagraphKind.NORMAL) + List(parts.size - 1) { ParagraphKind.CONTINUATION }, parts.map { it.kind })
        val styled = parts.flatMap { p -> p.spans.map { p.text.substring(it.start, it.end) to it.style } }
        assertEquals(listOf("курсив" to SpanStyle.ITALIC, "1" to SpanStyle.FOOTNOTE_REF), styled)
    }

    @Test
    fun `images of a zipped fb2 come from the document extracted next to it`() {
        val archive = zip("book.fb2" to fb2.toByteArray())
        val cache = Fb2Parser.documentCache(archive)
        try {
            val parsed = BookParser.parse(archive)
            assertContentEquals(png, assertNotNull(parsed.resources.open("pic.png")))
            assertTrue(cache.isFile)
            assertContentEquals(fb2.toByteArray(), cache.readBytes())
            // A restored book finds the extracted document instead of inflating the archive again.
            assertContentEquals(jpeg, assertNotNull(Fb2Parser.resources(archive).open("cover.jpg")))
        } finally {
            cache.delete()
        }
    }

    @Test
    fun `an fb2 without text is broken`() {
        val empty = file("<?xml version=\"1.0\"?><FictionBook><description/><body/></FictionBook>".toByteArray())
        assertFailsWith<BookParseException> { BookParser.parse(empty) }
    }
}
