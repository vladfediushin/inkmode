package app.inkmode.formats

import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.InputStream

/**
 * Size limits for untrusted input. A few hundred kilobytes of zip can inflate to gigabytes, and an
 * [OutOfMemoryError] escapes every handler that catches exceptions, so nothing is read without a bound.
 */
internal object Limits {
    /** One XHTML or XML document of an EPUB. */
    const val DOCUMENT_BYTES = 16L * 1024 * 1024

    /** One image, as stored in the book. */
    const val IMAGE_BYTES = 30L * 1024 * 1024

    /** Everything one parse inflates or reads, so many documents just under the limit fail too. */
    const val TOTAL_BYTES = 200L * 1024 * 1024

    const val TXT_BYTES = 50L * 1024 * 1024

    private const val MB = 1024 * 1024

    fun tooLarge(what: String, limit: Long) = BookParseException("$what is larger than ${limit / MB} MB")
}

/** What is left of [Limits.TOTAL_BYTES] for one parse. */
internal class ReadBudget(private var left: Long = Limits.TOTAL_BYTES) {
    fun spend(bytes: Long) {
        left -= bytes
        if (left < 0) throw Limits.tooLarge("The book", Limits.TOTAL_BYTES)
    }
}

/**
 * Reads the whole stream, but throws [BookParseException] instead of reading more than [limit] bytes.
 * [expected] is the declared size, if any: used to size the buffer, never trusted as a bound.
 */
internal fun InputStream.readBounded(limit: Long, what: String, expected: Long = -1): ByteArray {
    if (expected > limit) throw Limits.tooLarge(what, limit)
    val out = ByteArrayOutputStream(64 * 1024)
    if (expected >= 0) {
        val bytes = readUpTo(expected.toInt())
        val next = read()
        if (next < 0) return bytes
        // More than declared: go on reading, still within the limit.
        out.write(bytes)
        out.write(next)
    }
    val buffer = ByteArray(64 * 1024)
    var total = out.size().toLong()
    while (true) {
        if (total > limit) throw Limits.tooLarge(what, limit)
        val count = read(buffer)
        if (count < 0) break
        total += count
        if (total > limit) throw Limits.tooLarge(what, limit)
        out.write(buffer, 0, count)
    }
    return out.toByteArray()
}

/** Fails with [BookParseException] once more than [limit] bytes are read, whoever does the reading. */
internal class LimitedInputStream(input: InputStream, private val limit: Long, private val what: String) : FilterInputStream(input) {
    private var count = 0L

    override fun read(): Int = super.read().also { if (it >= 0) count(1) }

    override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) count(it.toLong()) }

    override fun skip(n: Long): Long = super.skip(n).also { count(it) }

    private fun count(bytes: Long) {
        count += bytes
        if (count > limit) throw Limits.tooLarge(what, limit)
    }
}
