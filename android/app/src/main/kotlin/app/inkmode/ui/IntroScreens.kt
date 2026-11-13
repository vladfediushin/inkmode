package app.inkmode.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.inkmode.ButtonCheck
import app.inkmode.R
import app.inkmode.TapZone
import app.inkmode.VolumeButton
import app.inkmode.Zone

/** The intro's three steps, for the marks at the top. */
private const val INTRO_STEPS = 3

/**
 * A screen of the intro: the step marks (and Skip on the first), a content part that scrolls when
 * large text makes it tall, and the buttons kept at the bottom, the main one last, under the thumb.
 */
@Composable
private fun IntroFrame(
    step: Int?,
    onSkip: (() -> Unit)? = null,
    buttons: @Composable ColumnScope.() -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val palette = LocalPalette.current
    Box(
        Modifier
            .fillMaxSize()
            .background(palette.background)
            .windowInsetsPadding(WindowInsets.safeDrawing),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(Modifier.widthIn(max = 460.dp).fillMaxWidth().padding(horizontal = 32.dp)) {
            Row(Modifier.fillMaxWidth().height(56.dp), verticalAlignment = Alignment.CenterVertically) {
                if (step != null) StepMarks(step)
                Spacer(Modifier.weight(1f))
                if (onSkip != null) QuietTextButton(stringResource(R.string.intro_skip), onSkip)
            }
            val scroll = rememberScrollState()
            Column(Modifier.weight(1f).fadingEdges(scroll).verticalScroll(scroll).padding(top = 8.dp, bottom = 16.dp), content = content)
            Column(Modifier.fillMaxWidth().padding(bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = buttons)
        }
    }
}

/** Where we are, not how much is left: the current step a longer mark. */
@Composable
private fun StepMarks(step: Int) {
    val palette = LocalPalette.current
    val description = stringResource(R.string.intro_step, step, INTRO_STEPS)
    Row(Modifier.semantics { contentDescription = description }, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (i in 1..INTRO_STEPS) {
            val color = when {
                i == step -> palette.text
                i < step -> palette.outline
                else -> palette.line
            }
            Box(Modifier.size(width = if (i == step) 18.dp else 6.dp, height = 4.dp).clip(CircleShape).background(color))
        }
    }
}

@Composable
private fun IntroTitle(text: String) {
    Text(text, Modifier.semantics { heading() }, style = Type.serif(TextSize.Hero, FontWeight.Medium))
}

@Composable
private fun IntroText(text: String, top: Int = 14) {
    Text(text, Modifier.padding(top = top.dp), style = Type.sans(TextSize.Body, color = LocalPalette.current.textSoft))
}

@Composable
private fun IntroNote(text: String, top: Int = 12) {
    Text(text, Modifier.padding(top = top.dp), style = Type.sans(TextSize.Secondary, color = LocalPalette.current.muted))
}

@Composable
private fun MainButton(text: String, onClick: () -> Unit) {
    QuietButton(text, onClick, Modifier.fillMaxWidth(), filled = true)
}

@Composable
private fun SecondButton(text: String, onClick: () -> Unit) {
    QuietTextButton(text, onClick, Modifier.fillMaxWidth())
}

// --- 1. What the app is ---

@Composable
fun IntroOverview(onNext: () -> Unit, onSkip: () -> Unit) {
    val palette = LocalPalette.current
    IntroFrame(
        step = 1,
        onSkip = onSkip,
        buttons = {
            Text(
                stringResource(R.string.intro_no_nagging),
                Modifier.fillMaxWidth().padding(bottom = 8.dp),
                style = Type.sans(TextSize.Secondary, color = palette.muted),
                textAlign = TextAlign.Center,
            )
            MainButton(stringResource(R.string.intro_next), onNext)
        },
    ) {
        Box(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 24.dp), contentAlignment = Alignment.Center) {
            QuietPhonePicture(Modifier.size(200.dp, 180.dp))
        }
        IntroTitle(stringResource(R.string.intro_title))
        IntroText(stringResource(R.string.intro_text))
        Spacer(Modifier.height(24.dp))
        val exit = stringResource(R.string.menu_exit)
        Point(Mark.SILENCE, stringResource(R.string.intro_silence_label), stringResource(R.string.intro_silence_text))
        Point(Mark.PAGE, stringResource(R.string.intro_page_label), stringResource(R.string.intro_page_text))
        Point(Mark.HOLD, stringResource(R.string.intro_exit_label), stringResource(R.string.intro_exit_text, exit))
    }
}

