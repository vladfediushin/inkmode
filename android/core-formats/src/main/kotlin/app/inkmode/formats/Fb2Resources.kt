package app.inkmode.formats

import app.inkmode.model.ResourceProvider
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.util.Base64

/**
 * Images of an FB2 book. They are base64 text in `binary` elements, often most of the file, so they are
 * neither kept in memory nor decoded at import: the first [open] scans the document for where each binary
 * lies, and every [open] reads and decodes just the one it needs.
 *
 * A zipped document can only be inflated from its start, which would make every image cost a read of
 * the book up to it. So the first [open] extracts the document once to [Fb2Parser.documentCache] next to
 * the book and later reads seek in that file. If it cannot be written, images are inflated as before.
 */
internal class Fb2Resources(private val file: File) : ResourceProvider {

    /** [binaries]: id → byte range of its base64 text in [document], or in the inflated zip entry if that is null. */
    private class Index(val document: File?, val binaries: Map<String, LongRange>)

    private val index: Index by lazy {
        try {
            val document = if (Fb2Parser.isZip(file)) extractedDocument() else file
            val binaries = (document?.let { LimitedInputStream(it.inputStream(), Limits.TOTAL_BYTES, "The FB2 document") }
                ?: Fb2Parser.openDocument(file)).use { findBinaries(it) }
            Index(document, binaries)
        } catch (e: Exception) {
            Index(null, emptyMap())
        }
    }

    override fun open(path: String): ByteArray? {
        val index = index
        val range = index.binaries[path] ?: return null
        val length = range.last - range.first + 1
        if (length > MAX_BASE64_BYTES) return null
        return try {
            val base64 = if (index.document != null) {
                RandomAccessFile(index.document, "r").use { ByteArray(length.toInt()).also { bytes -> it.seek(range.first); it.readFully(bytes) } }
            } else {
                Fb2Parser.openDocument(file).use { input ->
                    input.skipFully(range.first)
                    input.readUpTo(length.toInt())
                }
            }
            Base64.getMimeDecoder().decode(withoutNuls(base64)).takeIf { it.size <= Limits.IMAGE_BYTES }
        } catch (e: Exception) {
            null
        } catch (e: OutOfMemoryError) {
            null
        }
    }

    /** The zipped document extracted next to the book, reused while it is newer than the book; null if it cannot be written. */
    private fun extractedDocument(): File? {
        val cache = Fb2Parser.documentCache(file)
        if (cache.isFile && cache.lastModified() >= file.lastModified()) return cache
        val temp = try {
            File.createTempFile(cache.name, ".tmp", cache.absoluteFile.parentFile)
        } catch (e: Exception) {
            return null
        }
        try {
            Fb2Parser.openDocument(file).use { input -> temp.outputStream().use { input.copyTo(it, BUFFER) } }
            if (temp.renameTo(cache)) return cache
        } catch (e: Exception) {
            // Out of space or a broken archive: images are inflated from the archive instead, if at all.
        }
        temp.delete()
        return null
    }

    companion object {
        private const val BUFFER = 64 * 1024
        private const val MAX_TAG = 1024

        /** Base64 is 4/3 of the image, plus line breaks, and twice that in UTF-16. */
        private const val MAX_BASE64_BYTES = Limits.IMAGE_BYTES * 3
        private val BINARY_ID = Regex("\\sid\\s*=\\s*[\"']([^\"']+)[\"']")

        /**
         * Where the base64 text of each `<binary id="…">` lies, found in the raw bytes without decoding:
         * tags and base64 are ASCII in every encoding FB2 files use, and NUL bytes are skipped for UTF-16.
         */
        internal fun findBinaries(input: InputStream): Map<String, LongRange> {
            val result = HashMap<String, LongRange>()
            val buffer = ByteArray(64 * 1024)
            val tag = StringBuilder()
            var inTag = false
            var binary: String? = null
            var start = 0L
            var position = 0L
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                for (i in 0 until count) {
                    val b = buffer[i].toInt() and 0xFF
                    when {
                        b == 0 -> Unit
                        b == '<'.code -> {
                            binary?.let { result.putIfAbsent(it, start until position + i) }
                            binary = null
                            inTag = true
                            tag.setLength(0)
                        }
                        !inTag -> Unit
                        b == '>'.code -> {
                            inTag = false
                            binary = binaryId(tag)
                            start = position + i + 1
                        }
                        tag.length < MAX_TAG -> tag.append(b.toChar())
                    }
                }
                position += count
            }
            return result
        }

        private fun binaryId(tag: CharSequence): String? {
            val name = tag.takeWhile { !it.isWhitespace() && it != '/' }.toString()
            if (!name.substringAfter(':').equals("binary", ignoreCase = true)) return null
            return BINARY_ID.find(tag)?.groupValues?.get(1)
        }

        /** The decoder skips other junk, but not NULs of UTF-16 between the two padding characters. */
        private fun withoutNuls(bytes: ByteArray): ByteArray {
            if (!bytes.contains(0)) return bytes
            var count = 0
            for (i in bytes.indices) if (bytes[i] != 0.toByte()) bytes[count++] = bytes[i]
            return bytes.copyOf(count)
        }
    }
}

/** Reads up to [limit] bytes, fewer only at the end of the stream. */
internal fun InputStream.readUpTo(limit: Int): ByteArray {
    val bytes = ByteArray(limit)
    var count = 0
    while (count < limit) {
        val read = read(bytes, count, limit - count)
        if (read < 0) break
        count += read
    }
    return if (count == limit) bytes else bytes.copyOf(count)
}

internal fun InputStream.skipFully(count: Long) {
    var left = count
    while (left > 0) {
        val skipped = skip(left)
        if (skipped > 0) {
            left -= skipped
        } else {
            if (read() < 0) throw EOFException()
            left--
        }
    }
}
