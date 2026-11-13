package app.inkmode.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.inkmode.formats.BookParseException
import app.inkmode.formats.BookStore
import app.inkmode.model.Book
import app.inkmode.model.BookMeta
import app.inkmode.model.Chapter
import app.inkmode.model.Position
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LibraryTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val booksDir = File(context.filesDir, Library.BOOKS_DIR)
    private lateinit var db: LibraryDatabase
    private lateinit var library: Library
    private var now = 1_000L

    @BeforeTest
    fun setUp() {
        context.filesDir.deleteRecursively()
        context.filesDir.mkdirs()
        db = Room.inMemoryDatabaseBuilder(context, LibraryDatabase::class.java).build()
        library = Library(context, db, clock = { now }, positionDelayMillis = 50)
    }

    @AfterTest
    fun tearDown() = db.close()

    @Test
    fun `a book zipped on its own is stored unzipped under its own name`() = runBlocking<Unit> {
        val text = txt("Inside the archive.\n\nSecond paragraph.")
        val zipped = java.io.ByteArrayOutputStream().also { bytes ->
            java.util.zip.ZipOutputStream(bytes).use { zip ->
                zip.putNextEntry(java.util.zip.ZipEntry("__MACOSX/._story.txt")); zip.write(byteArrayOf(0)); zip.closeEntry()
                zip.putNextEntry(java.util.zip.ZipEntry("folder/story.txt")); zip.write(text); zip.closeEntry()
            }
        }.toByteArray()
        val id = assertIs<ImportResult.Added>(library.import(zipped.opener(), "story.zip")).id
        val book = assertNotNull(library.book(id))
        assertEquals("story", book.title)
        assertEquals(BookFormat.TXT, book.format)
        assertEquals("story.txt", book.fileName)
        assertTrue(File(booksDir, "$id/source").readBytes().contentEquals(text))
        // The same archive again is the same book.
        assertIs<ImportResult.Existing>(library.import(zipped.opener(), "story.zip"))
    }

    @Test
    fun `bookmarks come in reading order and go with their book`() = runBlocking<Unit> {
        val id = assertIs<ImportResult.Added>(library.import(txt("One.\n\nTwo.").opener(), "a.txt")).id
        library.addBookmark(id, Position(0, 1, 0), "Two.")
        library.addBookmark(id, Position(0, 0, 0), "One.")
        val marks = library.bookmarks(id).first()
        assertEquals(listOf("One.", "Two."), marks.map { it.snippet })

        library.removeBookmarks(listOf(marks[0].id))
        assertEquals(listOf("Two."), library.bookmarks(id).first().map { it.snippet })

        library.delete(id)
        assertEquals(emptyList(), library.bookmarks(id).first())
    }

    @Test
    fun `import stores the copy, the model and the row`() = runBlocking<Unit> {
        val bytes = txt("First line.\n\nSecond paragraph.")
        val id = assertIs<ImportResult.Added>(library.import(bytes.opener(), "My_Story.txt")).id

        val book = assertNotNull(library.book(id))
        assertEquals("My Story", book.title)
        assertEquals(BookFormat.TXT, book.format)
        assertEquals("My_Story.txt", book.fileName)
        assertEquals(bytes.size.toLong(), book.fileSize)
        assertEquals(1_000L, book.addedAt)
        assertNull(book.lastOpenedAt)
        assertNull(book.progress)
        assertEquals(Position.START, book.position)
        assertTrue(book.isAvailable)

        assertTrue(File(booksDir, "$id/source").readBytes().contentEquals(bytes))
        assertTrue(File(booksDir, "$id/model").exists())
        assertEquals(listOf(id.toString()), booksDir.list()!!.toList())
    }

    @Test
    fun `epub metadata comes from the content, not the file name`() = runBlocking<Unit> {
        val id = assertIs<ImportResult.Added>(library.import(epub("Real Title").opener(), "download.bin")).id

        val book = assertNotNull(library.book(id))
        assertEquals("Real Title", book.title)
        assertEquals(listOf("Jane Author", "John Coauthor"), book.authors)
        assertEquals("en", book.language)
        assertEquals(BookFormat.EPUB, book.format)
    }

    @Test
    fun `the same content imported again returns the existing book`() = runBlocking<Unit> {
        val bytes = epub("Twice")
        val first = assertIs<ImportResult.Added>(library.import(bytes.opener(), "a.epub")).id

        val second = library.import(bytes.opener(), "renamed copy.epub")

        assertEquals(ImportResult.Existing(first), second)
        assertEquals(1, library.books().first().size)
        assertEquals(listOf(first.toString()), booksDir.list()!!.toList())
    }

    @Test
    fun `unsupported file leaves nothing behind`() = runBlocking<Unit> {
        val binary = ByteArray(1000) { (it % 7).toByte() }

        val result = assertIs<ImportResult.Failed>(library.import(binary.opener(), "photo.jpg"))

        assertEquals(ImportFailure.UNSUPPORTED, result.reason)
        assertNothingImported()
    }

    @Test
    fun `broken archive leaves nothing behind`() = runBlocking<Unit> {
        val broken = byteArrayOf('P'.code.toByte(), 'K'.code.toByte(), 3, 4) + ByteArray(200) { 0x55 }

        val result = assertIs<ImportResult.Failed>(library.import(broken.opener(), "book.epub"))

        assertEquals(ImportFailure.BROKEN, result.reason)
        assertNothingImported()
    }

    @Test
    fun `read error leaves nothing behind`() = runBlocking<Unit> {
        val failing = object : InputStream() {
            private var left = 10_000
            override fun read(): Int = if (left-- > 0) 'a'.code else throw IOException("Connection lost")
        }

        val result = assertIs<ImportResult.Failed>(library.import({ failing }, "book.txt"))

        assertEquals(ImportFailure.IO, result.reason)
        assertNothingImported()
    }

    @Test
    fun `leftovers of an interrupted import are cleared`() = runBlocking<Unit> {
        // A crash during the transaction leaves files under the id SQLite hands out next.
        File(booksDir, "1").mkdirs()
        File(booksDir, "1/stale").writeText("old")
        File(booksDir, ".incoming").mkdirs()
        File(booksDir, ".incoming/source").writeText("half")

        val id = assertIs<ImportResult.Added>(library.import(txt("Fresh.").opener(), "fresh.txt")).id

        assertEquals(1, id)
        assertEquals(setOf("model", "source", "cover.none"), File(booksDir, "1").list()!!.toSet())
        assertFalse(File(booksDir, ".incoming").exists())
    }

    @Test
    fun `books are listed by last opening, then never opened ones newest first`() = runBlocking<Unit> {
        val a = add("A")
        val b = add("B")
        val c = add("C")
        val d = add("D")
        now = 10_000; library.markOpened(b)
        now = 11_000; library.markOpened(a)

        assertEquals(listOf(a, b, d, c), library.books().first().map { it.id })
        assertEquals(a, library.current()?.id)
    }

    @Test
    fun `current is null until a book is opened`() = runBlocking<Unit> {
        add("Never opened")
        assertNull(library.current())
    }

    @Test
    fun `opening gives a percent of zero before the first page turn`() = runBlocking<Unit> {
        val id = add("Opened")
        now = 5_000
        library.markOpened(id)

        val book = assertNotNull(library.book(id))
        assertEquals(0f, book.progress)
        assertEquals(5_000L, book.lastOpenedAt)
    }

    @Test
    fun `open reads the saved model without parsing the source`() = runBlocking<Unit> {
        val id = add("Saved")
        // A TXT model needs nothing from the source, so a missing source shows the parser was not used.
        File(booksDir, "$id/source").delete()

        assertEquals("Saved", library.open(id).meta.title)
    }

    @Test
    fun `open parses the source again when the model is missing or outdated`() = runBlocking<Unit> {
        val id = assertIs<ImportResult.Added>(library.import(epub("Reparsed").opener(), "r.epub")).id
        val model = File(booksDir, "$id/model")

        model.delete()
        assertEquals("Reparsed", library.open(id).meta.title)
        assertTrue(model.exists())

        model.writeBytes(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8))
        assertEquals(listOf("Jane Author", "John Coauthor"), library.open(id).meta.authors)
        assertNotNull(BookStore.read(model, File(booksDir, "$id/source")))
    }

    @Test
    fun `open of an unknown book fails`() {
        assertFailsWith<NoSuchElementException> { runBlocking { library.open(42) } }
    }

    @Test
    fun `only the last position of a burst of page turns is written`() = runBlocking<Unit> {
        val id = add("Turned")
        for (block in 1..20) library.savePosition(id, Position(0, block, 0), block / 100f)

        library.flushPositions()

        val book = assertNotNull(library.book(id))
        assertEquals(Position(0, 20, 0), book.position)
        assertEquals(0.2f, book.progress)
    }

    @Test
    fun `saved position reaches the database without a flush`() = runBlocking<Unit> {
        val id = add("Background")
        library.savePosition(id, Position(1, 2, 3), 0.5f)

        val stored = withTimeout(5_000) { library.books().first { it.single().position == Position(1, 2, 3) } }

        assertEquals(0.5f, stored.single().progress)
    }

    @Test
    fun `delete removes the row and the files`() = runBlocking<Unit> {
        val kept = add("Kept")
        val deleted = add("Deleted")
        library.savePosition(deleted, Position(0, 1, 0), 0.1f)

        library.delete(deleted)
        library.flushPositions()

        assertEquals(listOf(kept), library.books().first().map { it.id })
        assertNull(library.book(deleted))
        assertFalse(File(booksDir, deleted.toString()).exists())
        assertTrue(File(booksDir, kept.toString()).exists())
    }

    @Test
    fun `importing again after a restore without files brings the book back with its position`() = runBlocking<Unit> {
        val bytes = epub("Restored")
        val id = assertIs<ImportResult.Added>(library.import(bytes.opener(), "r.epub")).id
        library.markOpened(id)
        library.savePosition(id, Position(1, 0, 0), 0.6f)
        library.flushPositions()
        File(booksDir, id.toString()).deleteRecursively()
        assertFalse(assertNotNull(library.book(id)).isAvailable)

        // The list a screen is already watching must update too, though no column changed.
        val listShowsIt = async(Dispatchers.IO) {
            withTimeout(5_000) { library.books().first { it.single().isAvailable } }
        }
        delay(300)
        assertEquals(ImportResult.Existing(id), library.import(bytes.opener(), "r.epub"))
        listShowsIt.await()

        val book = assertNotNull(library.book(id))
        assertTrue(book.isAvailable)
        assertEquals(Position(1, 0, 0), book.position)
        assertEquals("Restored", library.open(id).meta.title)
    }

    @Test
    fun `stage 1 book becomes the current library book at its position`() = runBlocking<Unit> {
        val bytes = epub("Stage One")
        val legacy = File(context.filesDir, "book").apply { mkdirs() }
        File(legacy, "current").writeBytes(bytes)
        File(legacy, "current.model").writeText("old model")
        val prefs = context.getSharedPreferences("reader", Context.MODE_PRIVATE)
        prefs.edit().putString("book_name", "stage.epub").putString("position", "1:0:0").putString("tone", "SEPIA").commit()
        now = 7_000

        val id = assertNotNull(library.migrateLegacy())

        val book = assertNotNull(library.current())
        assertEquals(id, book.id)
        assertEquals("Stage One", book.title)
        assertEquals("stage.epub", book.fileName)
        assertEquals(Position(1, 0, 0), book.position)
        val parsed: Book = library.open(id)
        assertEquals(parsed.progress(Position(1, 0, 0)), book.progress)
        assertTrue(book.progress!! > 0f)
        assertEquals(7_000L, book.lastOpenedAt)

        assertFalse(legacy.exists())
        assertNull(prefs.getString("position", null))
        assertNull(prefs.getString("book_name", null))
        assertEquals("SEPIA", prefs.getString("tone", null))

        assertNull(library.migrateLegacy())
        assertEquals(1, library.books().first().size)
    }

    @Test
    fun `migration without a stage 1 book does nothing`() = runBlocking<Unit> {
        assertNull(library.migrateLegacy())
        assertTrue(library.books().first().isEmpty())
    }

    @Test
    fun `stage 1 position out of range is clamped`() = runBlocking<Unit> {
        val legacy = File(context.filesDir, "book").apply { mkdirs() }
        File(legacy, "current").writeBytes(txt("Only one paragraph."))
        context.getSharedPreferences("reader", Context.MODE_PRIVATE).edit().putString("position", "9:9:9").commit()

        val id = assertNotNull(library.migrateLegacy())

        val book = assertNotNull(library.book(id))
        assertEquals("current", book.fileName)
        assertEquals(0, book.position.chapter)
    }

    @Test
    fun `a book parsed again keeps its place and bookmarks at the same text`() = runBlocking<Unit> {
        val id = assertIs<ImportResult.Added>(library.import(txt("First one.\n\nSecond one.\n\nThird one.").opener(), "s.txt")).id
        val model = File(booksDir, "$id/model")
        val blocks = library.open(id).chapters.single().blocks
        assertEquals(3, blocks.size)
        // An older version cut the same text into two chapters.
        val old = Book(BookMeta("cut"), listOf(Chapter(null, blocks.take(1)), Chapter(null, blocks.drop(1))), emptyList())
        BookStore.write(old, model)
        val bytes = model.readBytes()
        byteArrayOf(0, 0, 0, 8).copyInto(bytes, destinationOffset = 4)
        model.writeBytes(bytes)
        db.books().updatePosition(id, Position(1, 1, 2), 0.5f)
        db.books().updateTitle(id, "cut")
        library.addBookmark(id, Position(1, 0, 3), "Second")

        library.open(id)

        val row = assertNotNull(library.book(id))
        assertEquals(Position(0, 2, 2), row.position)
        assertEquals(Position(0, 1, 3), library.bookmarks(id).first().single().position)
        // The title the old parse gave follows the new one.
        assertEquals("s", row.title)
    }

    @Test
    fun `a model that throws on reading is deleted and the source parsed again`() = runBlocking<Unit> {
        val id = assertIs<ImportResult.Added>(library.import(epub("Corrupt").opener(), "c.epub")).id
        val model = File(booksDir, "$id/model")
        val source = File(booksDir, "$id/source")
        // The title's length, right after the header: negative, then too large for any array.
        for (length in listOf(byteArrayOf(-1, -1, -1, -1), byteArrayOf(0x7F, -1, -1, -1))) {
            val bytes = model.readBytes()
            length.copyInto(bytes, destinationOffset = 9)
            model.writeBytes(bytes)

            assertEquals("Corrupt", library.open(id).meta.title)
            assertEquals("Corrupt", assertNotNull(BookStore.read(model, source)).meta.title)
        }
    }

    @Test
    fun `a model without anything to read fails to open with a clear exception`() = runBlocking<Unit> {
        val id = add("Blank")
        BookStore.write(Book(BookMeta("Blank"), listOf(Chapter(null, emptyList())), emptyList()), File(booksDir, "$id/model"))

        assertFailsWith<BookParseException> { library.open(id) }
    }

    @Test
    fun `files with nothing to read are turned away as broken`() = runBlocking<Unit> {
        for ((name, bytes) in listOf(
            "empty.txt" to ByteArray(0),
            "bom.txt" to byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()),
            "utf16-bom.txt" to byteArrayOf(0xFF.toByte(), 0xFE.toByte()),
            "spaces.txt" to " \n\n\t \r\n  \n".toByteArray(),
            "empty.fb2" to """<?xml version="1.0"?><FictionBook><body></body></FictionBook>""".toByteArray(),
        )) {
            val result = assertIs<ImportResult.Failed>(library.import(bytes.opener(), name), name)
            assertEquals(ImportFailure.BROKEN, result.reason, name)
            assertNothingImported()
        }
    }

    @Test
    fun `a book nested deep enough to overflow the parser fails as broken instead of crashing`() {
        val depth = 50_000
        val fb2 = """<?xml version="1.0" encoding="utf-8"?><FictionBook><body><section><p>""" +
            "<emphasis>".repeat(depth) + "x" + "</emphasis>".repeat(depth) + "</p></section></body></FictionBook>"
        var result: Result<ImportResult>? = null
        // A small stack, as on an Android background thread, so the overflow happens if it can.
        val thread = Thread(null, { result = runCatching { runBlocking { library.import(fb2.toByteArray().opener(), "deep.fb2") } } }, "import", 256L * 1024)
        thread.start()
        thread.join()

        val imported = assertNotNull(result).getOrThrow()
        if (imported is ImportResult.Failed) {
            assertEquals(ImportFailure.BROKEN, imported.reason)
            runBlocking { assertNothingImported() }
        }
    }

    @Test
    fun `memory and stack exhaustion while parsing become a parse failure`() {
        assertIs<OutOfMemoryError>(assertFailsWith<BookParseException> { withinLimits { throw OutOfMemoryError() } }.cause)
        assertIs<StackOverflowError>(assertFailsWith<BookParseException> { withinLimits { throw StackOverflowError() } }.cause)
    }

    @Test
    fun `a read right after a page turn waits for the position write in progress`() = runBlocking<Unit> {
        val held = CountDownLatch(1)
        val release = CountDownLatch(1)
        val pool = Executors.newCachedThreadPool()
        val hold = AtomicBoolean(false)
        db.close()
        // Room starts writes on the transaction executor. Holding the first task after the page turn
        // holds the position write after the flush took it off the pending map, before it takes
        // the connection, so a read that does not wait sees the old row.
        db = Room.inMemoryDatabaseBuilder(context, LibraryDatabase::class.java)
            .setTransactionExecutor { task ->
                pool.execute {
                    if (hold.compareAndSet(true, false)) { held.countDown(); release.await() }
                    task.run()
                }
            }
            .build()
        library = Library(context, db, clock = { now }, positionDelayMillis = 0)
        val id = add("Raced")

        hold.set(true)
        library.savePosition(id, Position(0, 7, 0), 0.7f)
        assertTrue(held.await(5, TimeUnit.SECONDS))
        val read = async(Dispatchers.IO) { library.book(id) }
        delay(200)
        release.countDown()

        assertEquals(Position(0, 7, 0), assertNotNull(read.await()).position)
        pool.shutdown()
    }

    private suspend fun add(title: String): Long {
        now += 1
        return assertIs<ImportResult.Added>(library.import(txt("Text of $title.").opener(), "$title.txt")).id
    }

    private suspend fun assertNothingImported() {
        assertTrue(library.books().first().isEmpty())
        assertTrue(booksDir.list().orEmpty().isEmpty(), "Left in books/: ${booksDir.list()?.toList()}")
    }

    private fun ByteArray.opener(): () -> InputStream = { inputStream() }

    private fun txt(text: String) = text.toByteArray()

    private fun epub(title: String): ByteArray {
        val chapter = { heading: String, text: String ->
            """
            <?xml version="1.0" encoding="utf-8"?>
            <html xmlns="http://www.w3.org/1999/xhtml"><head><title>$heading</title></head>
            <body><h1>$heading</h1><p>$text</p></body></html>
            """.trimIndent()
        }
        val opf = """
            <?xml version="1.0" encoding="utf-8"?>
            <package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id">
              <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                <dc:title>$title</dc:title>
                <dc:creator>Jane Author</dc:creator>
                <dc:creator>John Coauthor</dc:creator>
                <dc:language>en</dc:language>
              </metadata>
              <manifest>
                <item id="c1" href="ch1.xhtml" media-type="application/xhtml+xml"/>
                <item id="c2" href="ch2.xhtml" media-type="application/xhtml+xml"/>
              </manifest>
              <spine><itemref idref="c1"/><itemref idref="c2"/></spine>
            </package>
        """.trimIndent()
        val container = """
            <?xml version="1.0"?>
            <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
              <rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles>
            </container>
        """.trimIndent()
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            fun put(name: String, content: String) {
                zip.putNextEntry(ZipEntry(name)); zip.write(content.toByteArray()); zip.closeEntry()
            }
            put("mimetype", "application/epub+zip")
            put("META-INF/container.xml", container)
            put("OEBPS/content.opf", opf)
            put("OEBPS/ch1.xhtml", chapter("One", "The first chapter of $title."))
            put("OEBPS/ch2.xhtml", chapter("Two", "The second chapter, a little longer than the first one."))
        }
        return bytes.toByteArray()
    }
}