private enum class Mark { SILENCE, PAGE, HOLD }

/** One thing the app does: a small drawn mark, a word in bold, a sentence. */
@Composable
private fun Point(mark: Mark, label: String, text: String) {
    val palette = LocalPalette.current
    Row(Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
        PointMark(mark, palette.text, Modifier.padding(top = 2.dp).size(22.dp))
        Spacer(Modifier.width(14.dp))
        Text(
            buildAnnotatedString {
                withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = palette.text)) { append(label) }
                append(' ')
                append(text)
            },
            style = Type.sans(16.sp, color = palette.textSoft),
        )
    }
}

@Composable
private fun PointMark(mark: Mark, color: Color, modifier: Modifier) {
    Canvas(modifier) {
        val w = size.width
        val stroke = Stroke(1.6.dp.toPx(), cap = StrokeCap.Round)
        fun line(x0: Float, y0: Float, x1: Float, y1: Float) =
            drawLine(color, Offset(w * x0, w * y0), Offset(w * x1, w * y1), 1.6.dp.toPx(), StrokeCap.Round)
        when (mark) {
            Mark.SILENCE -> {
                // A bell, struck through.
                drawArc(color, 180f, 180f, false, Offset(w * 0.25f, w * 0.12f), Size(w * 0.5f, w * 0.5f), style = stroke)
                line(0.25f, 0.37f, 0.25f, 0.62f)
                line(0.75f, 0.37f, 0.75f, 0.62f)
                line(0.14f, 0.72f, 0.86f, 0.72f)
                line(0.25f, 0.62f, 0.14f, 0.72f)
                line(0.75f, 0.62f, 0.86f, 0.72f)
                line(0.42f, 0.86f, 0.58f, 0.86f)
                line(0.1f, 0.1f, 0.9f, 0.9f)
            }
            Mark.PAGE -> {
                drawRoundRect(color, Offset(w * 0.21f, w * 0.1f), Size(w * 0.58f, w * 0.8f), CornerRadius(w * 0.1f), style = stroke)
                line(0.35f, 0.3f, 0.65f, 0.3f)
                line(0.35f, 0.45f, 0.65f, 0.45f)
                line(0.35f, 0.6f, 0.53f, 0.6f)
            }
            Mark.HOLD -> {
                // A held button, its bar part filled.
                drawRoundRect(color, Offset(w * 0.12f, w * 0.33f), Size(w * 0.76f, w * 0.34f), CornerRadius(w * 0.17f), style = stroke)
                line(0.29f, 0.5f, 0.54f, 0.5f)
            }
        }
    }
}

/** Notifications drifting away from a phone that shows only a page and its two corners. */
@Composable
private fun QuietPhonePicture(modifier: Modifier) {
    val palette = LocalPalette.current
    Canvas(modifier) {
        val unit = size.width / 200f
        fun pill(x: Float, y: Float, width: Float, angle: Float, alpha: Float) {
            rotate(angle, Offset((x + width / 2) * unit, (y + 13) * unit)) {
                drawRoundRect(palette.surface.copy(alpha = alpha), Offset(x * unit, y * unit), Size(width * unit, 26 * unit), CornerRadius(8 * unit))
                drawRoundRect(palette.line.copy(alpha = alpha), Offset(x * unit, y * unit), Size(width * unit, 26 * unit), CornerRadius(8 * unit), style = Stroke(unit))
            }
        }
        pill(4f, 6f, 120f, -8f, 0.45f)
        pill(96f, 22f, 104f, 7f, 0.3f)
        val left = 50 * unit
        val top = 34 * unit
        drawRoundRect(palette.background, Offset(left, top), Size(100 * unit, 146 * unit), CornerRadius(16 * unit))
        drawRoundRect(palette.outline, Offset(left, top), Size(100 * unit, 146 * unit), CornerRadius(16 * unit), style = Stroke(1.5f * unit))
        textLines(Offset(left + 12 * unit, top + 18 * unit), 76 * unit, 7, 7 * unit, 3 * unit, palette.faint, 0)
        zone(Zone.BACK, Offset(left + 6 * unit, top + 110 * unit), Size(28 * unit, 30 * unit), unit)
        zone(Zone.FORWARD, Offset(left + 66 * unit, top + 110 * unit), Size(28 * unit, 30 * unit), unit)
    }
}

