package app.inkmode.data

import app.inkmode.model.Position
import java.io.File

enum class BookFormat { EPUB, FB2, TXT, HTML, DOCX, RTF, MOBI, ODT, MARKDOWN, DOC, PDF, DJVU }

/** A book as the library screen and the book card see it. Times are epoch milliseconds. */
data class LibraryBook(
    val id: Long,
    val title: String,
    val authors: List<String>,
    val language: String?,
    val format: BookFormat,
    /** Name of the imported file, as the picker or the sending app gave it. */
    val fileName: String,
    val fileSize: Long,
    val addedAt: Long,
    val lastOpenedAt: Long?,
    val position: Position,
    /** Share read, from 0 to 1; null until the book is opened, so the list shows no percent for it. */
    val progress: Float?,
    /**
     * False when the row outlived the book files: Auto Backup restores positions but not books.
     * Importing the same file again brings the book back with its position.
     */
    val isAvailable: Boolean,
    /** The small cover, when it is already made; [Library.cover] makes a missing one. */
    val cover: File? = null,
)

/** A place the reader marked; [snippet] is the first words there. */
data class Bookmark(val id: Long, val position: Position, val snippet: String, val createdAt: Long)

sealed interface ImportResult {
    data class Added(val id: Long) : ImportResult

    /** The same content is already in the library; the caller opens that book instead. */
    data class Existing(val id: Long) : ImportResult

    data class Failed(val reason: ImportFailure, val cause: Throwable? = null) : ImportResult
}

enum class ImportFailure {
    /** Readable, but not a format the reader supports. */
    UNSUPPORTED,

    /** Claims a supported format but cannot be parsed, or has nothing to read (an empty file). */
    BROKEN,

    /** The file could not be read or stored; trying again may help. */
    IO,
}
