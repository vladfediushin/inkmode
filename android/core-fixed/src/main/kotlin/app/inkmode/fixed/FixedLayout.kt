package app.inkmode.fixed

import kotlin.math.min

/** A rectangle on a page, in points from the page's top-left corner. */
data class PageRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
}

/** How pages of a fixed-layout book follow each other on the screen. */
enum class FixedMode {
    /** Every page starts at the top of a screen; its last screen ends at its bottom. */
    PAGED,

    /** Pages are one strip; a turn moves it by the same step wherever page edges fall. */
    CONTINUOUS,

    /** The same strip, moved by the finger; only the menu zone answers taps. */
    SCROLL,
}

/**
 * The part [source] of [page] drawn at ([x], [y]) of the frame, [scale] pixels to a point. It
 * belongs to layout part [part]: the page, or a column of it.
 */
data class Piece(val page: Int, val source: PageRect, val x: Float, val y: Float, val scale: Float, val part: Int = page)

/** One screen: it starts [top] points down [part] and shows [pieces]. */
data class FixedScreen(val part: Int, val top: Float, val pieces: List<Piece>) {
    /** The page the screen starts on. */
    val page: Int get() = pieces.firstOrNull()?.page ?: part
}

/**
 * Cuts the parts of a fixed-layout book into screens of [width] × [height] pixels. A part is a
 * page, or a column of one; parts are fitted to the width; a turn moves by [step] of the screen
 * height, so the last lines of a screen are the first of the next one.
 *
 * Sizes are asked for only as the screens reach them: a long book opens without measuring
 * every page.
 *
 * @param content the part [i] to show, in points of its page; null for a part that is not there
 *     (the second column of a page that has one).
 * @param pageOf the page part [i] is on.
 * @param gap pixels between parts in [FixedMode.CONTINUOUS].
 */