private fun DrawScope.zone(kind: Zone, topLeft: Offset, size: Size, unit: Float) {
    val tint = Color(kind.tint)
    drawRoundRect(tint.copy(alpha = 0.24f), topLeft, size, CornerRadius(6 * unit))
    drawRoundRect(tint.copy(alpha = 0.7f), topLeft, size, CornerRadius(6 * unit), style = Stroke(unit))
}

/** Grey bars for lines of text; [seed] shifts their lengths, so a turned page looks another. */
private fun DrawScope.textLines(start: Offset, width: Float, count: Int, gap: Float, thickness: Float, color: Color, seed: Int) {
    val lengths = floatArrayOf(1f, 0.92f, 1f, 0.7f, 1f, 0.84f, 0.96f, 0.62f, 1f, 0.88f)
    for (i in 0 until count) {
        val y = start.y + i * (gap + thickness)
        val length = lengths[(i + seed * 3) % lengths.size]
        drawLine(color, Offset(start.x, y), Offset(start.x + width * length, y), thickness, StrokeCap.Round)
    }
}

// --- 2. The volume buttons ---

/**
 * The check of the volume buttons: the first one pressed goes forward, the other back, then both
 * together. [fromSettings]: the same check alone, ended with Done, without the intro's marks.
 */
@Composable
fun ButtonsScreen(
    check: ButtonCheck,
    fromSettings: Boolean,
    onNext: () -> Unit,
    onSkip: () -> Unit,
    onSkipBoth: () -> Unit,
) {
    val stage = check.stage
    IntroFrame(
        step = if (fromSettings) null else 2,
        buttons = {
            when (stage) {
                ButtonCheck.Stage.FORWARD, ButtonCheck.Stage.BACK -> SecondButton(stringResource(R.string.buttons_skip), onSkip)
                ButtonCheck.Stage.BOTH -> SecondButton(stringResource(R.string.buttons_skip_both), onSkipBoth)
                ButtonCheck.Stage.DONE -> MainButton(stringResource(if (fromSettings) R.string.buttons_done else R.string.intro_next), onNext)
            }
        },
    ) {
        // Tall enough for the longest of its texts, so the picture below does not jump as they change.
        Column(Modifier.heightIn(min = 190.dp).semantics { liveRegion = LiveRegionMode.Polite }) {
            when {
                stage != ButtonCheck.Stage.DONE -> {
                    IntroTitle(stringResource(R.string.buttons_title))
                    IntroText(
                        stringResource(
                            when (stage) {
                                ButtonCheck.Stage.FORWARD -> R.string.buttons_forward_text
                                ButtonCheck.Stage.BACK -> R.string.buttons_back_text
                                else -> R.string.buttons_both_text
                            },
                        ),
                    )
                }
                check.both == ButtonCheck.Both.WORK -> {
                    IntroTitle(stringResource(R.string.buttons_ready_title))
                    IntroText(stringResource(R.string.buttons_ready_text))
                    if (!fromSettings) IntroNote(stringResource(R.string.buttons_ready_where, stringResource(R.string.settings_keys_only)), top = 10)
                }
                else -> {
                    IntroTitle(stringResource(R.string.buttons_work_title))
                    IntroText(stringResource(R.string.buttons_work_text))
                }
            }
        }
        Box(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 24.dp), contentAlignment = Alignment.Center) {
            ButtonsPhone(check)
        }
        CheckRows(check)
        if (check.sameButton && stage == ButtonCheck.Stage.BACK) {
            Text(
                stringResource(R.string.buttons_same),
                Modifier.padding(top = 12.dp).semantics { liveRegion = LiveRegionMode.Polite },
                style = Type.sans(TextSize.Secondary, FontWeight.Medium),
            )
        }
    }
}

