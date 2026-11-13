package app.inkmode.ui

import app.inkmode.Orientation
import android.os.Build
import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.draw.scale
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogWindowProvider
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

val ButtonShape = RoundedCornerShape(12.dp)

/** The exit button, in the menu and at the end of the book. */
val HoldShape = RoundedCornerShape(14.dp)

/** A plain button: ink-filled for the one main action of a screen, outlined otherwise. */
@Composable
fun QuietButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    filled: Boolean = false,
    enabled: Boolean = true,
) {
    val palette = LocalPalette.current
    val shape = ButtonShape
    val container = if (filled) palette.text else Color.Transparent
    val content = when {
        !enabled -> palette.faint
        filled -> palette.background
        else -> palette.text
    }
    Box(
        modifier
            .defaultMinSize(minHeight = 52.dp)
            .clip(shape)
            .background(container, shape)
            .then(if (filled) Modifier else Modifier.border(1.dp, palette.outline, shape))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = Type.sans(TextSize.Body, FontWeight.Medium, content), textAlign = TextAlign.Center)
    }
}

/** A link-like action: muted text, no outline. */
@Composable
fun QuietTextButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, color: Color = LocalPalette.current.muted) {
    Box(
        modifier
            .defaultMinSize(minHeight = 48.dp)
            .clip(ButtonShape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = Type.sans(16.sp, color = color), textAlign = TextAlign.Center)
    }
}

/**
 * One choice of a few (tone, font, margins…). The chosen one, here and in every other choice of the
 * app (orientation tiles, tabs, the current chapter, kinds of zones), is shown one way: a soft fill
 * of [Palette.line] and an outline in ink. [background] replaces the fill where the choice is a colour.
 */
