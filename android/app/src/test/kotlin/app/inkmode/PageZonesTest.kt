package app.inkmode

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PageZonesTest {

    private val w = 1000f
    private val h = 2000f

    private fun at(x: Float, y: Float, zones: TapZones = TapZones()) = PageZones.at(x, y, w, h, zones)

    @Test
    fun defaultZones() {
        // The bottom corners turn pages.
        assertEquals(Zone.BACK, at(100f, 1900f))
        assertEquals(Zone.BACK, at(300f, 1400f))
        assertEquals(Zone.FORWARD, at(900f, 1900f))
        assertEquals(Zone.FORWARD, at(680f, 1400f))
        // A small patch in the middle opens the menu.
        assertEquals(Zone.MENU, at(500f, 1000f))
        assertEquals(Zone.MENU, at(330f, 820f))
        // Everywhere else: nothing.
        assertEquals(Zone.NONE, at(500f, 1900f))
        assertEquals(Zone.NONE, at(100f, 1390f))
        assertEquals(Zone.NONE, at(900f, 300f))
        assertEquals(Zone.NONE, at(500f, 300f))
    }

    @Test
    fun eachOrientationHasItsOwnLayout() {
        val wide = listOf(
            TapZone(Zone.FORWARD, Area(0.75f, 0f, 1f, 0.4f)),
            TapZone(Zone.BACK, Area(0.75f, 0.6f, 1f, 1f)),
            TapZone(Zone.MENU, Area(0.3f, 0.35f, 0.7f, 0.6f)),
        )
        val zones = TapZones(landscape = wide)
        // Tall: the default corners.
        assertEquals(Zone.BACK, at(100f, 1900f, zones))
        // Wide: both turning zones on the right, the left edge does nothing.
        assertEquals(Zone.FORWARD, PageZones.at(1900f, 100f, 2000f, 1000f, zones))
        assertEquals(Zone.BACK, PageZones.at(1900f, 900f, 2000f, 1000f, zones))
        assertEquals(Zone.NONE, PageZones.at(100f, 900f, 2000f, 1000f, zones))
    }

    @Test
    fun anyNumberOfZonesAndTheLaterWins() {
        val zones = TapZones(
            portrait = listOf(
                TapZone(Zone.MENU, Area(0f, 0f, 1f, 1f)),
                TapZone(Zone.FORWARD, Area(0f, 0f, 0.5f, 0.3f)),
                TapZone(Zone.FORWARD, Area(0.5f, 0f, 1f, 0.3f)),
                TapZone(Zone.BACK, Area(0f, 0.7f, 1f, 1f)),
            ),
        )
        assertEquals(Zone.FORWARD, at(100f, 100f, zones))
        assertEquals(Zone.FORWARD, at(900f, 100f, zones))
        assertEquals(Zone.BACK, at(500f, 1900f, zones))
        assertEquals(Zone.MENU, at(500f, 1000f, zones))
    }

    @Test
    fun layoutsSurviveSaving() {
        val zones = listOf(
            TapZone(Zone.SCROLL, Area(0.7f, 0f, 0.9f, 1f)),
            TapZone(Zone.BACK, Area(0f, 0.5f, 0.25f, 1f)),
            TapZone(Zone.MENU, Area(0.4f, 0f, 0.6f, 0.1f)),
        )
        assertEquals(zones, TapZones.decode(TapZones.encode(zones)))
        assertEquals(TapZones.DEFAULT, TapZones.decode(TapZones.encode(TapZones.DEFAULT)))
    }

    @Test
    fun aLayoutSavedBeforeScrollingGetsTheDefaultScrollZone() {
        val old = listOf(TapZone(Zone.BACK, Area(0f, 0.5f, 0.25f, 1f)), TapZone(Zone.MENU, Area(0.4f, 0f, 0.6f, 0.1f)))
        assertEquals(listOf(TapZones.DEFAULT_SCROLL) + old, TapZones.decode(TapZones.encode(old)))
    }

    @Test
    fun eachWayOfReadingSeesOnlyItsZones() {
        // The default scroll band (10–30%) lies over the default back corner (0–33%, bottom).
        val zones = TapZones()
        assertEquals(Zone.BACK, zones.at(0.2f, 0.9f, landscape = false, scrolling = false))
        assertEquals(Zone.SCROLL, zones.at(0.2f, 0.9f, landscape = false, scrolling = true))
        assertEquals(Zone.NONE, zones.at(0.9f, 0.9f, landscape = false, scrolling = true))
        assertEquals(Zone.MENU, zones.at(0.5f, 0.5f, landscape = false, scrolling = true))
        assertEquals(Zone.NONE, zones.at(0.2f, 0.2f, landscape = false, scrolling = false))
    }

    @Test
    fun aLayoutWithoutMenuIsRejected() {
        // Without a menu zone the book could not be left: such a layout falls back to the default.
        assertNull(TapZones.decode(TapZones.encode(listOf(TapZone(Zone.FORWARD, Area(0f, 0f, 1f, 1f))))))
        assertNull(TapZones.decode("MENU:0,0,1"))
        assertNull(TapZones.decode("NONE:0,0,1,1"))
        assertNull(TapZones.decode(""))
    }

    private fun gesture(dx: Float, dy: Float, atEdge: Boolean = false) =
        PageZones.gesture(500f, 1000f, 500f + dx, 1000f + dy, swipePx = 120f, tapSlopPx = 30f, startsAtEdge = atEdge)

    @Test
    fun tapsAndSwipes() {
        assertEquals(PageGesture.Tap, gesture(0f, 0f))
        assertEquals(PageGesture.Tap, gesture(12f, -20f))
        // A slow drag is a swipe as well: only the distance counts.
        assertEquals(PageGesture.Swipe(forward = true), gesture(-130f, 10f))
        assertEquals(PageGesture.Swipe(forward = false), gesture(200f, -40f))
        // Vertical or hesitant: nothing.
        assertNull(gesture(10f, 300f))
        assertNull(gesture(60f, 0f))
    }

    @Test
    fun swipeFromTheSystemEdgeIsTheSystems() {
        assertNull(gesture(400f, 0f, atEdge = true))
        // A tap there still works.
        assertEquals(PageGesture.Tap, gesture(0f, 0f, atEdge = true))
    }
}
