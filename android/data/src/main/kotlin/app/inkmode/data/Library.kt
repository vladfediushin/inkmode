package app.inkmode.data

import android.annotation.SuppressLint
import android.content.Context
import android.database.SQLException
import android.util.Log
import androidx.room.withTransaction
import app.inkmode.formats.BookParseException
import app.inkmode.formats.BookParser
import app.inkmode.fixed.FixedBooks
import app.inkmode.fixed.FixedFormat
import app.inkmode.fixed.FixedOpenException
import app.inkmode.formats.BookStore
import app.inkmode.formats.SourceFormat
import app.inkmode.formats.UnsupportedFormatException
import app.inkmode.formats.ZipUnwrap
import app.inkmode.model.Block
import app.inkmode.model.Book
import app.inkmode.model.Position
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The book library: rows in Room, files in `filesDir/books/<id>/` (the source copy and the parsed
 * model). Keep one instance per process, from [get]: Room wants a single database object, and
 * imports and deletes go through one lock so a duplicate cannot slip in between the hash check and
 * the insert.
 */
class Library internal constructor(
    private val context: Context,
    private val db: LibraryDatabase,
    private val clock: () -> Long = System::currentTimeMillis,
    private val positionDelayMillis: Long = POSITION_DELAY_MILLIS,
) {
    private val dao = db.books()
    private val bookmarkDao = db.bookmarks()
    private val booksDir = File(context.filesDir, BOOKS_DIR)
    private val importLock = Mutex()
    /** One cover made at a time: rows appearing together would otherwise open their books all at once. */
    private val coverLock = Mutex()

    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, e -> Log.w(TAG, "Background write failed", e) },
    )
    private val pendingPositions = ConcurrentHashMap<Long, PendingPosition>()
    private val positionWriteScheduled = AtomicBoolean(false)

    /** Serializes position writes, so an older position never lands after a newer one. */
    private val positionLock = Mutex()

    fun books(): Flow<List<LibraryBook>> =
        dao.observeAll().map { rows -> rows.map { it.toLibraryBook() } }.flowOn(Dispatchers.IO)

    /** The most recently opened book, for Continue. */
    suspend fun current(): LibraryBook? {
        flushPositions()
        return withContext(Dispatchers.IO) { dao.current()?.toLibraryBook() }
    }

    suspend fun book(id: Long): LibraryBook? {
        flushPositions()
        return withContext(Dispatchers.IO) { dao.get(id)?.toLibraryBook() }
    }

    /**
     * Copies the file into the library. [input] is opened once; [displayName] gives the TXT title.
     * The format comes from the content. Whatever fails, no row and no files are left behind.
     */
    suspend fun import(input: () -> InputStream, displayName: String): ImportResult =
        withContext(Dispatchers.IO) { importLock.withLock { importLocked(input, displayName) } }

    /**
     * The parsed book, from the saved model when it is there and current; otherwise the source is
     * parsed again and the model rewritten. Throws [NoSuchElementException] for an unknown id and
     * the parser's exception when the source is gone or no longer parses; a book too large or
     * too deeply nested for memory, or with nothing to read, throws [BookParseException].
     */
    suspend fun open(id: Long): Book = withContext(Dispatchers.IO) {
        val source = sourceFile(id)
        // Fixed-layout books have no model: their engine opens the source each time.
        if (source.exists() && FixedBooks.detect(source) != null) {
            val row = dao.get(id) ?: throw NoSuchElementException("No book $id")
            return@withContext openFixed(source, row.fileName)
        }
        val model = modelFile(id)
        val book = readModel(id, model, source) ?: run {
            val row = dao.get(id) ?: throw NoSuchElementException("No book $id")
            val stale = runCatching { BookStore.read(model, source, stale = true) }.getOrNull()
            model.delete()
            withinLimits { BookParser.parse(source, row.fileName) }.also { book ->
                try {
                    BookStore.write(book, model)
                } catch (e: IOException) {
                    Log.w(TAG, "Could not save the model of book $id", e)
                }
                if (stale != null) carryOver(row, stale, book)
            }
        }
        // Imported before empty files were turned away; the reader cannot place a page in nothing.
        if (!book.hasContent()) throw BookParseException("Book $id has nothing to read")
        book
    }

    /** A PDF as a book; the caller closes [Book.fixed]. Failures read as a broken book. */
    private fun openFixed(source: File, fileName: String): Book = try {
        withinLimits { FixedBooks.open(source, BookParser.titleFromFileName(fileName)) }
    } catch (e: FixedOpenException) {
        throw BookParseException(e.message ?: "Could not open the document", e)
    }

    /**
     * A book parsed again by a newer version may be cut into chapters differently, and positions name a
     * chapter and a block: the reading position and bookmarks move to the same character of the text.
     * The title follows the parser too, unless it is not the one the old parse gave.
     */
    private suspend fun carryOver(row: BookEntity, old: Book, new: Book) {
        val move = { position: Position -> new.positionAt(old.charIndexOf(old.clamp(position))) }
        val position = move(row.position)
        if (position != row.position) dao.updatePosition(row.id, position, row.progress ?: new.progress(position))
        for (mark in bookmarkDao.list(row.id)) {
            val moved = move(mark.position)
            if (moved != mark.position) bookmarkDao.updatePosition(mark.id, moved)
        }
        if (row.title == old.meta.title && new.meta.title != row.title) dao.updateTitle(row.id, new.meta.title)
    }

    /**
     * The saved model, or null to parse the source again. [open] then replaces a model that does not
     * read, so a corrupt file costs one parse instead of making the book unopenable.
     */
    private fun readModel(id: Long, model: File, source: File): Book? {
        val book = try {
            withinLimits { BookStore.read(model, source) }
        } catch (e: Exception) {
            Log.w(TAG, "Could not read the model of book $id", e)
            null
        }
        return book
    }

    /**
     * The small cover of book [id], made now if the book came in before covers were kept: that
     * opens the book once. Null for a book without a cover, or one whose files are gone.
     */
    suspend fun cover(id: Long): File? = withContext(Dispatchers.IO) {
        val dir = bookDir(id)
        coverLock.withLock {
            if (!Covers.isKnown(dir) && sourceFile(id).exists()) {
                try {
                    val book = open(id)
                    try {
                        saveCover(book, dir)
                    } finally {
                        book.fixed?.close()
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Could not read the cover of book $id", e)
                }
            }
        }
        Covers.file(dir).takeIf { it.exists() }
    }

    /** A cover is a nicety: whatever goes wrong with it, the book stays. */
    private fun saveCover(book: Book, dir: File) {
        try {
            Covers.save(book, dir)
        } catch (e: IOException) {
            Log.w(TAG, "Could not save a cover", e)
        }
    }

    /** Bookmarks of book [bookId], in reading order. */
    fun bookmarks(bookId: Long): Flow<List<Bookmark>> =
        bookmarkDao.observe(bookId)
            .map { rows -> rows.map { Bookmark(it.id, it.position, it.snippet, it.createdAt) }.sortedBy { it.position } }
            .flowOn(Dispatchers.IO)

    suspend fun addBookmark(bookId: Long, position: Position, snippet: String) = withContext(Dispatchers.IO) {
        bookmarkDao.insert(BookmarkEntity(bookId = bookId, position = position, snippet = snippet, createdAt = clock()))
    }

    suspend fun removeBookmarks(ids: List<Long>) = withContext(Dispatchers.IO) { bookmarkDao.delete(ids) }

    suspend fun markOpened(id: Long) = withContext(Dispatchers.IO) { dao.markOpened(id, clock()) }

    /**
     * Remembers the reading position; call on every page turn. Does not block or suspend: the
     * write happens in the background, at most [POSITION_DELAY_MILLIS] later, and only the latest
     * position of a burst of turns is written. Call [flushPositions] when the reader goes to the
     * background.
     */
    fun savePosition(id: Long, position: Position, progress: Float) {
        pendingPositions[id] = PendingPosition(position, progress)
        if (positionWriteScheduled.compareAndSet(false, true)) {
            scope.launch {
                delay(positionDelayMillis)
                positionWriteScheduled.set(false)
                flushPositions()
            }
        }
    }

    /**
     * Writes positions passed to [savePosition] that are not stored yet. Takes the lock even when
     * nothing is pending: a flush in progress has taken its positions off the map before writing
     * them, and a caller about to read the row must wait for that write.
     */
    suspend fun flushPositions() {
        withContext(Dispatchers.IO) {
            positionLock.withLock {
                for (id in pendingPositions.keys) {
                    val pending = pendingPositions.remove(id) ?: continue
                    try {
                        dao.updatePosition(id, pending.position, pending.progress)
                    } catch (e: SQLException) {
                        Log.w(TAG, "Could not save the position of book $id", e)
                    }
                }
            }
        }
    }

    /** Removes the book and its copy inside the app. */
    suspend fun delete(id: Long) {
        pendingPositions.remove(id)
        withContext(Dispatchers.IO) {
            importLock.withLock {
                dao.delete(id)
                bookDir(id).deleteRecursively()
            }
        }
    }

    /**
     * Moves the single book of stage 1 (`filesDir/book/current`, its name and position in the
     * "reader" preferences) into the library as the current book, then removes the old files.
     * Cheap when there is nothing to move, so it can run on every start. Returns the book id when
     * a book was moved.
     */
    suspend fun migrateLegacy(): Long? = withContext(Dispatchers.IO) {
        val dir = File(context.filesDir, LEGACY_DIR)
        if (!dir.exists()) return@withContext null
        val source = File(dir, LEGACY_SOURCE)
        val prefs = context.getSharedPreferences(LEGACY_PREFS, Context.MODE_PRIVATE)
        val id = if (source.exists()) {
            val name = prefs.getString(LEGACY_KEY_BOOK_NAME, null) ?: source.name
            when (val result = import({ source.inputStream() }, name)) {
                is ImportResult.Added -> result.id
                is ImportResult.Existing -> result.id
                is ImportResult.Failed -> {
                    Log.w(TAG, "Could not move the stage 1 book: ${result.reason}", result.cause)
                    // Keep it for the next start when the failure may pass; a file that does not
                    // parse would fail on every start.
                    if (result.reason == ImportFailure.IO) return@withContext null
                    null
                }
            }
        } else null
        if (id != null) {
            val saved = Position.parse(prefs.getString(LEGACY_KEY_POSITION, null)) ?: Position.START
            try {
                val book = open(id)
                val position = book.clamp(saved)
                dao.updatePosition(id, position, book.progress(position))
            } catch (e: Exception) {
                Log.w(TAG, "Could not restore the stage 1 position", e)
            }
            dao.markOpened(id, clock())
        }
        dir.deleteRecursively()
        prefs.edit().remove(LEGACY_KEY_BOOK_NAME).remove(LEGACY_KEY_POSITION).apply()
        id
    }

    private suspend fun importLocked(input: () -> InputStream, displayName: String): ImportResult {
        val staging = File(booksDir, STAGING_DIR)
        // Left over when the process died during an import.
        staging.deleteRecursively()
        try {
            if (!staging.mkdirs()) return ImportResult.Failed(ImportFailure.IO, IOException("Could not create $staging"))
            val source = File(staging, SOURCE_FILE)
            val copied = try {
                copyHashing(input, source)
            } catch (e: Exception) {
                return ImportResult.Failed(ImportFailure.IO, e)
            }

            val existing = dao.findBySha256(copied.sha256)
            if (existing != null && sourceFile(existing.id).exists()) return ImportResult.Existing(existing.id)

            // A book zipped on its own is kept unzipped: it then opens like any other of its format.
            val unwrapped = File(staging, UNWRAPPED_FILE)
            val innerName = try {
                ZipUnwrap.unwrap(source, unwrapped)
            } catch (e: BookParseException) {
                return ImportResult.Failed(ImportFailure.BROKEN, e)
            }
            if (innerName != null && (!source.delete() || !unwrapped.renameTo(source))) {
                return ImportResult.Failed(ImportFailure.IO, IOException("Could not unzip $displayName"))
            }
            val name = innerName ?: displayName

            if (FixedBooks.detect(source) != null) return importFixed(source, name, copied, existing, staging)

            val book = try {
                withinLimits { BookParser.parse(source, name) }
            } catch (e: UnsupportedFormatException) {
                return ImportResult.Failed(ImportFailure.UNSUPPORTED, e)
            } catch (e: Exception) {
                return ImportResult.Failed(ImportFailure.BROKEN, e)
            }
            if (!book.hasContent()) return ImportResult.Failed(ImportFailure.BROKEN, BookParseException("Nothing to read"))

            return try {
                BookStore.write(book, File(staging, MODEL_FILE))
                saveCover(book, staging)
                if (existing != null) {
                    // A row restored from backup without its files: bring the files back, keep the position.
                    place(staging, existing.id)
                    dao.touch(existing.id)
                    ImportResult.Existing(existing.id)
                } else {
                    val row = BookEntity(
                        title = book.meta.title,
                        authors = book.meta.authors,
                        language = book.meta.language,
                        format = detectFormat(source, name),
                        fileName = name,
                        fileSize = source.length(),
                        sha256 = copied.sha256,
                        addedAt = clock(),
                        lastOpenedAt = null,
                        position = Position.START,
                        progress = null,
                    )
                    ImportResult.Added(insert(row, staging))
                }
            } catch (e: IOException) {
                ImportResult.Failed(ImportFailure.IO, e)
            } catch (e: SQLException) {
                ImportResult.Failed(ImportFailure.IO, e)
            }
        } finally {
            staging.deleteRecursively()
        }
    }

    /** A PDF: opened once to check it and read its title and cover; no model is kept. */
    private suspend fun importFixed(source: File, name: String, copied: Copied, existing: BookEntity?, staging: File): ImportResult {
        val book = try {
            openFixed(source, name)
        } catch (e: Exception) {
            return ImportResult.Failed(ImportFailure.BROKEN, e)
        }
        return try {
            saveCover(book, staging)
            if (existing != null) {
                place(staging, existing.id)
                dao.touch(existing.id)
                ImportResult.Existing(existing.id)
            } else {
                val row = BookEntity(
                    title = book.meta.title,
                    authors = book.meta.authors,
                    language = null,
                    format = if (FixedBooks.detect(source) == FixedFormat.DJVU) BookFormat.DJVU else BookFormat.PDF,
                    fileName = name,
                    fileSize = source.length(),
                    sha256 = copied.sha256,
                    addedAt = clock(),
                    lastOpenedAt = null,
                    position = Position.START,
                    progress = null,
                )
                ImportResult.Added(insert(row, staging))
            }
        } catch (e: IOException) {
            ImportResult.Failed(ImportFailure.IO, e)
        } catch (e: SQLException) {
            ImportResult.Failed(ImportFailure.IO, e)
        } finally {
            book.fixed?.close()
        }
    }

    /**
     * Inserts the row and moves the files under its id in one transaction: if the move fails, the
     * row is rolled back; if the commit fails, the moved files are removed.
     */
    private suspend fun insert(row: BookEntity, staging: File): Long {
        var id = 0L
        try {
            db.withTransaction {
                id = dao.insert(row)
                place(staging, id)
            }
        } catch (e: Exception) {
            if (id != 0L) bookDir(id).deleteRecursively()
            throw e
        }
        return id
    }

    /** Replaces the book directory with [staging]; a rename, so the book never has half its files. */
    private fun place(staging: File, id: Long) {
        val target = bookDir(id)
        // Files of a book whose row never committed: SQLite then hands out the same id again.
        target.deleteRecursively()
        if (!staging.renameTo(target)) throw IOException("Could not move the book into $target")
    }

    private fun copyHashing(input: () -> InputStream, target: File): Copied {
        val digest = MessageDigest.getInstance("SHA-256")
        var size = 0L
        input().use { stream ->
            FileOutputStream(target).use { out ->
                val buffer = ByteArray(BUFFER)
                while (true) {
                    val read = stream.read(buffer)
                    if (read < 0) break
                    digest.update(buffer, 0, read)
                    out.write(buffer, 0, read)
                    size += read
                }
                // The rename that follows is atomic, but without this the renamed file could be empty after a power cut.
                out.fd.sync()
            }
        }
        return Copied(digest.digest().joinToString("") { "%02x".format(it) }, size)
    }

    private fun BookEntity.toLibraryBook() = LibraryBook(
        id = id,
        title = title,
        authors = authors,
        language = language,
        format = format,
        fileName = fileName,
        fileSize = fileSize,
        addedAt = addedAt,
        lastOpenedAt = lastOpenedAt,
        position = position,
        progress = progress,
        isAvailable = sourceFile(id).exists(),
        cover = Covers.file(bookDir(id)).takeIf { it.exists() },
    )

    private fun bookDir(id: Long) = File(booksDir, id.toString())
    private fun sourceFile(id: Long) = File(bookDir(id), SOURCE_FILE)
    private fun modelFile(id: Long) = File(bookDir(id), MODEL_FILE)

    private class Copied(val sha256: String, val size: Long)
    private class PendingPosition(val position: Position, val progress: Float)

    companion object {
        /** Keeps the requirement of saving the position within a second of a page turn. */
        const val POSITION_DELAY_MILLIS = 500L

        /** Under `filesDir`; excluded from backup. */
        const val BOOKS_DIR = "books"

        private const val STAGING_DIR = ".incoming"
        private const val SOURCE_FILE = "source"
        private const val MODEL_FILE = "model"
        private const val UNWRAPPED_FILE = "unwrapped"

        private const val LEGACY_DIR = "book"
        private const val LEGACY_SOURCE = "current"
        private const val LEGACY_PREFS = "reader"
        private const val LEGACY_KEY_BOOK_NAME = "book_name"
        private const val LEGACY_KEY_POSITION = "position"

        private const val BUFFER = 64 * 1024
        private const val TAG = "Library"

        @SuppressLint("StaticFieldLeak") // Holds the application context only.
        @Volatile
        private var instance: Library? = null

        fun get(context: Context): Library = instance ?: synchronized(this) {
            instance ?: context.applicationContext.let { Library(it, LibraryDatabase.open(it)) }.also { instance = it }
        }
    }
}

