package app.inkmode

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.RenderNode
import android.graphics.Typeface
import android.os.SystemClock
import android.util.Log
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.view.accessibility.AccessibilityManager
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import app.inkmode.layout.Page
import app.inkmode.layout.PageRenderer
import app.inkmode.layout.TextBlockLayout
import app.inkmode.layout.noteAt
import kotlin.math.abs

/**
 * The reading surface: one page, tap zones, swipes (when turned on) and the page-change effect. It
 * knows nothing about books; the activity hands it pages.
 *
 * Touches are read by hand rather than by a GestureDetector: every tap turns a page however fast
 * the next one follows (no double tap) and however long the finger rests (no long press), and a
 * slow sideways drag is a swipe too. A swipe that starts in the system's edge strip belongs to the
 * system's back gesture, which opens the menu.
 */
class PageView(context: Context) : View(context) {

    interface Listener {
        fun onTurn(forward: Boolean)
        fun onMenu()
        fun onNote(ref: String)

        /** Scrolling: the strip moved [dy] pixels down the book (negative: back). */
        fun onScroll(dy: Float) {}

        /** Scrolling: the finger is off and the strip has come to rest. */
        fun onScrollEnd() {}

        /** Scrolling: a tap at ([x], [y]); true when it opened a footnote, which wins over the menu. */
        fun onTapNote(x: Float, y: Float, reach: Float): Boolean = false
    }

    var listener: Listener? = null
    var renderer: PageRenderer? = null

    /** Whether a sideways swipe turns the page; off, it does nothing. */
    var swipeTurns = false

    /** Where taps turn pages and open the menu. */
    var tapZones = TapZones()

    /** Only the volume keys turn pages: touches do nothing, and the hint says where the menu is. */
    var touchesOff = false

    /** Top-left corner of the text area. */
    var textLeft = 0f
    var textTop = 0f

    /** Typeface of the zone labels: the interface font. */
    var labelTypeface: Typeface? = null
        set(value) {
            field = value
            zoneTextPaint.typeface = value
        }

    var tone: Tone = Tone.PAPER
        set(value) {
            field = value
            invalidate()
        }

    private var page: Page? = null

    /**
     * Scrolling a fixed-layout book: the finger moves the strip, which [ribbon] draws; a tap
     * answers only in the menu zone.
     */
    var scrollMode = false
        set(value) {
            if (field != value) stopScroll()
            field = value
        }
    var ribbon: ((Canvas) -> Unit)? = null
    private var dragging = false
    /** The touch began in a scroll zone. */
    private var scrollStart = false
    private var lastY = 0f
    private var velocity: VelocityTracker? = null
    private var scroller: ValueAnimator? = null

    /** A drawn screen of a fixed-layout book, shown instead of a [page]; the size of the view. */
    private var image: Bitmap? = null
    private var oldImage: Bitmap? = null
    private val imagePaint = Paint(Paint.FILTER_BITMAP_FLAG)

    // Page-change effect state: the soft refresh, the old page fading as the new one emerges.
    private var fading = false
    private var effectStart = 0L
    private var oldPage: Page? = null
    /** The old page's text, recorded once per turn and replayed at a falling alpha. */
    private val oldText = RenderNode("oldText")
    private val veilPaint = Paint()

