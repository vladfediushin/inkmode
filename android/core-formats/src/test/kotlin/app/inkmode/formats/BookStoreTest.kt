package app.inkmode.formats

import app.inkmode.model.Block
import app.inkmode.model.Book
import app.inkmode.model.BookMeta
import app.inkmode.model.Chapter
import app.inkmode.model.ParagraphKind
import app.inkmode.model.Position
import app.inkmode.model.Span
import app.inkmode.model.SpanStyle
import app.inkmode.model.TocEntry
import java.io.File
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class BookStoreTest {

    private val book = Book(
        meta = BookMeta("Война и мир", listOf("Лев Толстой"), "ru", cover = "cover.jpg"),
        chapters = listOf(
            Chapter(
                "Глава 1",
                listOf(
                    Block.Heading("Глава 1", 2, listOf(Span(0, 5, SpanStyle.BOLD))),
                    Block.Paragraph("Текст с курсивом¹", listOf(Span(9, 16, SpanStyle.ITALIC), Span(16, 17, SpanStyle.FOOTNOTE_REF))),
                    Block.Paragraph("Стих", kind = ParagraphKind.POEM),
                    Block.Image("OEBPS/a.png", null),
                    Block.Separator,
                ),
            ),
            Chapter(null, listOf(Block.Paragraph("x".repeat(70_000)))),
        ),
        toc = listOf(TocEntry("Глава 1", Position(0, 0, 0)), TocEntry("Дальше", Position(1, 0, 0), level = 1)),
    )

    @Test
    fun `a saved book reads back the same`() {
        val file = File.createTempFile("book", ".model").apply { deleteOnExit() }
        BookStore.write(book, file)
        val restored = assertNotNull(BookStore.read(file, File("unused")))

        assertEquals(book.meta, restored.meta)
        assertEquals(book.toc, restored.toc)
        assertEquals(book.chapters.map { it.title }, restored.chapters.map { it.title })
        assertEquals(book.chapters.map { it.blocks }, restored.chapters.map { it.blocks })
    }

    @Test
    fun `a missing or foreign file is not a book`() {
        assertNull(BookStore.read(File("/nonexistent/book.model"), File("unused")))
        val junk = File.createTempFile("junk", ".model").apply { deleteOnExit(); writeText("not a model") }
        assertNull(BookStore.read(junk, File("unused")))
    }

    @Test
    fun `a damaged model is not a book, whatever the damage`() {
        val small = Book(
            BookMeta("T", listOf("A"), "en"),
            listOf(Chapter("C", listOf(Block.Heading("H", 1), Block.Paragraph("Hello world", listOf(Span(0, 5, SpanStyle.BOLD)), ParagraphKind.QUOTE)))),
            listOf(TocEntry("H", Position(0, 0, 0))),
        )
        val file = File.createTempFile("book", ".model").apply { deleteOnExit() }
        BookStore.write(small, file)
        val good = file.readBytes()
        val damaged = File.createTempFile("damaged", ".model").apply { deleteOnExit() }
        // Every byte set to values that make lengths negative or huge and enum ordinals unknown.
        for (offset in good.indices) {
            for (value in listOf(0xFF, 0x7F, 0x00)) {
                damaged.writeBytes(good.copyOf().also { it[offset] = value.toByte() })
                BookStore.read(damaged, File("unused")) // returns a book or null, never throws
            }
        }
        for (cut in good.indices) {
            damaged.writeBytes(good.copyOf(cut))
            assertNull(BookStore.read(damaged, File("unused")), "cut at $cut")
        }
        // The length of the title, claiming almost 2 GB.
        damaged.writeBytes(good.copyOf().also { java.nio.ByteBuffer.wrap(it).putInt(9, 0x7FFFFFF0) })
        assertNull(BookStore.read(damaged, File("unused")))
    }

    @Test
    fun `a model without chapters or with spans outside the text is not a book`() {
        val file = File.createTempFile("book", ".model").apply { deleteOnExit() }
        BookStore.write(Book(BookMeta("T"), emptyList(), emptyList()), file)
        assertNull(BookStore.read(file, File("unused")))
        BookStore.write(Book(BookMeta("T"), listOf(Chapter(null, listOf(Block.Paragraph("Hi", listOf(Span(1, 5, SpanStyle.BOLD)))))), emptyList()), file)
        assertNull(BookStore.read(file, File("unused")))
        BookStore.write(Book(BookMeta("T"), listOf(Chapter(null, listOf(Block.Paragraph("Hi")))), listOf(TocEntry("X", Position(3, 0, 0)))), file)
        assertNull(BookStore.read(file, File("unused")))
    }

    @Test
    fun `a restored fb2 still has its images, plain or zipped`() {
        val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 42)
        val fb2 = """
            <?xml version="1.0" encoding="utf-8"?>
            <FictionBook xmlns:l="http://www.w3.org/1999/xlink">
              <body><section><title><p>Глава</p></title><p>Текст.</p><image l:href="#a.png"/></section></body>
              <binary id="a.png" content-type="image/png">${Base64.getEncoder().encodeToString(png)}</binary>
            </FictionBook>
        """.trimIndent().toByteArray()
        val plain = File.createTempFile("book", ".fb2").apply { deleteOnExit(); writeBytes(fb2) }
        val zipped = File.createTempFile("book", ".fb2.zip").apply {
            deleteOnExit()
            Fb2Parser.documentCache(this).deleteOnExit()
            ZipOutputStream(outputStream()).use { it.putNextEntry(ZipEntry("book.fb2")); it.write(fb2); it.closeEntry() }
        }
        for (source in listOf(plain, zipped)) {
            val model = File.createTempFile("book", ".model").apply { deleteOnExit() }
            val parsed = BookParser.parse(source)
            BookStore.write(parsed, model)
            val restored = assertNotNull(BookStore.read(model, source))

            assertEquals(parsed.chapters.map { it.blocks }, restored.chapters.map { it.blocks })
            assertEquals(parsed.toc, restored.toc)
            assertEquals(Block.Image("a.png"), restored.chapters[0].blocks[2])
            assertContentEquals(png, restored.resources.open("a.png"))
        }
    }
}