/**
 * A book that is huge, or nested deep enough to overflow the parser's recursion, fails like a
 * broken one instead of taking the app down. The parse's allocations are garbage once it unwinds,
 * so the memory comes back.
 */
internal inline fun <T> withinLimits(parse: () -> T): T = try {
    parse()
} catch (e: OutOfMemoryError) {
    throw BookParseException("Too large to read", e)
} catch (e: StackOverflowError) {
    throw BookParseException("Nested too deeply to read", e)
}

/**
 * Something to show: text that is not blank, or a picture. An empty, BOM-only or whitespace-only
 * file parses into a book without either.
 */
internal fun Book.hasContent(): Boolean = chapters.any { chapter ->
    chapter.blocks.any { block ->
        when (block) {
            is Block.Paragraph -> block.text.isNotBlank()
            is Block.Heading -> block.text.isNotBlank()
            is Block.Image, Block.FixedPage -> true
            Block.Separator -> false
        }
    }
}

/** The format [BookParser] recognised, as the library stores it: FB2.ZIP is listed as FB2. */
internal fun detectFormat(file: File, fileName: String): BookFormat = when (FixedBooks.detect(file)) {
    FixedFormat.PDF -> BookFormat.PDF
    FixedFormat.DJVU -> BookFormat.DJVU
    null -> textFormat(file, fileName)
}

private fun textFormat(file: File, fileName: String): BookFormat = when (BookParser.detect(file, fileName)) {
    SourceFormat.EPUB -> BookFormat.EPUB
    SourceFormat.FB2, SourceFormat.FB2_ZIP -> BookFormat.FB2
    SourceFormat.TXT -> BookFormat.TXT
    SourceFormat.HTML -> BookFormat.HTML
    SourceFormat.DOCX -> BookFormat.DOCX
    SourceFormat.RTF -> BookFormat.RTF
    SourceFormat.MOBI -> BookFormat.MOBI
    SourceFormat.ODT -> BookFormat.ODT
    SourceFormat.MARKDOWN -> BookFormat.MARKDOWN
    SourceFormat.DOC -> BookFormat.DOC
}
