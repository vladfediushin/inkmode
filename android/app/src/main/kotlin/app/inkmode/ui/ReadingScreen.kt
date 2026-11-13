package app.inkmode.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.material3.Text
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.inkmode.PageGesture
import app.inkmode.PageView
import app.inkmode.PageZones
import app.inkmode.R
import app.inkmode.TapZones
import app.inkmode.reader.ReaderController
import app.inkmode.Zone
import app.inkmode.reader.viewportOf
import kotlin.math.abs

/** The page and what may sit on it: the low-battery mark and the end of the book. */
@Composable
fun ReadingPage(controller: ReaderController, swipeTurns: Boolean, tapZones: TapZones, keysOnly: Boolean, onExit: () -> Unit) {
    val palette = LocalPalette.current
    val atEnd by controller.atEnd.collectAsStateWithLifecycle()
    val reveal by controller.endReveal.collectAsStateWithLifecycle()
    val scrolling by controller.scrolling.collectAsStateWithLifecycle()
    Box(Modifier.fillMaxSize().background(palette.background)) {
        AndroidView(
            factory = { context ->
                PageView(context).also { view ->
                    controller.attach(view)
                    view.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ -> viewportOf(v)?.let(controller::setViewport) }
                }
            },
            modifier = Modifier.fillMaxSize(),
            update = {
                it.swipeTurns = swipeTurns
                it.tapZones = tapZones
                it.touchesOff = keysOnly
            },
            onRelease = controller::detach,
        )
        if (atEnd || reveal > 0f) {
            val book = controller.book
            // Scrolling: the end comes up from under the last page as the strip is pulled past it.
            val rise by animateFloatAsState(if (atEnd) 1f else reveal, tween(if (atEnd) 180 else 0), label = "end")
            EndOfBook(
                modifier = Modifier.graphicsLayer { translationY = (1f - rise) * size.height },
                interactive = atEnd,
                scrolling = scrolling,
                title = book?.meta?.title.orEmpty(),
                author = book?.meta?.authors?.joinToString(", ").orEmpty(),
                onBack = controller::backFromEnd,
                onMenu = controller::onMenu,
                swipeTurns = swipeTurns,
                tapZones = tapZones,
                keysOnly = keysOnly,
                onExit = onExit,
            )
        }
        LowBattery(Modifier.align(Alignment.TopEnd))
    }
}

/**
 * "The end": no congratulations, statistics or next-book offers. The page zones still work: back
 * returns to the last page, the menu zone opens the menu.
 */
