package app.inkmode.layout

import app.inkmode.model.ResourceProvider
import java.util.WeakHashMap

/** Pixel size of an image as stored; 0 × 0 when it is missing or cannot be read. */
internal data class ImageSize(val width: Int, val height: Int)

/**
 * Image sizes per book. Pagination needs only the size of an image, but has to read all its bytes
 * to learn it, and every settings change paginates again with a new measurer. So sizes are kept for
 * as long as the book's [ResourceProvider] is alive, and each image is read once for measuring.
 */
internal object ImageSizes {

    private val books = WeakHashMap<ResourceProvider, MutableMap<String, ImageSize>>()

    fun get(resources: ResourceProvider, path: String, decode: (ByteArray) -> ImageSize?): ImageSize {
        synchronized(books) { books[resources]?.get(path)?.let { return it } }
        val size = resources.open(path)?.let(decode) ?: MISSING
        synchronized(books) { books.getOrPut(resources) { HashMap() }[path] = size }
        return size
    }

    private val MISSING = ImageSize(0, 0)
}
