package app.inkmode.fixed

/** A rectangle of pixels, [left, right) × [top, bottom). */
data class PixelRect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
    val area: Int get() = maxOf(0, width) * maxOf(0, height)
}

/**
 * Puts a drawn page into the colours of a tone: white paper becomes the tone's background, black
 * ink its text, the greys between them in between, and coloured ink keeps its colour around its
 * new lightness. In the night tone that is an inversion. Colour pictures are left as they are:
 * a photograph turned negative is no use to anyone.
 */
class ToneMap(private val background: Int, private val text: Int) {

    override fun equals(other: Any?) = other is ToneMap && other.background == background && other.text == text

    override fun hashCode() = background * 31 + text


    /** Each channel of a grey of lightness L, 0..255: from the text colour at 0 to the background at 255. */
    private val red = ramp(text shr 16, background shr 16)
    private val green = ramp(text shr 8, background shr 8)
    private val blue = ramp(text, background)

    /** Whether the tone keeps black on white as it is: nothing to do. */
    val isIdentity: Boolean = (background and 0xFFFFFF) == 0xFFFFFF && (text and 0xFFFFFF) == 0

    /**
     * Maps the [width]-wide [pixels] in place, inside [areas], except [keep]: the pictures to leave
     * as they are. Transparent pixels (nothing drawn) stay transparent. [paper] gives each area the
     * level its paper is at, 255 for white: the grey paper of a scan becomes the tone's background
     * like white does.
     */
    fun apply(pixels: IntArray, width: Int, areas: List<PixelRect>, keep: List<PixelRect>, paper: List<Int> = emptyList()) {
        if (isIdentity) return
        val kept = if (keep.isEmpty()) null else BooleanArray(pixels.size).also { mask ->
            for (k in keep) for (y in k.top until k.bottom) mask.fill(true, y * width + k.left, y * width + k.right)
        }
        for ((n, area) in areas.withIndex()) {
            val white = paper.getOrNull(n)?.coerceIn(MIN_PAPER, 255) ?: 255
            for (y in area.top until area.bottom) {
                val row = y * width
                for (i in row + area.left until row + area.right) {
                    if (kept != null && kept[i]) continue
                    val p = pixels[i]
                    if (p ushr 24 != 0) pixels[i] = map(if (white < 255) stretch(p, white) else p)
                }
            }
        }
    }

    fun map(argb: Int): Int {
        val r = (argb shr 16) and 0xFF
        val g = (argb shr 8) and 0xFF
        val b = argb and 0xFF
        val l = (r * 77 + g * 150 + b * 29) shr 8
        // The new grey of the same lightness, plus the colour's own difference from grey.
        val nr = (red[l] + r - l).coerceIn(0, 255)
        val ng = (green[l] + g - l).coerceIn(0, 255)
        val nb = (blue[l] + b - l).coerceIn(0, 255)
        return (argb and 0xFF000000.toInt()) or (nr shl 16) or (ng shl 8) or nb
    }

    private fun stretch(argb: Int, white: Int): Int {
        val r = minOf(255, ((argb shr 16) and 0xFF) * 255 / white)
        val g = minOf(255, ((argb shr 8) and 0xFF) * 255 / white)
        val b = minOf(255, (argb and 0xFF) * 255 / white)
        return (argb and 0xFF000000.toInt()) or (r shl 16) or (g shl 8) or b
    }

    private fun ramp(from: Int, to: Int): IntArray {
        val a = from and 0xFF
        val b = to and 0xFF
        return IntArray(256) { l -> a + (b - a) * l / 255 }
    }