class FixedLayout(
    private val count: Int,
    private val content: (Int) -> PageRect?,
    val width: Int,
    val height: Int,
    val mode: FixedMode,
    val gap: Float = 0f,
    private val step: Float = STEP,
    private val pageOf: (Int) -> Int = { it },
    /** Whether parts are columns: two to a page, the second missing where a page has one. */
    val columns: Boolean = false,
) {
    init {
        require(count > 0) { "No pages" }
        require(width > 0 && height > 0) { "Empty frame" }
    }

    private val stepPx = height * step

    private fun rect(part: Int): PageRect? = content(part)?.takeIf { it.width > 0f && it.height > 0f }

    /** The nearest part from [from] on in [direction] (+1 or -1) that is there, or null. */
    private fun present(from: Int, direction: Int): Int? {
        var i = from
        while (i in 0 until count) {
            if (rect(i) != null) return i
            i += direction
        }
        return null
    }

    private val firstPart: Int by lazy { present(0, 1) ?: 0 }
    private val lastPart: Int by lazy { present(count - 1, -1) ?: 0 }

    private fun box(part: Int): PageRect = rect(part) ?: PageRect(0f, 0f, 1f, 1f)

    fun scale(part: Int): Float = width / box(part).width

    /** The first screen of the book. */
    fun first(): FixedScreen = screen(firstPart, box(firstPart).top)

    /** The screen showing the place [y] points down [part] at its top, or the screen that holds it. */
    fun find(part: Int, y: Float): FixedScreen {
        val p = present(part.coerceIn(0, count - 1), 1) ?: present(part.coerceIn(0, count - 1), -1) ?: firstPart
        return when (mode) {
            FixedMode.PAGED -> {
                val tops = pagedTops(p)
                screen(p, tops.lastOrNull { it <= y + EPSILON } ?: tops.first())
            }
            FixedMode.CONTINUOUS, FixedMode.SCROLL -> {
                val c = box(p)
                val (np, nt) = clampToEnd(normalize(p, y.coerceIn(c.top, c.bottom)))
                screen(np, nt)
            }
        }
    }

    fun next(screen: FixedScreen): FixedScreen? = when (mode) {
        FixedMode.PAGED -> {
            val tops = pagedTops(screen.part)
            val i = tops.indexOfLast { it <= screen.top + EPSILON }
            if (i + 1 < tops.size) {
                screen(screen.part, tops[i + 1])
            } else {
                present(screen.part + 1, 1)?.let { screen(it, pagedTops(it).first()) }
            }
        }
        FixedMode.CONTINUOUS, FixedMode.SCROLL -> {
            val (p, t) = clampToEnd(advance(screen.part, screen.top, stepPx))
            if (isAfter(p, t, screen.part, screen.top)) screen(p, t) else null
        }
    }

    fun previous(screen: FixedScreen): FixedScreen? = when (mode) {
        FixedMode.PAGED -> {
            val tops = pagedTops(screen.part)
            val i = tops.indexOfLast { it <= screen.top + EPSILON }
            if (i > 0) {
                screen(screen.part, tops[i - 1])
            } else {
                present(screen.part - 1, -1)?.let { screen(it, pagedTops(it).last()) }
            }
        }
        FixedMode.CONTINUOUS, FixedMode.SCROLL -> {
            val (p, t) = retreat(screen.part, screen.top, stepPx)
            if (isAfter(screen.part, screen.top, p, t)) screen(p, t) else null
        }
    }

    /** What of part [part] is shown, in points of its page. */
    fun partRect(part: Int): PageRect = box(part)

    /**
     * The strip moved [px] pixels down (negative: up) from [screen], stopping at the start of the
     * book and at the screen whose bottom is its end. For [FixedMode.SCROLL] and CONTINUOUS.
     */
    fun scrollBy(screen: FixedScreen, px: Float): FixedScreen {
        val (p, t) = if (px >= 0f) clampToEnd(advance(screen.part, screen.top, px)) else retreat(screen.part, screen.top, -px)
        return screen(p, t)
    }

    /**
     * Where pages break on [screen]: the tops of the gaps between one page and the next, pixels
     * down the screen, each [gap] high. The gap between two columns of a page is no break.
     * A break that starts on the screen counts even when the next page is below its bottom.
     */
    fun breaks(screen: FixedScreen): List<Float> {
        if (mode == FixedMode.PAGED || gap <= 0f) return emptyList()
        return screen.pieces.mapNotNull { piece ->
            if (piece.source.bottom < box(piece.part).bottom - EPSILON) return@mapNotNull null
            val next = present(piece.part + 1, 1) ?: return@mapNotNull null
            if (pageOf(next) == pageOf(piece.part)) return@mapNotNull null
            val y = piece.y + piece.source.height * piece.scale
            y.takeIf { it < height }
        }
    }

    /** Whether [screen] shows the end of the book at its bottom: the strip goes no further. */
    fun isAtEnd(screen: FixedScreen): Boolean {
        val end = clampToEnd(lastPart to box(lastPart).bottom)
        return !isAfter(end.first, end.second, screen.part, screen.top)
    }

    /** Where the screens of [part] start in [FixedMode.PAGED], top to bottom. */
    internal fun pagedTops(part: Int): List<Float> {
        val c = box(part)
        val visible = height / scale(part)
        if (c.height <= visible + EPSILON) return listOf(c.top)
        val tops = mutableListOf(c.top)
        val stepPt = visible * step
        val lastTop = c.bottom - visible
        while (tops.last() < lastTop - EPSILON) tops += min(tops.last() + stepPt, lastTop)
        return tops
    }

    private fun screen(part: Int, top: Float): FixedScreen = when (mode) {
        FixedMode.PAGED -> {
            val c = box(part)
            val s = scale(part)
            val visible = height / s
            val piece = if (c.height <= visible + EPSILON) {
                // A part shorter than the screen: whole, in the middle.
                Piece(pageOf(part), c, 0f, (height - c.height * s) / 2, s, part)
            } else {
                Piece(pageOf(part), PageRect(c.left, top, c.right, min(c.bottom, top + visible)), 0f, 0f, s, part)
            }
            FixedScreen(part, top, listOf(piece))
        }
        FixedMode.CONTINUOUS, FixedMode.SCROLL -> {
            val pieces = mutableListOf<Piece>()
            var p: Int? = part
            var t = top
            var y = 0f
            while (y < height && p != null) {
                val c = box(p)
                val s = scale(p)
                val bottom = min(c.bottom, t + (height - y) / s)
                if (bottom > t) pieces += Piece(pageOf(p), PageRect(c.left, t, c.right, bottom), 0f, y, s, p)
                y += (bottom - t) * s + gap
                p = present(p + 1, 1)
                if (p != null) t = box(p).top
            }
            FixedScreen(part, top, pieces)
        }
    }

    /** [px] pixels further down the strip from [t] points down part [p]; stops at the end of the book. */
    private fun advance(p: Int, t: Float, px: Float): Pair<Int, Float> {
        var part = p
        var top = t
        var left = px
        while (true) {
            val c = box(part)
            val s = scale(part)
            val rest = (c.bottom - top) * s
            if (left < rest) return part to top + left / s
            left -= rest
            val next = present(part + 1, 1) ?: return part to c.bottom
            left -= gap
            part = next
            top = box(part).top
            if (left <= 0f) return part to top
        }
    }

    /** [px] pixels further up the strip; stops at the start of the book. */
    private fun retreat(p: Int, t: Float, px: Float): Pair<Int, Float> {
        var part = p
        var top = t
        var left = px
        while (true) {
            val c = box(part)
            val s = scale(part)
            val above = (top - c.top) * s
            if (left <= above) return normalize(part, top - left / s)
            left -= above
            val previous = present(part - 1, -1) ?: return part to c.top
            left -= gap
            part = previous
            top = box(part).bottom
            if (left <= 0f) return normalize(part, top)
        }
    }

    /** The bottom of a part is the top of the next one. */
    private fun normalize(p: Int, t: Float): Pair<Int, Float> {
        if (t < box(p).bottom - EPSILON) return p to t
        val next = present(p + 1, 1) ?: return p to t
        return next to box(next).top
    }

    /** No screen starts lower than the one whose bottom is the end of the book. */
    private fun clampToEnd(at: Pair<Int, Float>): Pair<Int, Float> {
        val end = retreat(lastPart, box(lastPart).bottom, height.toFloat())
        return if (isAfter(at.first, at.second, end.first, end.second)) end else at
    }

    private fun isAfter(p1: Int, t1: Float, p2: Int, t2: Float): Boolean =
        p1 > p2 || (p1 == p2 && t1 > t2 + EPSILON)

    companion object {
        /** A turn moves by this share of the screen: the bottom tenth stays in sight at the top. */
        const val STEP = 0.9f
        private const val EPSILON = 0.01f
    }
}
