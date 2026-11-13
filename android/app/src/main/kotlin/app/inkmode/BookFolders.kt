package app.inkmode

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log

/** A folder the reader connected; its books join the library by themselves. */
data class BookFolder(val uri: Uri, val name: String)

/** A file in a connected folder not imported yet. [key] tells it from its later versions. */
class FolderFile(val uri: Uri, val name: String, val size: Long?, val key: String)

/**
 * Folders connected through the system picker (a document tree, kept with a persistable grant).
 * New book files in them are found by a scan; files already handled are remembered by name, size
 * and date, so a scan of an unchanged folder imports nothing and costs one listing per folder.
 */
class BookFolders(private val context: Context) {

    // Lazy: the file is read on first use, off the main thread.
    private val prefs by lazy { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }

    fun folders(): List<BookFolder> = trees().map { BookFolder(it, nameOf(it)) }.sortedBy { it.name.lowercase() }

    fun add(tree: Uri) {
        context.contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        prefs.edit().putStringSet(KEY_TREES, trees().map(Uri::toString).toSet() + tree.toString()).apply()
    }

    /** Disconnects [tree]; books already imported from it stay in the library. */
    fun remove(tree: Uri) {
        try {
            context.contentResolver.releasePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (e: SecurityException) {
            Log.w(TAG, "The grant for $tree was already gone", e)
        }
        val prefix = "$tree|"
        prefs.edit()
            .putStringSet(KEY_TREES, trees().map(Uri::toString).toSet() - tree.toString())
            .putStringSet(KEY_SEEN, seen().filterNot { it.startsWith(prefix) }.toSet())
            .apply()
    }

    /** Book files in the connected folders that no scan has handled yet. Blocking; call off the main thread. */
    fun newFiles(): List<FolderFile> {
        val seen = seen()
        val found = mutableListOf<FolderFile>()
        for (tree in trees()) {
            try {
                val root = DocumentsContract.getTreeDocumentId(tree)
                walk(tree, root, 0, seen, found)
            } catch (e: Exception) {
                // A folder deleted or its grant revoked: it simply has nothing new.
                Log.w(TAG, "Could not list $tree", e)
            }
        }
        return found
    }

    fun markSeen(files: List<FolderFile>) {
        if (files.isEmpty()) return
        prefs.edit().putStringSet(KEY_SEEN, seen() + files.map { it.key }).apply()
    }

    private fun walk(tree: Uri, parent: String, depth: Int, seen: Set<String>, found: MutableList<FolderFile>) {
        if (depth > MAX_DEPTH || found.size >= MAX_FILES) return
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parent)
        val columns = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )
        val folders = mutableListOf<String>()
        context.contentResolver.query(children, columns, null, null, null)?.use { cursor ->
            while (cursor.moveToNext() && found.size < MAX_FILES) {
                val id = cursor.getString(0) ?: continue
                val name = cursor.getString(1) ?: continue
                if (name.startsWith('.')) continue
                if (cursor.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR) {
                    folders += id
                    continue
                }
                if (!isBookName(name)) continue
                val size = if (cursor.isNull(3)) null else cursor.getLong(3)
                val modified = if (cursor.isNull(4)) 0L else cursor.getLong(4)
                val key = "$tree|$id|$size|$modified"
                if (key !in seen) found += FolderFile(DocumentsContract.buildDocumentUriUsingTree(tree, id), name, size, key)
            }
        }
        for (folder in folders) walk(tree, folder, depth + 1, seen, found)
    }

    private fun nameOf(tree: Uri): String = try {
        val root = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        context.contentResolver.query(root, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    } catch (e: Exception) {
        null
    } ?: tree.lastPathSegment?.substringAfterLast(':')?.ifEmpty { null } ?: tree.toString()

    private fun trees(): List<Uri> {
        // Only folders whose grant survived: the user may have revoked it, or reinstalled the app.
        val granted = context.contentResolver.persistedUriPermissions.filter { it.isReadPermission }.map { it.uri.toString() }.toSet()
        return prefs.getStringSet(KEY_TREES, emptySet()).orEmpty().filter { it in granted }.map(Uri::parse)
    }

    private fun seen(): Set<String> = prefs.getStringSet(KEY_SEEN, emptySet()).orEmpty()

    companion object {
        private const val PREFS = "folders"
        private const val KEY_TREES = "trees"
        private const val KEY_SEEN = "seen"
        private const val TAG = "BookFolders"
        private const val MAX_DEPTH = 6
        private const val MAX_FILES = 2000
        private val BOOK_EXTENSIONS = setOf(
            "epub", "fb2", "zip", "mobi", "azw", "azw3", "prc", "docx", "odt", "rtf", "html", "htm", "txt", "md", "doc", "pdf", "djvu", "djv",
        )

        /** Book files by extension; the content is checked on import anyway. */
        fun isBookName(name: String): Boolean = name.substringAfterLast('.', "").lowercase() in BOOK_EXTENSIONS
    }
}