@Composable
private fun EndOfBook(
    modifier: Modifier,
    /** False while it is still being pulled up: the touch belongs to the page. */
    interactive: Boolean,
    /** Scrolling: only the menu zone answers taps, and pulling down goes back to the last page. */
    scrolling: Boolean,
    title: String,
    author: String,
    onBack: () -> Unit,
    onMenu: () -> Unit,
    swipeTurns: Boolean,
    tapZones: TapZones,
    /** Only the volume keys: the zones are off, the exit button (held) still works. */
    keysOnly: Boolean,
    onExit: () -> Unit,
) {
    val palette = LocalPalette.current
    val edges = WindowInsets.systemGestures
    val direction = LocalLayoutDirection.current
    BoxWithConstraints(
        modifier
            .fillMaxSize()
            .background(palette.background)
            .pointerInput(swipeTurns, tapZones, interactive, scrolling, keysOnly) {
                if (!interactive || keysOnly) return@pointerInput
                val swipePx = PageZones.SWIPE_DP.dp.toPx()
                val tapSlopPx = viewConfiguration.touchSlop * 2
                awaitEachGesture {
                    // A touch the exit button took (it consumes its own) never reaches here.
                    val down = awaitFirstDown()
                    val atEdge = down.position.x < edges.getLeft(this, direction) ||
                        down.position.x > size.width - edges.getRight(this, direction)
                    var up: PointerInputChange? = null
                    while (true) {
                        val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                        if (change.isConsumed) break
                        if (!change.pressed) {
                            up = change
                            break
                        }
                    }
                    val end = up ?: return@awaitEachGesture
                    val w = size.width.toFloat()
                    val h = size.height.toFloat()
                    if (scrolling) {
                        val dy = end.position.y - down.position.y
                        when {
                            // Pulled down in a scroll zone: back to the last page.
                            dy > swipePx && dy > abs(end.position.x - down.position.x) &&
                                PageZones.at(down.position.x, down.position.y, w, h, tapZones, scrolling = true) == Zone.SCROLL -> onBack()
                            PageZones.gesture(down.position.x, down.position.y, end.position.x, end.position.y, swipePx, tapSlopPx, atEdge) == PageGesture.Tap &&
                                PageZones.at(down.position.x, down.position.y, w, h, tapZones, scrolling = true) == Zone.MENU -> onMenu()
                        }
                        return@awaitEachGesture
                    }
                    when (val gesture = PageZones.gesture(down.position.x, down.position.y, end.position.x, end.position.y, swipePx, tapSlopPx, atEdge)) {
                        PageGesture.Tap -> when (PageZones.at(down.position.x, down.position.y, w, h, tapZones)) {
                            Zone.MENU -> onMenu()
                            Zone.BACK -> onBack()
                            Zone.FORWARD, Zone.SCROLL, Zone.NONE -> Unit
                        }
                        is PageGesture.Swipe -> if (swipeTurns && !gesture.forward) onBack()
                        null -> Unit
                    }
                }
            },
    ) {
        val height = maxHeight
        Column(
            Modifier.fillMaxSize().padding(horizontal = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(height * 0.36f))
            Text(stringResource(R.string.end_of_book), style = Type.serif(TextSize.Hero, FontWeight.Medium), textAlign = TextAlign.Center)
            Spacer(Modifier.height(20.dp))
            Text(title, style = Type.serif(20.sp), textAlign = TextAlign.Center, maxLines = 3, overflow = TextOverflow.Ellipsis)
            if (author.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Text(author, style = Type.sans(17.sp, color = palette.muted), textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.height(56.dp))
            HoldButton(
                stringResource(R.string.menu_exit),
                null,
                onExit,
                Modifier.widthIn(max = 360.dp).fillMaxWidth(),
                sublabel = stringResource(R.string.menu_hold_short),
            )
        }
    }
}

/** A small battery outline in the corner, only at 15% or less and not charging. */
@Composable
private fun LowBattery(modifier: Modifier) {
    val context = LocalContext.current
    var low by remember { mutableStateOf(false) }
    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                low = isBatteryLow(intent)
            }
        }
        // Sticky: the current state arrives at once.
        ContextCompat.registerReceiver(context, receiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
            ?.let { low = isBatteryLow(it) }
        onDispose { context.unregisterReceiver(receiver) }
    }
    if (!low) return
    val color = LocalPalette.current.text.copy(alpha = 0.5f)
    val description = stringResource(R.string.battery_low)
    Canvas(
        modifier
            .windowInsetsPadding(WindowInsets.displayCutout)
            .padding(top = 12.dp, end = 20.dp)
            .size(width = 18.dp, height = 9.dp)
            .semantics { contentDescription = description },
    ) {
        val stroke = 1.2.dp.toPx()
        val nub = 1.6.dp.toPx()
        val body = Size(size.width - nub, size.height)
        drawRoundRect(color, Offset(stroke / 2, stroke / 2), Size(body.width - stroke, body.height - stroke), CornerRadius(1.5.dp.toPx()), style = Stroke(stroke))
        drawRect(color, Offset(body.width, size.height * 0.3f), Size(nub, size.height * 0.4f))
        // An almost empty charge.
        val inset = stroke * 2
        drawRect(color, Offset(inset, inset), Size((body.width - inset * 2) * 0.15f, body.height - inset * 2))
    }
}

private fun isBatteryLow(intent: Intent): Boolean {
    val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
    val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
    if (level < 0 || scale <= 0) return false
    val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN)
    val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
    return !charging && level * 100 / scale <= 15
}