    // Tap-zone hint, shown for a moment each time a book opens.
    private var zonesUntil = 0L
    private val zonePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 1.5f * resources.displayMetrics.density }
    private val zoneRect = RectF()
    private val zoneTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 16f, resources.displayMetrics)
    }
    private val labelRect = RectF()
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val zoneRadiusPx = 12 * resources.displayMetrics.density

    // The touch in progress.
    private var touching = false
    private var downX = 0f
    private var downY = 0f
    private var downAtEdge = false
    private val swipePx = PageZones.SWIPE_DP * resources.displayMetrics.density
    private val tapSlopPx = ViewConfiguration.get(context).scaledTouchSlop * 2f
    /** How far from a footnote marker a tap still opens the note: about a fingertip. */
    private val noteReachPx = NOTE_REACH_DP * resources.displayMetrics.density

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        isFocusable = true
        // A screen reader cannot use the zones: the same actions, by name.
        ViewCompat.addAccessibilityAction(this, context.getString(R.string.a11y_next_page)) { _, _ -> turn(forward = true) }
        ViewCompat.addAccessibilityAction(this, context.getString(R.string.a11y_previous_page)) { _, _ -> turn(forward = false) }
        ViewCompat.addAccessibilityAction(this, context.getString(R.string.zone_menu)) { _, _ -> openMenu() }
    }

    private fun turn(forward: Boolean): Boolean {
        val listener = listener ?: return false
        listener.onTurn(forward)
        return true
    }

    private fun openMenu(): Boolean {
        val listener = listener ?: return false
        listener.onMenu()
        return true
    }

    /** A double tap with a screen reader: the menu. */
    override fun performClick(): Boolean {
        super.performClick()
        return openMenu()
    }

    @SuppressLint("ClickableViewAccessibility") // Screen readers get performClick and the named actions.
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (touchesOff) {
            touching = false
            return true
        }
        if (scrollMode) return onScrollTouch(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touching = true
                downX = event.x
                downY = event.y
                downAtEdge = isInSystemGestureStrip(event.x)
            }
            MotionEvent.ACTION_UP -> if (touching) {
                touching = false
                when (val gesture = PageZones.gesture(downX, downY, event.x, event.y, swipePx, tapSlopPx, downAtEdge)) {
                    PageGesture.Tap -> {
                        hideZones()
                        // A footnote marker wins over the zone it lies in.
                        val note = page?.noteAt(downX - textLeft, downY - textTop, noteReachPx)
                        if (note != null) {
                            listener?.onNote(note)
                            return true
                        }
                        when (PageZones.at(downX, downY, width.toFloat(), height.toFloat(), tapZones)) {
                            Zone.MENU -> listener?.onMenu()
                            Zone.BACK -> listener?.onTurn(forward = false)
                            Zone.FORWARD -> listener?.onTurn(forward = true)
                            Zone.SCROLL, Zone.NONE -> Unit
                        }
                    }
                    is PageGesture.Swipe -> if (swipeTurns) {
                        hideZones()
                        listener?.onTurn(gesture.forward)
                    }
                    null -> Unit
                }
            }
            // The system took the touch over (its back gesture, the shade): nothing happened here.
            MotionEvent.ACTION_CANCEL -> touching = false
        }
        return true
    }

    private fun onScrollTouch(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // A touch catches the strip still gliding.
                val wasGliding = scroller != null
                stopScroll(notify = false)
                touching = true
                dragging = wasGliding
                downX = event.x
                downY = event.y
                lastY = event.y
                downAtEdge = isInSystemGestureStrip(event.x)
                // Only a finger that starts in a scroll zone moves the strip.
                scrollStart = wasGliding || PageZones.at(event.x, event.y, width.toFloat(), height.toFloat(), tapZones, scrolling = true) == Zone.SCROLL
                velocity?.recycle()
                velocity = VelocityTracker.obtain().also { it.addMovement(event) }
            }
            MotionEvent.ACTION_MOVE -> if (touching) {
                velocity?.addMovement(event)
                if (!dragging && scrollStart && abs(event.y - downY) > tapSlopPx / 2) {
                    dragging = true
                    hideZones()
                    lastY = event.y
                }
                if (dragging) {
                    listener?.onScroll(lastY - event.y)
                    lastY = event.y
                }
            }
            MotionEvent.ACTION_UP -> if (touching) {
                touching = false
                velocity?.addMovement(event)
                if (dragging) {
                    dragging = false
                    val tracker = velocity
                    tracker?.computeCurrentVelocity(1000)
                    val vy = tracker?.yVelocity ?: 0f
                    if (abs(vy) > ViewConfiguration.get(context).scaledMinimumFlingVelocity) {
                        // A short glide: at most a screen and a half, easing out.
                        val distance = (-vy * FLING_SECONDS).coerceIn(-height * FLING_SCREENS, height * FLING_SCREENS)
                        glide(distance, FLING_MS)
                    } else {
                        listener?.onScrollEnd()
                    }
                } else if (abs(event.x - downX) < tapSlopPx && abs(event.y - downY) < tapSlopPx) {
                    hideZones()
                    // A footnote marker, then the menu zone: turning is the finger's job here.
                    if (listener?.onTapNote(downX, downY, noteReachPx) == true) return true
                    if (PageZones.at(downX, downY, width.toFloat(), height.toFloat(), tapZones, scrolling = true) == Zone.MENU) listener?.onMenu()
                }
                velocity?.recycle()
                velocity = null
            }
            MotionEvent.ACTION_CANCEL -> {
                touching = false
                if (dragging) {
                    dragging = false
                    listener?.onScrollEnd()
                }
                velocity?.recycle()
                velocity = null
            }
        }
        return true
    }

    /** Moves the strip [distance] pixels over [durationMs], easing out; the volume keys and a fling use it. */
    fun glide(distance: Float, durationMs: Long = GLIDE_MS) {
        stopScroll(notify = false)
        if (!ValueAnimator.areAnimatorsEnabled()) {
            listener?.onScroll(distance)
            listener?.onScrollEnd()
            return
        }
        var done = 0f
        scroller = ValueAnimator.ofFloat(0f, distance).apply {
            duration = durationMs
            interpolator = DecelerateInterpolator(1.6f)
            addUpdateListener {
                val value = it.animatedValue as Float
                listener?.onScroll(value - done)
                done = value
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: android.animation.Animator) {
                    cancelled = true
                }
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    if (scroller === animation) scroller = null
                    if (!cancelled) listener?.onScrollEnd()
                }
            })
            start()
        }
    }

    private fun stopScroll(notify: Boolean = true) {
        val running = scroller ?: return
        scroller = null
        running.cancel()
        if (notify) listener?.onScrollEnd()
    }

    /** Shows the strip as [ribbon] draws it, from now on, instead of a page or a screen. */
    fun showRibbon() {
        page = null
        oldPage = null
        image = null
        oldImage = null
        fading = false
        contentDescription = null
        invalidate()
    }

    /** Whether [x] is in the left or right strip where the system recognises its back gesture. */
    private fun isInSystemGestureStrip(x: Float): Boolean {
        val insets = ViewCompat.getRootWindowInsets(this)?.getInsets(WindowInsetsCompat.Type.systemGestures()) ?: return false
        return x < insets.left || x > width - insets.right
    }

    /** Shows [newPage]; with [animate] the page changes with the soft refresh, otherwise at once. */
    fun showPage(newPage: Page?, animate: Boolean) {
        image = null
        oldImage = null
        val old = page
        page = newPage
        fading = animate && old != null && newPage != null && width > 0 && ValueAnimator.areAnimatorsEnabled()
        if (fading) recordOldText(old!!)
        oldPage = if (fading) old else null
        effectStart = SystemClock.uptimeMillis()
        updateAccessibilityText()
        invalidate()
    }

    /** Shows a screen of a fixed-layout book; with [animate] it changes with the soft refresh. */
    fun showImage(newImage: Bitmap, animate: Boolean) {
        page = null
        oldPage = null
        val old = image
        image = newImage
        fading = animate && old != null && old !== newImage && width > 0 && ValueAnimator.areAnimatorsEnabled()
        oldImage = if (fading) old else null
        effectStart = SystemClock.uptimeMillis()
        contentDescription = null
        invalidate()
    }

    private fun drawImage(canvas: Canvas, bitmap: Bitmap, alpha: Float = 1f) {
        if (alpha <= 0f) return
        imagePaint.alpha = (alpha * 255).toInt()
        canvas.drawBitmap(bitmap, 0f, 0f, imagePaint)
    }

    /** The soft refresh over screens of a fixed-layout book: pictures fade rather than text. */
    private fun drawImageFrame(canvas: Canvas, image: Bitmap, elapsed: Long) {
        drawImage(canvas, image)
        if (!fading) return
        val t = (elapsed.toFloat() / SOFT_MS).coerceIn(0f, 1f)
        val old = oldImage
        if (old != null) drawImage(canvas, old, 1f - smoothstep(0f, 1f, t))
        if (t >= 1f) {
            fading = false
            oldImage = null
        } else {
            postInvalidateOnAnimation()
        }
    }

    /** The tap zones, half-transparent for [ZONE_HINT_MS], then fading out. The first touch removes them. */
    fun showZoneHint() {
        zonesUntil = SystemClock.uptimeMillis() + ZONE_HINT_MS + ZONE_FADE_MS
        invalidate()
    }

    private fun hideZones() {
        if (zonesUntil == 0L) return
        zonesUntil = 0
        invalidate()
    }

    /** With a screen reader on, the text of the page is what it reads. */
    private fun updateAccessibilityText() {
        val accessibility = context.getSystemService(AccessibilityManager::class.java)
        contentDescription = if (accessibility?.isEnabled == true) page?.let(::textOf) else null
    }

    private fun textOf(page: Page): String = buildString {
        for (slice in page.slices) {
            val layout = (slice.layout as? TextBlockLayout)?.layout ?: continue
            if (slice.lastLine <= slice.firstLine) continue
            if (isNotEmpty()) append('\n')
            append(layout.text, layout.getLineStart(slice.firstLine), layout.getLineEnd(slice.lastLine - 1))
        }
    }.trim()

    /**
     * Records the old page's text, without background, for the cross-fade: a display list the GPU
     * replays at any alpha, instead of a full-screen bitmap rasterised on every turn.
     */
    private fun recordOldText(old: Page) {
        oldPage = old
        oldText.setPosition(0, 0, width, height)
        val canvas = oldText.beginRecording(width, height)
        try {
            renderer?.draw(canvas, old, textLeft, textTop, tone.text)
        } finally {
            oldText.endRecording()
        }
    }

    private fun drawOldText(canvas: Canvas, alpha: Float) {
        if (alpha <= 0f) return
        if (canvas.isHardwareAccelerated) {
            oldText.alpha = alpha
            canvas.drawRenderNode(oldText)
        } else {
            // A software canvas (a capture of the view) cannot replay a render node.
            val old = oldPage ?: return
            val renderer = renderer ?: return
            canvas.saveLayerAlpha(0f, 0f, width.toFloat(), height.toFloat(), (alpha * 255).toInt())
            renderer.draw(canvas, old, textLeft, textTop, tone.text)
            canvas.restore()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val started = SystemClock.uptimeMillis()
        canvas.drawColor(tone.background)
        val page = page
        val renderer = renderer
        val image = image
        val ribbon = ribbon
        if (scrollMode && ribbon != null) {
            ribbon(canvas)
        } else if (image != null) {
            drawImageFrame(canvas, image, started - effectStart)
        } else if (page != null && renderer != null) {
            renderer.draw(canvas, page, textLeft, textTop, tone.text)
            if (fading) {
                val t = ((started - effectStart).toFloat() / SOFT_MS).coerceIn(0f, 1f)
                // The new text emerges from the background…
                veilPaint.color = tone.background
                veilPaint.alpha = ((1f - smoothstep(0.15f, 0.85f, t)) * 255).toInt()
                canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), veilPaint)
                // …while the old text fades, leaving a faint ghost that goes last, like e-ink.
                val fade = 1f - smoothstep(0f, 0.5f, t)
                val ghost = GHOST * (1f - smoothstep(0.4f, 1f, t))
                drawOldText(canvas, maxOf(fade, ghost))
                if (t >= 1f) {
                    fading = false
                    oldPage = null
                    oldText.discardDisplayList()
                } else {
                    postInvalidateOnAnimation()
                }
            }
        }
        val zonesLeft = zonesUntil - SystemClock.uptimeMillis()
        if (zonesLeft > 0) {
            drawZones(canvas, (zonesLeft.toFloat() / ZONE_FADE_MS).coerceAtMost(1f))
            // Wakes up once for the fade, then draws every frame of it.
            if (zonesLeft > ZONE_FADE_MS) postInvalidateDelayed(zonesLeft - ZONE_FADE_MS) else postInvalidateOnAnimation()
        }

        val took = SystemClock.uptimeMillis() - started
        if (took > SLOW_FRAME_MS) Log.w(TAG, "Slow page draw: $took ms")
    }

    private fun drawZones(canvas: Canvas, opacity: Float) {
        val w = width.toFloat()
        val h = height.toFloat()
        zoneTextPaint.color = tone.text
        zoneTextPaint.alpha = (255 * opacity).toInt()
        if (touchesOff) {
            // No zones to show: what the keys do, in the middle of the page.
            val step = zoneTextPaint.textSize * 2.4f
            drawLabel(canvas, context.getString(R.string.keys_only_hint_touch), w / 2, h / 2 - step / 2, opacity)
            drawLabel(canvas, context.getString(R.string.keys_only_hint_menu), w / 2, h / 2 + step / 2, opacity)
            return
        }
        // Scrolling: only the menu answers taps, so only the menu is shown.
        val zones = tapZones.of(landscape = w > h).filter { it.action.activeWhen(scrollMode) }
        // In order: where zones overlap, the later one is on top, as it is for taps.
        for (zone in zones) {
            val area = zone.area
            zoneRect.set(area.left * w, area.top * h, area.right * w, area.bottom * h)
            zonePaint.style = Paint.Style.FILL
            zonePaint.color = zone.action.tint
            zonePaint.alpha = (56 * opacity).toInt()
            canvas.drawRoundRect(zoneRect, zoneRadiusPx, zoneRadiusPx, zonePaint)
            zonePaint.style = Paint.Style.STROKE
            zonePaint.alpha = (230 * opacity).toInt()
            canvas.drawRoundRect(zoneRect, zoneRadiusPx, zoneRadiusPx, zonePaint)
        }
        for (zone in zones) {
            val label = when (zone.action) {
                Zone.BACK -> R.string.zone_back
                Zone.FORWARD -> R.string.zone_forward
                Zone.SCROLL -> R.string.zone_scroll
                Zone.MENU, Zone.NONE -> R.string.zone_menu
            }
            val area = zone.area
            drawLabel(canvas, context.getString(label), (area.left + area.right) / 2 * w, (area.top + area.bottom) / 2 * h, opacity)
        }
    }

    /** A zone name centred on ([x], [y]), on a soft patch of the background so it stays legible over the text. */
    private fun drawLabel(canvas: Canvas, text: String, x: Float, centerY: Float, opacity: Float) {
        val padH = zoneTextPaint.textSize * 0.7f
        val padV = zoneTextPaint.textSize * 0.45f
        val half = zoneTextPaint.measureText(text) / 2
        val metrics = zoneTextPaint.fontMetrics
        val y = centerY - (metrics.ascent + metrics.descent) / 2
        labelRect.set(x - half - padH, y + metrics.ascent - padV, x + half + padH, y + metrics.descent + padV)
        labelPaint.color = tone.background
        labelPaint.alpha = (235 * opacity).toInt()
        canvas.drawRoundRect(labelRect, labelRect.height() / 2, labelRect.height() / 2, labelPaint)
        canvas.drawText(text, x, y, zoneTextPaint)
    }

    private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
        return t * t * (3 - 2 * t)
    }

    private companion object {
        const val TAG = "PageView"
        const val SOFT_MS = 150L
        const val GHOST = 0.18f
        const val ZONE_HINT_MS = 3000L
        const val ZONE_FADE_MS = 400L
        const val SLOW_FRAME_MS = 16L
        const val NOTE_REACH_DP = 20f
        const val FLING_SECONDS = 0.35f
        const val FLING_SCREENS = 1.5f
        const val FLING_MS = 550L
        const val GLIDE_MS = 220L
    }
}