@Composable
fun ChoiceChip(
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    background: Color = Color.Transparent,
    content: @Composable () -> Unit,
) {
    val palette = LocalPalette.current
    val shape = RoundedCornerShape(10.dp)
    Box(
        modifier
            .heightIn(min = 48.dp)
            .clip(shape)
            .background(if (selected && background == Color.Transparent) palette.line else background, shape)
            .border(if (selected) 1.5.dp else 1.dp, if (selected) palette.text else palette.outline, shape)
            .clickable(role = Role.RadioButton, onClick = onClick)
            .semantics { this.selected = selected }
            .padding(horizontal = 6.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) { content() }
}

/** A dialog in the page tone, with a hairline instead of a shadow-heavy card. */
@Composable
fun QuietDialog(onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Dialog(onDismissRequest = onDismiss) {
        // A lighter veil than the platform's: the dialog is a quiet note, not an alarm.
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect { window?.setDimAmount(0.32f) }
        ReaderDialogSurface(content)
    }
}

@Composable
private fun ReaderDialogSurface(content: @Composable ColumnScope.() -> Unit) {
    val palette = LocalPalette.current
    val shape = RoundedCornerShape(20.dp)
    Column(
        Modifier
            .widthIn(max = 420.dp)
            .fillMaxWidth()
            .clip(shape)
            .background(palette.background, shape)
            .border(1.dp, palette.line, shape)
            .padding(start = 24.dp, end = 24.dp, top = 24.dp, bottom = 12.dp),
        content = content,
    )
}

/** The usual message dialog: optional title, text, one or two actions at the bottom right. */
@Composable
fun MessageDialog(
    text: String,
    confirm: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    title: String? = null,
    dismiss: String? = null,
) {
    QuietDialog(onDismiss) {
        if (title != null) {
            Text(title, style = Type.serif(TextSize.Heading, FontWeight.Medium))
            Spacer(Modifier.height(12.dp))
        }
        Text(text, style = Type.sans(TextSize.Body))
        Spacer(Modifier.height(16.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            if (dismiss != null) QuietTextButton(dismiss, onDismiss)
            QuietTextButton(confirm, onConfirm, color = LocalPalette.current.text)
        }
    }
}

/**
 * The exit button: hold it and a bar fills inside it for [holdMillis]; let go early and the bar
 * slides back with nothing happening. Timed by frames rather than an animation, so turning
 * animations off in the system does not turn the hold into a tap.
 */
@Composable
fun HoldButton(
    label: String,
    /** Shown under the button; null when the caller places it itself. */
    hint: String?,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
    holdMillis: Long = 1500,
    /** A second, smaller line inside the button ("hold"); the menu's compact form, outlined in ink. */
    sublabel: String? = null,
) {
    val palette = LocalPalette.current
    // One look wherever the book is left: the menu's, outlined in ink.
    val shape = HoldShape
    val outline = palette.text
    // Strong enough to see the hold going on in every tone, still under the label.
    val holdFill = palette.text.copy(alpha = 0.3f)
    val progress = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    val done by rememberUpdatedState(onDone)
    var finished by remember { mutableStateOf(false) }
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier
                .fillMaxWidth()
                // At least 56: with large system text the two lines need more, and nothing may be cut.
                .heightIn(min = 56.dp)
                .clip(shape)
                .border(1.dp, outline, shape)
                .semantics(mergeDescendants = true) {
                    role = Role.Button
                    // Screen readers cannot hold; they get the action itself, and no hint to hold.
                    onClick(label) {
                        done()
                        true
                    }
                }
                .pointerInput(Unit) {
                    awaitEachGesture {
                        awaitFirstDown().consume()
                        if (finished) return@awaitEachGesture
                        var fill: Job? = null
                        fill = scope.launch {
                            val from = progress.value
                            val start = withFrameNanos { it }
                            while (true) {
                                val elapsed = (withFrameNanos { it } - start) / 1_000_000f
                                val value = (from + elapsed / holdMillis).coerceAtMost(1f)
                                progress.snapTo(value)
                                if (value >= 1f) break
                            }
                            finished = true
                            // A light tick as the hold completes; the system haptics setting decides.
                            view.performHapticFeedback(
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.LONG_PRESS,
                            )
                            done()
                        }
                        // The finger may drift while holding; the hold ends only when it lifts.
                        // Moves are taken here so the screen behind does not read them as a swipe.
                        do {
                            val event = awaitPointerEvent()
                            event.changes.forEach { it.consume() }
                        } while (event.changes.any { it.pressed })
                        if (!finished) {
                            fill.cancel()
                            scope.launch { progress.animateTo(0f, tween(400, easing = FastOutSlowInEasing)) }
                        }
                    }
                },
        ) {
            Box(
                Modifier
                    .matchParentSize()
                    .drawWithContent {
                        drawRect(holdFill, size = Size(size.width * progress.value, size.height))
                    },
            )
            if (sublabel == null) {
                Text(
                    label,
                    Modifier.align(Alignment.Center).padding(vertical = 8.dp),
                    style = Type.sans(17.sp, FontWeight.Medium),
                )
            } else {
                Column(Modifier.align(Alignment.Center).padding(vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(label, style = Type.sans(16.sp, FontWeight.SemiBold), lineHeight = 17.6.sp)
                    Text(sublabel, Modifier.clearAndSetSemantics { }, style = Type.sans(12.sp, color = palette.muted), lineHeight = 14.4.sp)
                }
            }
        }
        if (hint != null) {
            Spacer(Modifier.height(6.dp))
            HoldHint(hint)
        }
    }
}

/** "Hold to exit": for sight only, screen readers get the action itself. */
@Composable
fun HoldHint(hint: String, modifier: Modifier = Modifier) {
    Text(hint, modifier.clearAndSetSemantics { }, style = Type.sans(14.sp, color = LocalPalette.current.muted), textAlign = TextAlign.Center)
}

/** Glyphs drawn with lines, so no icon font or icon library is needed. */
enum class Glyph { PLUS, BACK, MINUS, CLOSE, FORWARD, MENU, TRASH, RESET, TURN, DONE, SCROLL, CHEVRON, SETTINGS }

@Composable
fun GlyphButton(glyph: Glyph, description: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, size: Dp = 48.dp, mirrorInRtl: Boolean = true) {
    val palette = LocalPalette.current
    Box(
        modifier
            .size(size)
            .clip(RoundedCornerShape(size / 2))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        GlyphIcon(glyph, if (enabled) palette.text else palette.faint, mirrorInRtl = mirrorInRtl)
    }
}

/** Glyphs that point along the line of reading: in a right-to-left interface they point the other way. */
private val directional = setOf(Glyph.BACK, Glyph.FORWARD, Glyph.CHEVRON)

/**
 * A [Glyph] alone, 18 dp, for buttons that draw their own background.
 * [mirrorInRtl] is off where the arrow means the book's direction, not the interface's (tap zones, pages).
 */
@Composable
fun GlyphIcon(glyph: Glyph, color: Color, modifier: Modifier = Modifier, mirrorInRtl: Boolean = true) {
    val mirror = mirrorInRtl && glyph in directional && LocalLayoutDirection.current == LayoutDirection.Rtl
    Canvas(modifier.size(18.dp).then(if (mirror) Modifier.scale(scaleX = -1f, scaleY = 1f) else Modifier)) {
        val w = size.width
        val h = size.height
        val stroke = 1.8.dp.toPx()
        fun line(x0: Float, y0: Float, x1: Float, y1: Float) =
            drawLine(color, Offset(w * x0, h * y0), Offset(w * x1, h * y1), stroke, StrokeCap.Round)
        when (glyph) {
            Glyph.PLUS -> {
                line(0.5f, 0f, 0.5f, 1f)
                line(0f, 0.5f, 1f, 0.5f)
            }
            Glyph.MINUS -> line(0f, 0.5f, 1f, 0.5f)
            Glyph.CLOSE -> {
                line(0.15f, 0.15f, 0.85f, 0.85f)
                line(0.85f, 0.15f, 0.15f, 0.85f)
            }
            Glyph.BACK -> {
                line(0.1f, 0.5f, 0.9f, 0.5f)
                line(0.1f, 0.5f, 0.45f, 0.15f)
                line(0.1f, 0.5f, 0.45f, 0.85f)
            }
            Glyph.FORWARD -> {
                line(0.1f, 0.5f, 0.9f, 0.5f)
                line(0.9f, 0.5f, 0.55f, 0.15f)
                line(0.9f, 0.5f, 0.55f, 0.85f)
            }
            Glyph.SCROLL -> {
                // Up and down along one line.
                line(0.5f, 0.05f, 0.5f, 0.95f)
                line(0.28f, 0.27f, 0.5f, 0.05f)
                line(0.72f, 0.27f, 0.5f, 0.05f)
                line(0.28f, 0.73f, 0.5f, 0.95f)
                line(0.72f, 0.73f, 0.5f, 0.95f)
            }
            Glyph.MENU -> {
                line(0.1f, 0.2f, 0.9f, 0.2f)
                line(0.1f, 0.5f, 0.9f, 0.5f)
                line(0.1f, 0.8f, 0.9f, 0.8f)
            }
            Glyph.TRASH -> {
                line(0.05f, 0.2f, 0.95f, 0.2f)
                line(0.38f, 0.05f, 0.62f, 0.05f)
                line(0.18f, 0.2f, 0.25f, 0.95f)
                line(0.25f, 0.95f, 0.75f, 0.95f)
                line(0.75f, 0.95f, 0.82f, 0.2f)
            }
            Glyph.RESET -> {
                // A circle almost closed, its arrow at the top: back to how it was.
                drawArc(color, -60f, 300f, false, Offset(w * 0.08f, h * 0.08f), Size(w * 0.84f, h * 0.84f), style = Stroke(stroke, cap = StrokeCap.Round))
                line(0.71f, 0.14f, 0.74f, 0.4f)
                line(0.71f, 0.14f, 0.96f, 0.08f)
            }
            Glyph.TURN -> {
                // A tall phone and an arrow turning it on its side.
                drawRoundRect(color, Offset(w * 0.08f, h * 0.3f), Size(w * 0.4f, h * 0.65f), CornerRadius(2.dp.toPx()), style = Stroke(stroke))
                drawArc(color, -90f, 90f, false, Offset(w * 0.3f, h * 0.05f), Size(w * 0.6f, h * 0.6f), style = Stroke(stroke, cap = StrokeCap.Round))
                line(0.9f, 0.35f, 0.75f, 0.22f)
                line(0.9f, 0.35f, 0.99f, 0.18f)
            }
            Glyph.CHEVRON -> {
                // A row that leads somewhere: a small angle, lighter than an arrow.
                line(0.38f, 0.18f, 0.7f, 0.5f)
                line(0.7f, 0.5f, 0.38f, 0.82f)
            }
            Glyph.SETTINGS -> {
                // Three sliders, each knob set at its own place: the settings, not one more action.
                val r = 0.13f
                for ((y, x) in listOf(0.16f to 0.3f, 0.5f to 0.7f, 0.84f to 0.42f)) {
                    line(0.02f, y, x - r, y)
                    line(x + r, y, 0.98f, y)
                    drawCircle(color, w * r, Offset(w * x, h * y), style = Stroke(stroke))
                }
            }
            Glyph.DONE -> {
                line(0.05f, 0.55f, 0.38f, 0.85f)
                line(0.38f, 0.85f, 0.95f, 0.15f)
            }
        }
    }
}

/**
 * One way to hold the screen, as a choice: the tile is the screen as it stands now, and the letter
 * A in its middle is turned the way the text will stand once this way is chosen. The chosen tile is
 * filled, and its A is always upright, since the screen has already turned.
 */
@Composable
fun OrientationChoice(orientation: Orientation, current: Orientation, onClick: () -> Unit) {
    val palette = LocalPalette.current
    val selected = orientation == current
    val shape = RoundedCornerShape(6.dp)
    val description = stringResource(orientation.label)
    // Landscape turns the phone a quarter left, so the text's top lies along its right edge.
    val turn = orientation.turn - current.turn
    val sideways = current.wide
    Box(
        Modifier
            .size(width = if (sideways) 60.dp else 48.dp, height = if (sideways) 48.dp else 64.dp)
            .clip(shape)
            // Chosen as every choice is: the soft fill and an ink outline; the A stays upright in it.
            .background(if (selected) palette.line else Color.Transparent)
            .border(if (selected) 1.5.dp else 1.dp, if (selected) palette.text else palette.outline, shape)
            .clickable(role = Role.RadioButton, onClick = onClick)
            .semantics {
                this.selected = selected
                contentDescription = description
            },
        contentAlignment = Alignment.Center,
    ) {
        // Drawn, not typed: a font centres the line, not the capital, so a typed A sits low and drifts when turned.
        val ink = palette.text
        Canvas(Modifier.size(26.dp).rotate(turn)) {
            val w = size.width
            val h = size.height
            val stroke = 2.5.dp.toPx()
            val apex = Offset(w / 2, h * 0.1f)
            drawLine(ink, apex, Offset(w * 0.16f, h * 0.9f), stroke, StrokeCap.Round)
            drawLine(ink, apex, Offset(w * 0.84f, h * 0.9f), stroke, StrokeCap.Round)
            drawLine(ink, Offset(w * 0.3f, h * 0.6f), Offset(w * 0.7f, h * 0.6f), stroke, StrokeCap.Round)
        }
    }
}

private val Orientation.turn: Float
    get() = when (this) {
        Orientation.PORTRAIT -> 0f
        Orientation.LANDSCAPE -> 90f
        Orientation.REVERSE_PORTRAIT -> 180f
        Orientation.REVERSE_LANDSCAPE -> -90f
    }

/** A thin rule between rows. */
@Composable
fun Hairline(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(1.dp).background(LocalPalette.current.line))
}

/**
 * Soft ends on a scrolling area, only on a side with more to scroll: a row cut by the edge fades
 * out instead of leaving slivers of glyphs against the status bar or a footer. Put it before the
 * scroll modifier, so the fade stays on the viewport.
 */
fun Modifier.fadingEdges(state: ScrollableState, length: Dp = 28.dp): Modifier =
    graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            val fade = length.toPx().coerceAtMost(size.height / 3)
            if (state.canScrollBackward) {
                drawRect(Brush.verticalGradient(listOf(Color.Transparent, Color.Black), 0f, fade), size = Size(size.width, fade), blendMode = BlendMode.DstIn)
            }
            if (state.canScrollForward) {
                val top = size.height - fade
                drawRect(
                    Brush.verticalGradient(listOf(Color.Black, Color.Transparent), top, size.height),
                    topLeft = Offset(0f, top),
                    size = Size(size.width, fade),
                    blendMode = BlendMode.DstIn,
                )
            }
        }
