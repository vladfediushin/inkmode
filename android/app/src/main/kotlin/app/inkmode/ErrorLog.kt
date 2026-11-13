package app.inkmode

import android.content.Context
import android.os.Build
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * The local error journal: crashes and failed imports or openings, with stack traces. Nothing
 * leaves the device unless the user shares the file from Settings. Two files of at most
 * [FILE_LIMIT] each, the older one dropped when the newer fills up, so the journal stays under
 * 256 KB. Kept in `noBackupFilesDir`: it is not worth a backup.
 */
class ErrorLog(context: Context) {

    private val dir = File(context.noBackupFilesDir, "log")
    private val current = File(dir, "errors.log")
    private val previous = File(dir, "errors.1.log")
    private val shareDir = File(context.cacheDir, SHARE_DIR)
    private val versionLine = "${BuildConfig.APPLICATION_ID} ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"

    private val writer = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "error-log").apply { isDaemon = true } }

    /** Records [message] and [error] in the background. */
    fun log(message: String, error: Throwable? = null) {
        val entry = entry(message, error, Thread.currentThread().name)
        Log.w(TAG, entry)
        writer.execute { append(entry) }
    }

    /**
     * Writes uncaught exceptions to the journal, then hands them to the previous handler, which
     * shows the system crash dialog and kills the process as usual.
     */
    fun catchCrashes() {
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                // Synchronously: the process is about to die.
                append(entry("Crash", error, thread.name))
            } catch (_: Throwable) {
                // Nothing more can be done; the crash itself matters more.
            }
            previousHandler?.uncaughtException(thread, error)
        }
    }

    /**
     * The whole journal in one file under the cache, for sharing, with the device in the header.
     * Null when there is nothing in it. Blocking; call off the main thread.
     */
    fun exportForSharing(): File? {
        val parts = synchronized(this) { listOf(previous, current).filter { it.exists() }.map { it.readText() } }
        if (parts.all { it.isBlank() }) return null
        shareDir.mkdirs()
        val target = File(shareDir, SHARE_FILE)
        target.writeText(buildString {
            appendLine(versionLine)
            appendLine("Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), ${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine()
            parts.forEach(::append)
        })
        return target
    }

    @Synchronized
    private fun append(entry: String) {
        dir.mkdirs()
        val bytes = entry.toByteArray()
        if (current.length() + bytes.size > FILE_LIMIT) {
            previous.delete()
            current.renameTo(previous)
        }
        FileOutputStream(current, true).use { it.write(bytes) }
    }

    private fun entry(message: String, error: Throwable?, thread: String): String {
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS Z", Locale.US).format(Date())
        val trace = error?.let { StringWriter().also { out -> it.printStackTrace(PrintWriter(out)) }.toString() }.orEmpty()
        val text = redact("--- $time [$thread] $versionLine\n$message\n$trace\n")
        return if (text.length <= ENTRY_LIMIT) text else text.take(ENTRY_LIMIT) + "\n…\n"
    }

    companion object {
        private val URI = Regex("""\b(content|file)://\S+""")
        private val PATH = Regex("""(?<![\w.])/(data|storage|sdcard|mnt|system|proc)/\S*""")

        /**
         * Where a file name in a message ends on the left. Not the apostrophe ("Tom's Book.epub") nor
         * the comma ("War and Peace, vol 1.fb2"): names have them.
         */
        private const val SEPARATORS = """\n\t/\\:"«»“”„<>()\[\]{}|="""

        /**
         * A book file name, spaces and all: everything back to the nearest separator (a quote, colon,
         * slash, bracket, the start of the line or the name before it) ending in a book extension. It
         * may take some words of the message with it ("failed for My Book.epub"); a name half left in
         * would say more. Not `zip` in a class name (`java.util.zip.ZipException`): the extension
         * must end the word.
         */
        private val BOOK_FILE = Regex(
            """(^|\G|[$SEPARATORS])([ \t,;]*)[^$SEPARATORS]*?\.(epub|fb2|zip|txt)(?![\p{L}\p{N}_]|\.[\p{L}\p{N}_])""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE),
        )

        /**
         * Takes out what would say what the user reads or where: URIs, file paths and book file
         * names in exception messages. Class names and stack frames stay; they are what a report needs.
         */
        internal fun redact(text: String): String = text
            .replace(URI, "<uri>")
            .replace(PATH, "<path>")
            .replace(BOOK_FILE, "$1$2<file>.$3")

        /** Under `cacheDir`; the FileProvider exposes only this directory. */
        const val SHARE_DIR = "shared"
        private const val SHARE_FILE = "error-log.txt"
        private const val FILE_LIMIT = 128 * 1024
        private const val ENTRY_LIMIT = 24 * 1024
        private const val TAG = "ErrorLog"
    }
}