/** A phone from the front, its volume buttons on the right edge: up above, down below, as on most phones. */
@Composable
private fun ButtonsPhone(check: ButtonCheck) {
    val palette = LocalPalette.current
    val description = stringResource(R.string.buttons_picture, check.page)
    val pulse by rememberInfiniteTransition(label = "buttons").animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(800, easing = LinearEasing), RepeatMode.Reverse),
        label = "pulse",
    )
    val waiting = check.stage != ButtonCheck.Stage.DONE
    fun tintOf(button: VolumeButton): Color? = when (button) {
        check.forward -> Color(Zone.FORWARD.tint)
        check.back -> Color(Zone.BACK.tint)
        else -> null
    }
    Box(Modifier.size(160.dp, 260.dp).semantics { contentDescription = description }) {
        Box(
            Modifier
                .size(146.dp, 260.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(palette.background)
                .border(1.5.dp, palette.outline, RoundedCornerShape(24.dp)),
        ) {
            // The soft refresh of the book: the old page fades out as the new one comes.
            AnimatedContent(
                targetState = check.page,
                transitionSpec = { fadeIn(tween(150)) togetherWith fadeOut(tween(150)) },
                label = "page",
            ) { page ->
                Box(Modifier.fillMaxSize()) {
                    Canvas(Modifier.fillMaxSize().padding(start = 18.dp, end = 18.dp, top = 26.dp)) {
                        textLines(Offset.Zero, size.width, 9, 9.dp.toPx(), 4.dp.toPx(), palette.faint, page)
                    }
                    Text(
                        page.toString(),
                        Modifier.align(Alignment.BottomCenter).padding(bottom = 18.dp),
                        style = Type.serif(TextSize.Secondary, color = palette.muted),
                    )
                }
            }
        }
        for (button in VolumeButton.entries) {
            val tint = tintOf(button)
            // Still to be chosen: both pulse until one is forward, then the other one until it is back.
            val open = waiting && tint == null && check.stage != ButtonCheck.Stage.BOTH
            val color = when {
                tint != null -> tint
                open -> Color(Zone.MENU.tint).copy(alpha = pulse)
                else -> palette.line
            }
            val bothPulse = check.stage == ButtonCheck.Stage.BOTH
            Box(
                Modifier
                    .offset(x = 146.dp, y = if (button == VolumeButton.UP) 64.dp else 116.dp)
                    .size(7.dp, 44.dp)
                    .clip(RoundedCornerShape(topEnd = 4.dp, bottomEnd = 4.dp))
                    .background(if (bothPulse && tint != null) tint.copy(alpha = 0.4f + 0.6f * pulse) else color),
            )
        }
    }
}

private enum class RowState { LATER, NOW, DONE }

@Composable
private fun CheckRows(check: ButtonCheck) {
    val stage = check.stage
    fun name(button: VolumeButton?) = when (button) {
        VolumeButton.UP -> R.string.buttons_volume_up
        VolumeButton.DOWN -> R.string.buttons_volume_down
        null -> null
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        CheckRow(
            stringResource(R.string.buttons_row_forward),
            Color(Zone.FORWARD.tint),
            if (check.forward != null) RowState.DONE else RowState.NOW,
            name(check.forward)?.let { stringResource(it) } ?: stringResource(R.string.buttons_press_forward),
        )
        CheckRow(
            stringResource(R.string.buttons_row_back),
            Color(Zone.BACK.tint),
            when {
                check.back != null -> RowState.DONE
                stage == ButtonCheck.Stage.BACK -> RowState.NOW
                else -> RowState.LATER
            },
            name(check.back)?.let { stringResource(it) } ?: stringResource(
                if (stage == ButtonCheck.Stage.BACK) R.string.buttons_press_back else R.string.buttons_later,
            ),
        )
        CheckRow(
            stringResource(R.string.buttons_row_menu),
            Color(Zone.MENU.tint),
            when {
                check.both == ButtonCheck.Both.WORK -> RowState.DONE
                stage == ButtonCheck.Stage.BOTH -> RowState.NOW
                else -> RowState.LATER
            },
            stringResource(
                when {
                    check.both == ButtonCheck.Both.WORK -> R.string.buttons_both
                    check.both == ButtonCheck.Both.SKIPPED -> R.string.buttons_menu_by_touch
                    stage == ButtonCheck.Stage.BOTH -> R.string.buttons_press_both
                    else -> R.string.buttons_later
                },
            ),
        )
    }
}

