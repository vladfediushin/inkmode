package app.inkmode.fixed

import kotlin.math.ceil
import kotlin.math.floor

/** A part of a page as shares of its width and height, from 0 to 1. */
data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top

    fun union(other: Box) = Box(minOf(left, other.left), minOf(top, other.top), maxOf(right, other.right), maxOf(bottom, other.bottom))

    fun on(width: Float, height: Float) = PageRect(left * width, top * height, right * width, bottom * height)

    fun encode(): String = "$left,$top,$right,$bottom"

    companion object {
        val WHOLE = Box(0f, 0f, 1f, 1f)

        fun decode(text: String?): Box? {
            val n = text?.split(',')?.mapNotNull { it.toFloatOrNull() } ?: return null
            if (n.size != 4) return null
            val box = Box(n[0].coerceIn(0f, 1f), n[1].coerceIn(0f, 1f), n[2].coerceIn(0f, 1f), n[3].coerceIn(0f, 1f))
            return box.takeIf { it.width > 0.05f && it.height > 0.05f }
        }
    }
}

/** What to show of the pages: one box for the odd ones (1, 3, …), one for the even ones. */
data class Crop(val odd: Box, val even: Box) {
    /** For the page of [index] from 0: index 0 is page 1, odd. */
    fun of(index: Int): Box = if (index % 2 == 0) odd else even

    fun encode(): String = odd.encode() + ";" + even.encode()

    companion object {
        val NONE = Crop(Box.WHOLE, Box.WHOLE)

        fun decode(text: String?): Crop? {
            val parts = text?.split(';') ?: return null
            if (parts.size != 2) return null
            return Crop(Box.decode(parts[0]) ?: return null, Box.decode(parts[1]) ?: return null)
        }
    }
}

/**
 * Finds the margins of pages from small pictures of them. What counts as ink is anything clearly
 * darker than the paper, so the grey of a scan, its specks and the dark shadow along its edge
 * do not hold the margins open.
 */
object Margins {

    /**
     * The part of a page picture of [width] × [height] [pixels] (ARGB) that holds ink, or null for
     * a blank page.
     */
    fun content(pixels: IntArray, width: Int, height: Int): Box? {
        if (width < 8 || height < 8) return null
        val luma = IntArray(pixels.size) { luma(pixels[it]) }
        val paper = paperLevel(luma)
        // Ink: clearly below the paper. Small text measured this small is grey, not black, so the
        // margin is narrow: on white, anything darker than 223.
        val ink = paper - maxOf(INK_MARGIN, paper / 8)
        fun columns(y0: Int, y1: Int) = IntArray(width).also { counts ->
            for (y in y0..y1) {
                val base = y * width
                for (x in 0 until width) if (luma[base + x] < ink) counts[x]++
            }
        }
        fun rows(x0: Int, x1: Int) = IntArray(height).also { counts ->
            for (y in 0 until height) {
                val base = y * width
                for (x in x0..x1) if (luma[base + x] < ink) counts[y]++
            }
        }
        // Sides first, over the whole height: a shadow down the edge is then known and left out of
        // the rows, where it would make every row look like text. Then the sides again between the
        // top and bottom found, without the dark corners of a scan.
        var all = columns(0, height - 1)
        var left = firstContent(all, height, fromEnd = false) ?: return null
        var right = firstContent(all, height, fromEnd = true) ?: return null
        if (right < left) return null
        val lines = rows(left, right)
        val span = right - left + 1
        val top = firstContent(lines, span, fromEnd = false) ?: return null
        val bottom = firstContent(lines, span, fromEnd = true) ?: return null
        if (bottom < top) return null
        all = columns(top, bottom)
        left = firstContent(all, bottom - top + 1, fromEnd = false) ?: left
        right = firstContent(all, bottom - top + 1, fromEnd = true) ?: right
        if (right < left) return null
        return Box(
            left.toFloat() / width,
            top.toFloat() / height,
            (right + 1).toFloat() / width,
            (bottom + 1).toFloat() / height,
        )
    }

