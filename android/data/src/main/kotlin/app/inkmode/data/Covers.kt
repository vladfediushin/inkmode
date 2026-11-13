package app.inkmode.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import app.inkmode.model.Book
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * Covers kept next to each book as a small JPEG, so the library never opens a book to show one:
 * `cover.jpg`, or an empty `cover.none` when the book has no cover or it cannot be read.
 */
internal object Covers {

    private const val COVER_FILE = "cover.jpg"
    private const val NONE_FILE = "cover.none"

    /** Height the cover is stored at: sharp at the size of the current book's cover on a dense screen. */
    private const val HEIGHT = 480
    private const val QUALITY = 85

    fun file(dir: File) = File(dir, COVER_FILE)

    /** Whether [save] already ran for the book in [dir], with or without a cover found. */
    fun isKnown(dir: File) = file(dir).exists() || File(dir, NONE_FILE).exists()

    /** Writes the cover of [book] into [dir], or the mark that it has none. Never throws for a bad image. */
    fun save(book: Book, dir: File) {
        val bitmap = try {
            book.meta.cover?.let { book.resources.open(it) }?.let(::decodeScaled)
        } catch (e: Exception) {
            null
        } catch (e: OutOfMemoryError) {
            null
        }
        if (bitmap == null) {
            File(dir, NONE_FILE).createNewFile()
            return
        }
        val target = file(dir)
        val temp = File(dir, "$COVER_FILE.tmp")
        try {
            FileOutputStream(temp).use { bitmap.compress(Bitmap.CompressFormat.JPEG, QUALITY, it) }
            if (!temp.renameTo(target)) throw IOException("Could not save $target")
        } finally {
            temp.delete()
            bitmap.recycle()
        }
    }

    /** Decoded at about [HEIGHT] pixels high: a large cover is subsampled while decoding, then scaled. */
    private fun decodeScaled(bytes: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outHeight / (sample * 2) >= HEIGHT) sample *= 2
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        if (decoded.height <= HEIGHT) return decoded
        val width = (decoded.width.toLong() * HEIGHT / decoded.height).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(decoded, width, HEIGHT, true).also { if (it !== decoded) decoded.recycle() }
    }
}