/** One thing the buttons do: still to come (faint), being checked (outlined), checked (filled, a tick). */
@Composable
private fun CheckRow(label: String, tint: Color, state: RowState, value: String) {
    val palette = LocalPalette.current
    val shape = RoundedCornerShape(12.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .clip(shape)
            .background(if (state == RowState.DONE) palette.surface else Color.Transparent)
            .border(1.dp, if (state == RowState.LATER) palette.line else palette.outline, shape)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(10.dp).clip(RoundedCornerShape(3.dp)).background(if (state == RowState.LATER) tint.copy(alpha = 0.4f) else tint))
        Spacer(Modifier.width(10.dp))
        Text(label, style = Type.sans(16.sp, FontWeight.Medium, if (state == RowState.LATER) palette.muted else palette.text))
        Spacer(Modifier.weight(1f).widthIn(min = 12.dp))
        Text(
            value,
            style = Type.sans(16.sp, color = if (state == RowState.DONE) palette.text else palette.muted),
            textAlign = TextAlign.End,
        )
        if (state == RowState.DONE) {
            Spacer(Modifier.width(8.dp))
            GlyphIcon(Glyph.DONE, palette.text, Modifier.size(14.dp))
        }
    }
}

/** "Not working? Skip": the buttons are off, pages turn by taps; the real zones are shown. */
@Composable
fun ButtonsSkippedScreen(zones: List<TapZone>, fromSettings: Boolean, onNext: () -> Unit, onRetry: () -> Unit) {
    IntroFrame(
        step = if (fromSettings) null else 2,
        buttons = {
            SecondButton(stringResource(R.string.buttons_try_again), onRetry)
            MainButton(stringResource(if (fromSettings) R.string.buttons_done else R.string.intro_next), onNext)
        },
    ) {
        IntroTitle(stringResource(R.string.buttons_skipped_title))
        IntroText(stringResource(R.string.buttons_skipped_text))
        Box(Modifier.fillMaxWidth().padding(vertical = 28.dp), contentAlignment = Alignment.Center) {
            ZonesPicture(zones, Modifier.size(width = 140.dp, height = 240.dp))
        }
        IntroNote(stringResource(R.string.buttons_skipped_why), top = 0)
    }
}

// --- 3. Do Not Disturb access ---