    /**
     * Where a page of two columns divides, as a share of the page width: the middle of an empty
     * vertical strip between [box]'s left and right that runs (almost) its whole height, with
     * a good share of ink on both sides. Null for a page of one column. A heading across both
     * columns or a page number in the strip is let through: a few rows of ink are allowed.
     */
    fun split(pixels: IntArray, width: Int, height: Int, box: Box): Float? {
        val luma = IntArray(pixels.size) { luma(pixels[it]) }
        val paper = paperLevel(luma)
        val ink = paper - maxOf(INK_MARGIN, paper / 8)
        val x0 = (box.left * width).toInt().coerceIn(0, width - 1)
        val x1 = (box.right * width).toInt().coerceIn(x0 + 1, width)
        val y0 = (box.top * height).toInt().coerceIn(0, height - 1)
        val y1 = (box.bottom * height).toInt().coerceIn(y0 + 1, height)
        val span = x1 - x0
        if (span < 40) return null
        val counts = IntArray(span)
        // Rows of print: a gutter is judged against them, not against the empty height between.
        val inked = BooleanArray(y1 - y0)
        for (y in y0 until y1) {
            val row = y * width
            for (x in x0 until x1) {
                if (luma[row + x] < ink) {
                    counts[x - x0]++
                    inked[y - y0] = true
                }
            }
        }
        val printRows = inked.count { it }
        if (printRows == 0) return null
        val allowed = (printRows * GUTTER_CROSSING).toInt()
        val from = (span * 0.35f).toInt()
        val to = (span * 0.65f).toInt()
        var bestStart = -1
        var bestLength = 0
        var start = -1
        for (x in from..to) {
            if (x < span && counts[x] <= allowed) {
                if (start < 0) start = x
                val length = x - start + 1
                if (length > bestLength) {
                    bestLength = length
                    bestStart = start
                }
            } else {
                start = -1
            }
        }
        if (bestLength < maxOf(3, (span * MIN_GUTTER).toInt())) return null
        val middle = bestStart + bestLength / 2
        // Both sides carry print down most of the page: two columns, not a short line or a picture.
        var leftRows = 0
        var rightRows = 0
        for (y in y0 until y1) {
            val row = y * width
            if ((x0 until x0 + bestStart).any { luma[row + it] < ink }) leftRows++
            if ((x0 + bestStart + bestLength until x1).any { luma[row + it] < ink }) rightRows++
        }
        if (leftRows * 2 < printRows || rightRows * 2 < printRows) return null
        return (x0 + middle).toFloat() / width
    }

    /**
     * Whether the picture of a page is a picture rather than print on paper: a cover, a plate, a
     * photograph across the page. Print, scanned or not, leaves most of the page light paper;
     * a picture leaves little of it. Such a page is shown whole and as it is.
     */
    fun isPicture(pixels: IntArray, width: Int, rect: PixelRect = PixelRect(0, 0, width, pixels.size / width)): Boolean {
        var paper = 0
        var seen = 0
        var y = rect.top
        while (y < rect.bottom) {
            var x = rect.left
            val row = y * width
            while (x < rect.right) {
                val p = pixels[row + x]
                if (p ushr 24 != 0) {
                    seen++
                    val r = (p shr 16) and 0xFF
                    val g = (p shr 8) and 0xFF
                    val b = p and 0xFF
                    if (maxOf(r, g, b) - minOf(r, g, b) <= PAPER_TINT && luma(p) >= PAPER_LIGHT) paper++
                }
                x += 2
            }
            y += 2
        }
        return seen > 0 && paper * 100 < seen * PICTURE_PAPER_PERCENT
    }

    /**
     * One box for a book's pages of one parity from the boxes of a sample of them: the edges most
     * pages keep within, so a single wide table or a stray mark does not undo the cropping of the
     * whole book; a little room is left around it. Null when no page had content.
     */
    fun combine(boxes: List<Box>): Box? {
        if (boxes.isEmpty()) return null
        val left = percentile(boxes.map { it.left }, LOW)
        val top = percentile(boxes.map { it.top }, LOW)
        val right = percentile(boxes.map { it.right }, 1 - LOW)
        val bottom = percentile(boxes.map { it.bottom }, 1 - LOW)
        if (right <= left || bottom <= top) return null
        return padded(Box(left, top, right, bottom))
    }

