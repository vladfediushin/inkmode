package app.inkmode

import kotlin.math.abs

/**
 * What a touch on the page does. [NONE]: nothing, the reader's hand just rests there. [tint]: the
 * colour a zone of this kind is shaded with where zones are shown (sage, terracotta, ochre, slate),
 * the only colours in the interface besides the tone's own.
 *
 * Zones belong to a way of reading: turning pages uses BACK and FORWARD, scrolling uses SCROLL, the
 * menu is in both. A zone of the other way says nothing, so the two may overlap.
 */
enum class Zone(val tint: Int, val turning: Boolean, val scrolling: Boolean) {
    BACK(0xFFC0705A.toInt(), turning = true, scrolling = false),
    MENU(0xFFC9A54A.toInt(), turning = true, scrolling = true),
    FORWARD(0xFF7E9C74.toInt(), turning = true, scrolling = false),

    /** Where a finger moves the strip, when the book scrolls. */
    SCROLL(0xFF6F879E.toInt(), turning = false, scrolling = true),
    NONE(0, turning = false, scrolling = false),
    ;

    fun activeWhen(scrolling: Boolean) = if (scrolling) this.scrolling else turning
}

/** A rectangle in fractions of the page's width and height. */
data class Area(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top

    fun contains(x: Float, y: Float): Boolean = x in left..right && y in top..bottom
}

/** One rectangle the reader placed on the page, and what a tap in it does. */
data class TapZone(val action: Zone, val area: Area)

/**
 * The tap zones the reader laid out in Settings, any number of them, one layout for a tall page and
 * another for a wide one: the hands hold a phone differently. A tap outside every zone does
 * nothing, so a stray touch is harmless. Where zones overlap, the later one wins: it is drawn on top.
 */
data class TapZones(
    val portrait: List<TapZone> = DEFAULT,
    val landscape: List<TapZone> = DEFAULT,
) {
    fun of(landscape: Boolean): List<TapZone> = if (landscape) this.landscape else portrait

    fun with(landscape: Boolean, zones: List<TapZone>): TapZones =
        if (landscape) copy(landscape = zones) else copy(portrait = zones)

    /** The zone at ([x], [y]) in fractions of a page that is wide when [landscape], among those of the way of reading. */
    fun at(x: Float, y: Float, landscape: Boolean, scrolling: Boolean = false): Zone =
        of(landscape).lastOrNull { it.action.activeWhen(scrolling) && it.area.contains(x, y) }?.action ?: Zone.NONE

    companion object {
        /** Where a finger scrolls by default: a band on the left, a fifth of the width, top to bottom. */
        val DEFAULT_SCROLL = TapZone(Zone.SCROLL, Area(0.1f, 0f, 0.3f, 1f))

        /**
         * Back and forward in the bottom corners, the menu in a small patch in the middle; for
         * scrolling, a band on the left. It is first, so the zones of turning are drawn over it.
         */
        val DEFAULT = listOf(
            DEFAULT_SCROLL,
            TapZone(Zone.MENU, Area(0.32f, 0.4f, 0.68f, 0.6f)),
            TapZone(Zone.BACK, Area(0f, 0.7f, 0.33f, 1f)),
            TapZone(Zone.FORWARD, Area(0.67f, 0.7f, 1f, 1f)),
        )

        /** Saved as `ACTION:left,top,right,bottom` joined by `;`. */
        fun encode(zones: List<TapZone>): String = zones.joinToString(";") { zone ->
            with(zone.area) { "${zone.action.name}:$left,$top,$right,$bottom" }
        }

        /**
         * Null for anything malformed, and for a layout without a menu zone: the book could not be
         * left. A layout saved before scrolling had a zone gets the default one.
         */
        fun decode(text: String): List<TapZone>? {
            val zones = text.split(';').filter { it.isNotBlank() }.map { item ->
                val (action, numbers) = item.split(':').takeIf { it.size == 2 } ?: return null
                val zone = runCatching { Zone.valueOf(action) }.getOrNull()?.takeIf { it != Zone.NONE } ?: return null
                val n = numbers.split(',').mapNotNull { it.toFloatOrNull() }.takeIf { it.size == 4 } ?: return null
                TapZone(zone, Area(n[0], n[1], n[2], n[3]))
            }
            if (zones.none { it.action == Zone.MENU }) return null
            return if (zones.none { it.action == Zone.SCROLL }) listOf(DEFAULT_SCROLL) + zones else zones
        }
    }
}

/** Tap zones and swipes, in one place for the page and the end-of-book screen. */
object PageZones {
    /** A horizontal drag at least this long turns the page, however slow it was (when swipes are on). */
    const val SWIPE_DP = 48f

    fun at(x: Float, y: Float, width: Float, height: Float, zones: TapZones, scrolling: Boolean = false): Zone =
        zones.at(x / width, y / height, width > height, scrolling)

    /**
     * A finished touch from ([downX], [downY]) to ([upX], [upY]): a swipe when it went sideways far
     * enough, a tap when it barely moved, otherwise nothing (a vertical or hesitant drag).
     * [startsAtEdge]: the touch began where the system takes edge swipes (the back gesture), so a
     * swipe from there is the system's, not ours.
     */
    fun gesture(
        downX: Float,
        downY: Float,
        upX: Float,
        upY: Float,
        swipePx: Float,
        tapSlopPx: Float,
        startsAtEdge: Boolean,
    ): PageGesture? {
        val dx = upX - downX
        val dy = upY - downY
        return when {
            abs(dx) >= swipePx && abs(dx) > abs(dy) ->
                if (startsAtEdge) null else PageGesture.Swipe(forward = dx < 0)
            dx * dx + dy * dy <= tapSlopPx * tapSlopPx -> PageGesture.Tap
            else -> null
        }
    }
}

sealed interface PageGesture {
    data object Tap : PageGesture
    data class Swipe(val forward: Boolean) : PageGesture
}
