package app.inkmode.layout

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.Rect
import android.text.TextPaint
import android.util.LruCache
import app.inkmode.model.ResourceProvider
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

/**
 * Draws a page. Lines come from the paginator; this only places them. Images are decoded at exactly
 * their on-screen size, so each costs at most a page of pixels and several fit in the cache.
 *
 * [draw] runs on the UI thread and never reads or decodes: reading an image means opening the book file.
 * [prefetch] decodes a page's images ahead of time, off the UI thread. An image [draw] finds not cached
 * yet is shown as a faint placeholder and decoded on the renderer's own background thread, after which
 * [onImageReady] asks for a redraw. [close] stops that thread. All methods are safe to call from any thread.
 */
class PageRenderer(
    private val resources: ResourceProvider,
    private val paints: List<TextPaint>,
) {
    /**
     * Called after an image that [draw] had to skip is decoded, on the renderer's decode thread, not the UI
     * thread: invalidate the view from it with `postInvalidate`.
     */
    @Volatile
    var onImageReady: (() -> Unit)? = null

    /** LruCache is synchronized, so [prefetch], the decode thread and [draw] share it. */
    private val bitmaps = object : LruCache<String, Bitmap>(IMAGE_CACHE_BYTES) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }

    /** Images that could not be read or decoded: trying again on every draw would only repeat the failure. */
    private val failed: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Images queued for the decode thread, so frames drawn while one decodes do not queue it again. */
    private val queued: MutableSet<String> = ConcurrentHashMap.newKeySet()

    private val lock = Any()
    private var executor: ExecutorService? = null

    @Volatile
    private var closed = false

    // Used by draw only, which runs on one thread at a time.
    private val imagePaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val placeholderPaint = Paint()
    private val dest = Rect()

    fun draw(canvas: Canvas, page: Page, left: Float, top: Float, textColor: Int) {
        for (paint in paints) paint.color = textColor
        for (slice in page.slices) {
            when (val layout = slice.layout) {
                is TextBlockLayout -> {
                    val firstTop = layout.lineTop(slice.firstLine)
                    // The clip only keeps lines of other pages out. At the edges of a block there are no
                    // such lines, so it opens up there: a subscript on a block's last line (H₂O) or a
                    // superscript on its first reaches past the line box, which keeps an even height.
                    val overhang = layout.layout.paint.textSize * SHIFT_OVERHANG
                    val clipTop = firstTop - if (slice.firstLine == 0) overhang else 0f
                    val lastBottom = layout.lineBottom(slice.lastLine - 1).toFloat()
                    val clipBottom = lastBottom + if (slice.lastLine == layout.lineCount) overhang else 0f
                    canvas.save()
                    canvas.translate(left, top + slice.y - firstTop)
                    canvas.clipRect(-left, clipTop, canvas.width.toFloat(), clipBottom)
                    layout.layout.draw(canvas)
                    canvas.restore()
                }
                is ImageBlockLayout -> {
                    if (layout.width == 0) continue
                    val key = key(layout)
                    if (key in failed) continue
                    val x = (left + layout.left).toInt()
                    val y = (top + slice.y).toInt()
                    dest.set(x, y, x + layout.width, y + layout.height)
                    val bitmap = bitmaps.get(key)
                    if (bitmap != null) {
                        canvas.drawBitmap(bitmap, null, dest, imagePaint)
                    } else {
                        placeholderPaint.color = (textColor and 0x00FFFFFF) or (PLACEHOLDER_ALPHA shl 24)
                        canvas.drawRect(dest, placeholderPaint)
                        decodeLater(layout, key)
                    }
                }
            }
        }
    }

    /** Decodes this page's images now, on the calling thread; call it off the UI thread before the page is shown. */
    fun prefetch(page: Page) {
        for (slice in page.slices) (slice.layout as? ImageBlockLayout)?.takeIf { it.width > 0 }?.let { bitmap(it, key(it)) }
    }

    /** Stops the decode thread; images not cached by then are no longer decoded for [draw]. Safe to call twice. */
    fun close() {
        synchronized(lock) {
            closed = true
            executor?.shutdownNow()
            executor = null
        }
    }

    private fun decodeLater(layout: ImageBlockLayout, key: String) {
        if (!queued.add(key)) return
        val task = Runnable {
            val ready = try {
                bitmap(layout, key) != null
            } finally {
                queued.remove(key)
            }
            if (ready && !closed) onImageReady?.invoke()
        }
        val accepted = synchronized(lock) {
            !closed && try {
                decodeThread().execute(task)
                true
            } catch (e: RejectedExecutionException) {
                false
            }
        }
        if (!accepted) queued.remove(key)
    }

    private fun decodeThread(): ExecutorService = executor ?: Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "PageRenderer images").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY - 1
        }
    }.also { executor = it }

    private fun key(layout: ImageBlockLayout) = "${layout.resource}@${layout.width}x${layout.height}"

    private fun bitmap(layout: ImageBlockLayout, key: String): Bitmap? {
        bitmaps.get(key)?.let { return it }
        if (key in failed) return null
        val bitmap = resources.open(layout.resource)?.let { decode(it, layout.width, layout.height) }
        if (bitmap == null) {
            failed += key
            return null
        }
        // Starts the upload to the GPU here rather than in the first frame that draws it.
        bitmap.prepareToDraw()
        bitmaps.put(key, bitmap)
        return bitmap
    }

    private fun decode(bytes: ByteArray, width: Int, height: Int): Bitmap? = try {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, _, _ ->
            decoder.setTargetSize(width, height)
            // Pages are also drawn into software canvases (page-turn snapshots), which cannot draw hardware bitmaps.
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            // Show what there is of a truncated image, as BitmapFactory would.
            decoder.setOnPartialImageListener { true }
        }
    } catch (e: Exception) {
        null
    } catch (e: OutOfMemoryError) {
        null
    }

    private companion object {
        /** How far raised or lowered text may reach past its line, as a share of the text size. */
        const val SHIFT_OVERHANG = 0.5f
        const val IMAGE_CACHE_BYTES = 32 * 1024 * 1024

        /** About 8%: enough to show where the image will be, too faint to read as content. */
        const val PLACEHOLDER_ALPHA = 0x14
    }
}