    companion object {
        /**
         * Which parts of a picture drawn at [rect] to leave as they are. A small picture is kept
         * whole when it is in colour or a photograph (many mid greys); a line drawing or a black
         * and white one goes into the tone like text. A picture covering most of the page is a scan:
         * it is judged in tiles, so its colour plates are kept and its pages of text are toned.
         */
        fun keptParts(pixels: IntArray, width: Int, rect: PixelRect, pageArea: Int): List<PixelRect> {
            if (rect.area <= 0) return emptyList()
            if (rect.area * 2 < pageArea) {
                return if (isColour(pixels, width, rect) || isPhoto(pixels, width, rect)) listOf(rect) else emptyList()
            }
            // A cover or a plate: left as it is, all of it.
            if (Margins.isPicture(pixels, width, rect)) return listOf(rect)
            // Which tiles hold colour.
            val columns = (rect.width + TILE - 1) / TILE
            val rows = (rect.height + TILE - 1) / TILE
            fun tile(r: Int, c: Int) = PixelRect(
                rect.left + c * TILE, rect.top + r * TILE,
                minOf(rect.right, rect.left + (c + 1) * TILE), minOf(rect.bottom, rect.top + (r + 1) * TILE),
            )
            val paper = paperLevel(pixels, width, rect)
            // A tile of a picture: in colour, or in the mid greys of a photograph, clearly darker
            // than the paper but not black like print.
            val colour = BooleanArray(rows * columns) {
                val t = tile(it / columns, it % columns)
                isColour(pixels, width, t) || isPhoto(pixels, width, t, high = paper - PAPER_GAP)
            }
            // Touching picture tiles are one picture, kept whole: its pale middle (a sky, a face)
            // is not toned in patches. Its edges are then pulled in to where the paper starts.
            val seen = BooleanArray(colour.size)
            val pictures = mutableListOf<PixelRect>()
            for (start in colour.indices) {
                if (!colour[start] || seen[start]) continue
                var r0 = rows
                var r1 = -1
                var c0 = columns
                var c1 = -1
                val queue = ArrayDeque<Int>()
                queue += start
                seen[start] = true
                while (queue.isNotEmpty()) {
                    val i = queue.removeFirst()
                    val r = i / columns
                    val c = i % columns
                    r0 = minOf(r0, r); r1 = maxOf(r1, r); c0 = minOf(c0, c); c1 = maxOf(c1, c)
                    for (dr in -1..1) for (dc in -1..1) {
                        val nr = r + dr
                        val nc = c + dc
                        if (nr !in 0 until rows || nc !in 0 until columns) continue
                        val n = nr * columns + nc
                        if (colour[n] && !seen[n]) {
                            seen[n] = true
                            queue += n
                        }
                    }
                }
                val box = PixelRect(tile(r0, c0).left, tile(r0, c0).top, tile(r1, c1).right, tile(r1, c1).bottom)
                trimmed(pixels, width, box, paper)?.let { pictures += it }
            }
            return pictures
        }

        /** [box] without the rows and columns along its edges that are almost all paper; null if nothing is left. */
        private fun trimmed(pixels: IntArray, width: Int, box: PixelRect, paper: Int): PixelRect? {
            fun paperLike(p: Int): Boolean {
                val r = (p shr 16) and 0xFF
                val g = (p shr 8) and 0xFF
                val b = p and 0xFF
                val l = (r * 77 + g * 150 + b * 29) shr 8
                return p ushr 24 == 0 || (maxOf(r, g, b) - minOf(r, g, b) <= SATURATED / 2 && l >= paper - PAPER_NEAR)
            }
            fun rowIsPaper(y: Int, x0: Int, x1: Int): Boolean {
                var paperCount = 0
                for (x in x0 until x1) if (paperLike(pixels[y * width + x])) paperCount++
                return paperCount * 100 >= (x1 - x0) * PAPER_LINE_PERCENT
            }
            fun columnIsPaper(x: Int, y0: Int, y1: Int): Boolean {
                var paperCount = 0
                for (y in y0 until y1) if (paperLike(pixels[y * width + x])) paperCount++
                return paperCount * 100 >= (y1 - y0) * PAPER_LINE_PERCENT
            }
            var (left, top, right, bottom) = box
            while (top < bottom && rowIsPaper(top, left, right)) top++
            while (bottom > top && rowIsPaper(bottom - 1, left, right)) bottom--
            while (left < right && columnIsPaper(left, top, bottom)) left++
            while (right > left && columnIsPaper(right - 1, top, bottom)) right--
            return PixelRect(left, top, right, bottom).takeIf { it.area > 0 }
        }

        /** The level of the paper in [rect]: what the lightest fifth of it is at. */
        fun paperLevel(pixels: IntArray, width: Int, rect: PixelRect): Int {
            val histogram = IntArray(256)
            var seen = 0
            forSample(pixels, width, rect) { p ->
                histogram[(((p shr 16) and 0xFF) * 77 + ((p shr 8) and 0xFF) * 150 + (p and 0xFF) * 29) shr 8]++
                seen++
            }
            var count = 0
            for (level in 255 downTo 0) {
                count += histogram[level]
                if (count * 5 >= seen) return level
            }
            return 255
        }

        /** Enough clearly coloured pixels to be a colour picture rather than black ink on paper. */
        internal fun isColour(pixels: IntArray, width: Int, rect: PixelRect): Boolean {
            var coloured = 0
            var seen = 0
            forSample(pixels, width, rect) { p ->
                seen++
                val r = (p shr 16) and 0xFF
                val g = (p shr 8) and 0xFF
                val b = p and 0xFF
                if (maxOf(r, g, b) - minOf(r, g, b) > SATURATED) coloured++
            }
            return seen > 0 && coloured * 100 >= seen * COLOUR_PERCENT
        }

        /** Many mid greys: a photograph, which inverted turns into a negative. */
        internal fun isPhoto(pixels: IntArray, width: Int, rect: PixelRect, high: Int = MID_HIGH): Boolean {
            var mid = 0
            var seen = 0
            forSample(pixels, width, rect) { p ->
                seen++
                val l = (((p shr 16) and 0xFF) * 77 + ((p shr 8) and 0xFF) * 150 + (p and 0xFF) * 29) shr 8
                if (l in MID_LOW..high) mid++
            }
            return seen > 0 && mid * 100 >= seen * PHOTO_PERCENT
        }

        /** Every other pixel each way: enough to judge, a quarter of the work. */
        private inline fun forSample(pixels: IntArray, width: Int, rect: PixelRect, each: (Int) -> Unit) {
            var y = rect.top
            while (y < rect.bottom) {
                var x = rect.left
                val row = y * width
                while (x < rect.right) {
                    val p = pixels[row + x]
                    if (p ushr 24 != 0) each(p)
                    x += 2
                }
                y += 2
            }
        }

        private const val MIN_PAPER = 128
        private const val TILE = 48
        private const val PAPER_NEAR = 24
        private const val PAPER_GAP = 40
        private const val PAPER_LINE_PERCENT = 90
        private const val SATURATED = 48
        private const val COLOUR_PERCENT = 4
        private const val MID_LOW = 60
        private const val MID_HIGH = 200
        private const val PHOTO_PERCENT = 35
    }
}
