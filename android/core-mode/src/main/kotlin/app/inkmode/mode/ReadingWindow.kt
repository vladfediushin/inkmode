package app.inkmode.mode

import android.view.Window
import android.view.WindowManager
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/**
 * Hides the status and navigation bars. A swipe from the edge shows them over the page for a moment
 * and they hide again by themselves: nothing is locked away, they are only out of sight.
 */
fun Window.enterImmersive() {
    WindowCompat.getInsetsController(this, decorView).run {
        systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        hide(WindowInsetsCompat.Type.systemBars())
    }
}

fun Window.exitImmersive() {
    WindowCompat.getInsetsController(this, decorView).show(WindowInsetsCompat.Type.systemBars())
}

/** The screen does not dim or sleep while the page is open; the flag holds only while the window is visible. */
fun Window.keepScreenOn(on: Boolean) {
    if (on) addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    else clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
}
