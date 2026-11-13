package app.inkmode.reader

import android.os.Build
import android.view.RoundedCorner
import android.view.View

/**
 * The viewport of the window [view] belongs to: the page fills the whole window. The same numbers
 * come out in the library and on the page, so a book laid out before the page appears is not laid
 * out again.
 */
fun viewportOf(view: View): Viewport? {
    val root = view.rootView
    if (root.width == 0 || root.height == 0) return null
    val insets = root.rootWindowInsets ?: return Viewport(root.width, root.height)
    val cutout = insets.displayCutout
    var cornerTop = 0
    var cornerBottom = 0
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        fun radius(position: Int) = insets.getRoundedCorner(position)?.radius ?: 0
        cornerTop = maxOf(radius(RoundedCorner.POSITION_TOP_LEFT), radius(RoundedCorner.POSITION_TOP_RIGHT))
        cornerBottom = maxOf(radius(RoundedCorner.POSITION_BOTTOM_LEFT), radius(RoundedCorner.POSITION_BOTTOM_RIGHT))
    }
    return Viewport(
        width = root.width,
        height = root.height,
        cutoutLeft = cutout?.safeInsetLeft ?: 0,
        cutoutTop = cutout?.safeInsetTop ?: 0,
        cutoutRight = cutout?.safeInsetRight ?: 0,
        cutoutBottom = cutout?.safeInsetBottom ?: 0,
        cornerTop = cornerTop,
        cornerBottom = cornerBottom,
    )
}

/** The window the page fills, with what may cover its edges. Pixels. */
data class Viewport(
    val width: Int,
    val height: Int,
    val cutoutLeft: Int = 0,
    val cutoutTop: Int = 0,
    val cutoutRight: Int = 0,
    val cutoutBottom: Int = 0,
    /** Largest radius of the two top screen corners, 0 for square ones. */
    val cornerTop: Int = 0,
    val cornerBottom: Int = 0,
)
