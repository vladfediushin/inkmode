package app.inkmode.layout

import android.text.Spanned
import kotlin.math.hypot

/** Marks a footnote marker in laid-out text with the key of its note; draws nothing. */
class NoteMark(val ref: String)

/**
 * The note whose marker is nearest to ([x], [y]), in pixels from the top-left of the text area,
 * within [reach]: markers are a few small raised characters, too small to hit exactly.
 */
fun Page.noteAt(x: Float, y: Float, reach: Float): String? {
    var best: String? = null
    var bestDistance = reach
    for (slice in slices) {
        val layout = (slice.layout as? TextBlockLayout)?.layout ?: continue
        val text = layout.text as? Spanned ?: continue
        val firstTop = layout.getLineTop(slice.firstLine)
        for (mark in text.getSpans(0, text.length, NoteMark::class.java)) {
            val start = text.getSpanStart(mark)
            val line = layout.getLineForOffset(start)
            if (line < slice.firstLine || line >= slice.lastLine) continue
            val left = layout.getPrimaryHorizontal(start)
            val end = minOf(text.getSpanEnd(mark), layout.getLineEnd(line))
            val right = if (end > start) layout.getPrimaryHorizontal(end).takeIf { it > left } ?: layout.getLineRight(line) else left
            val top = slice.y + layout.getLineTop(line) - firstTop
            val bottom = slice.y + layout.getLineBottom(line) - firstTop
            val dx = maxOf(left - x, 0f, x - right)
            val dy = maxOf(top - y, 0f, y - bottom)
            val distance = hypot(dx, dy)
            if (distance < bestDistance) {
                bestDistance = distance
                best = mark.ref
            }
        }
    }
    return best
}