    /** A little room around content, so letters do not touch the edge of the screen. */
    fun padded(box: Box): Box = Box(
        (box.left - PAD_X).coerceAtLeast(0f),
        (box.top - PAD_Y).coerceAtLeast(0f),
        (box.right + PAD_X).coerceAtMost(1f),
        (box.bottom + PAD_Y).coerceAtMost(1f),
    )

    /** Pages to measure in a book of [count]: spread over it, the covers at both ends left out. */
    fun sample(count: Int, size: Int = SAMPLE): List<Int> {
        if (count <= 2) return (0 until count).toList()
        val first = if (count > 6) 2 else 0
        val last = if (count > 6) count - 2 else count - 1
        val span = last - first + 1
        if (span <= size) return (first..last).toList()
        return List(size) { first + (it.toLong() * (span - 1) / (size - 1)).toInt() }.distinct()
    }

    /** The brightness of the paper: what the brightest part of the page is near. */
    private fun paperLevel(luma: IntArray): Int {
        val histogram = IntArray(256)
        for (l in luma) histogram[l]++
        // The level 80% of the page is darker than or equal to, from the top: robust to white specks.
        var seen = 0
        val target = luma.size / 5
        for (level in 255 downTo 0) {
            seen += histogram[level]
            if (seen >= target) return level.coerceAtLeast(MIN_PAPER)
        }
        return 255
    }

    /**
     * The first line (row or column) from one side holding content. A line counts when enough of
     * it is ink to be more than specks; lines almost entirely ink at the edge are the shadow or
     * the border of a scan and are skipped, as long as they last.
     */
    private fun firstContent(lines: IntArray, length: Int, fromEnd: Boolean): Int? {
        val minInk = maxOf(2, ceil(length * MIN_INK).toInt())
        val shadow = floor(length * SHADOW).toInt()
        val n = lines.size
        var i = 0
        // The dark band along the edge of a scan.
        while (i < n / 4 && lines[index(i, n, fromEnd)] >= shadow) i++
        while (i < n) {
            val at = index(i, n, fromEnd)
            if (lines[at] >= minInk) {
                // Two neighbouring lines with ink: a speck is one line high.
                val next = index(i + 1, n, fromEnd)
                if (i + 1 < n && lines[next] >= minInk) return at
            }
            i++
        }
        return null
    }

    private fun index(i: Int, n: Int, fromEnd: Boolean) = if (fromEnd) n - 1 - i else i

    private fun luma(argb: Int): Int {
        val alpha = argb ushr 24
        if (alpha == 0) return 255
        val r = (argb shr 16) and 0xFF
        val g = (argb shr 8) and 0xFF
        val b = argb and 0xFF
        return (r * 299 + g * 587 + b * 114) / 1000
    }

    private fun percentile(values: List<Float>, q: Float): Float {
        val sorted = values.sorted()
        val i = ((sorted.size - 1) * q).toInt().coerceIn(0, sorted.lastIndex)
        return sorted[i]
    }

    /** How many pages are measured to crop a book. */
    const val SAMPLE = 12

    /** Width of the picture a page is measured on, pixels. */
    const val MEASURE_WIDTH = 300

    private const val LOW = 0.1f
    private const val PAD_X = 0.025f
    private const val PAD_Y = 0.015f
    private const val MIN_INK = 0.004f
    private const val SHADOW = 0.6f
    private const val MIN_PAPER = 96
    private const val INK_MARGIN = 32
    private const val PAPER_TINT = 40
    private const val PAPER_LIGHT = 150
    private const val PICTURE_PAPER_PERCENT = 40
    private const val GUTTER_CROSSING = 0.08f
    private const val MIN_GUTTER = 0.025f
}