@Composable
fun IntroSilence(retry: Boolean, pageIsOurs: Boolean, onAllow: () -> Unit, onWithout: () -> Unit) {
    val palette = LocalPalette.current
    val app = stringResource(R.string.app_name)
    IntroFrame(
        step = 3,
        buttons = {
            if (retry) {
                Text(
                    stringResource(R.string.intro_silence_later),
                    Modifier.fillMaxWidth(),
                    style = Type.sans(TextSize.Label, color = palette.muted),
                    textAlign = TextAlign.Center,
                )
            }
            SecondButton(stringResource(R.string.permission_skip), onWithout)
            MainButton(stringResource(if (retry) R.string.permission_retry else R.string.permission_allow), onAllow)
        },
    ) {
        IntroTitle(stringResource(R.string.intro_silence_title))
        IntroText(stringResource(R.string.intro_silence_body))
        if (retry) {
            // Back from the system page without access: said plainly, without blame.
            Row(
                Modifier
                    .padding(top = 24.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(palette.surface)
                    .border(1.dp, palette.line, RoundedCornerShape(14.dp))
                    .padding(horizontal = 16.dp, vertical = 14.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
            ) {
                Text(stringResource(R.string.intro_silence_denied), style = Type.sans(TextSize.Body, FontWeight.Medium))
            }
            IntroText(stringResource(R.string.intro_silence_where, app))
        } else {
            IntroText(stringResource(R.string.intro_silence_once), top = 10)
            Text(
                stringResource(R.string.intro_silence_next_screen).uppercase(),
                Modifier.padding(top = 28.dp),
                style = Type.sans(TextSize.Caption, FontWeight.SemiBold, palette.muted),
            )
            AccessListPicture(app, alone = pageIsOurs)
            Text(
                stringResource(if (pageIsOurs) R.string.intro_silence_switch else R.string.intro_silence_find, app),
                Modifier.padding(top = 12.dp),
                style = Type.sans(16.sp),
            )
        }
    }
}

/**
 * The system page of access, sketched, its switch still off: the app's own page ([alone], from
 * Android 15 on), or the list of apps with ours in the middle.
 */
@Composable
private fun AccessListPicture(app: String, alone: Boolean) {
    val palette = LocalPalette.current
    Column(
        Modifier
            .padding(top = 10.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(palette.surface)
            .border(1.dp, palette.line, RoundedCornerShape(16.dp))
            .padding(vertical = 6.dp),
    ) {
        if (!alone) OtherApp(0.5f)
        Row(
            Modifier
                .padding(horizontal = 6.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(palette.background)
                .border(1.5.dp, Color(Zone.MENU.tint), RoundedCornerShape(12.dp))
                .padding(horizontal = 10.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AppIcon(28.dp)
            Spacer(Modifier.width(12.dp))
            Text(app, Modifier.weight(1f), style = Type.sans(16.sp, FontWeight.Medium))
            SwitchSketch(palette.muted)
        }
        if (!alone) OtherApp(0.38f)
    }
}

/**
 * The launcher icon as the system lists show it: the adaptive icon's layers in a circle.
 * painterResource can't load an adaptive-icon mipmap, so the background color and the foreground
 * vector are drawn here; the foreground is 108 units of which the middle 72 show.
 */
@Composable
private fun AppIcon(size: Dp) {
    Box(
        Modifier.size(size).clip(CircleShape).background(colorResource(R.color.brand_orange)),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            painterResource(R.drawable.ic_launcher_foreground),
            contentDescription = null,
            modifier = Modifier.requiredSize(size * 1.5f),
        )
    }
}

@Composable
private fun OtherApp(nameWidth: Float) {
    val palette = LocalPalette.current
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(28.dp).clip(RoundedCornerShape(8.dp)).background(palette.line))
        Spacer(Modifier.width(12.dp))
        Box(Modifier.weight(1f)) {
            Box(Modifier.fillMaxWidth(nameWidth).height(8.dp).clip(CircleShape).background(palette.line))
        }
        SwitchSketch(palette.line)
    }
}

@Composable
private fun SwitchSketch(color: Color) {
    Box(Modifier.size(36.dp, 20.dp).border(1.5.dp, color, CircleShape).padding(3.dp)) {
        Box(Modifier.size(12.dp).clip(CircleShape).background(color))
    }
}

/**
 * Access given: what it means, then the first books: a file, or a folder whose books join the
 * library by themselves; or the book that came from another app.
 */
@Composable
fun IntroDone(openBook: Boolean, onAddBook: () -> Unit, onAddFolder: () -> Unit, onOpenBook: () -> Unit) {
    val palette = LocalPalette.current
    IntroFrame(
        step = 3,
        buttons = {
            if (openBook) {
                MainButton(stringResource(R.string.intro_open_book), onOpenBook)
            } else {
                SecondButton(stringResource(R.string.settings_folder_add), onAddFolder)
                MainButton(stringResource(R.string.intro_add_book), onAddBook)
            }
        },
    ) {
        Column(Modifier.fillMaxWidth().padding(top = 96.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.size(64.dp).border(1.5.dp, palette.text, CircleShape), contentAlignment = Alignment.Center) {
                GlyphIcon(Glyph.DONE, palette.text, Modifier.size(26.dp))
            }
            Spacer(Modifier.height(26.dp))
            Text(stringResource(R.string.intro_done_title), Modifier.semantics { heading() }, style = Type.serif(TextSize.Hero, FontWeight.Medium))
            Text(
                stringResource(R.string.intro_done_text, stringResource(R.string.menu_exit)),
                Modifier.padding(top = 14.dp).widthIn(max = 300.dp),
                style = Type.sans(TextSize.Body, color = palette.textSoft),
                textAlign = TextAlign.Center,
            )
        }
    }
}
