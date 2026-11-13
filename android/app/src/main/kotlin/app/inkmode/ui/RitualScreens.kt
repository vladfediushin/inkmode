package app.inkmode.ui

import android.content.res.Resources
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.inkmode.R
import app.inkmode.RITUAL_TEXT_FADE_MS
import app.inkmode.mode.R as ModeR
import app.inkmode.Ritual
import app.inkmode.RitualLine
import kotlin.time.Duration

/**
 * The veil of the rituals: the screen sinks into the tone's background, a line or two at the
 * centre, then whatever is underneath appears. The lines show only on the opaque veil, never over
 * the screen behind it: they come once it has covered everything and go before it lifts. Every
 * touch lands on the veil and does nothing.
 */
@Composable
fun RitualOverlay(ritual: Ritual, onCovered: (id: Int) -> Unit) {
    val palette = LocalPalette.current
    val alpha = remember(ritual.id) { Animatable(if (ritual.fadeInMillis == 0) 1f else 0f) }
    val textAlpha = remember(ritual.id) { Animatable(0f) }
    // The exit ritual decides its lines only once the veil is up: they fade in when they arrive.
    LaunchedEffect(ritual.id, ritual.visible, ritual.lines.isEmpty()) {
        if (ritual.visible) {
            alpha.animateTo(1f, tween(ritual.fadeInMillis, easing = LinearEasing))
            onCovered(ritual.id)
            if (ritual.lines.isEmpty()) textAlpha.snapTo(0f) else textAlpha.animateTo(1f, tween(RITUAL_TEXT_FADE_MS, easing = LinearEasing))
        } else {
            if (textAlpha.value > 0f) textAlpha.animateTo(0f, tween(RITUAL_TEXT_FADE_MS, easing = LinearEasing))
            alpha.animateTo(0f, tween(ritual.fadeOutMillis, easing = FastOutSlowInEasing))
        }
    }
    val resources = LocalResources.current
    Box(
        Modifier
            .fillMaxSize()
            .graphicsLayer { this.alpha = alpha.value }
            .background(palette.background)
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) awaitPointerEvent().changes.forEach { it.consume() }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(horizontal = 40.dp).graphicsLayer { this.alpha = textAlpha.value },
        ) {
            ritual.lines.forEachIndexed { index, line ->
                if (index > 0) Spacer(Modifier.height(10.dp))
                Text(
                    ritualText(resources, line),
                    // Balanced lines, so a sentence does not leave one word alone on the second.
                    style = Type.serif(19.sp, color = palette.text.copy(alpha = 0.82f)).copy(lineBreak = LineBreak.Heading),
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

fun ritualText(resources: Resources, line: RitualLine): String = when (line) {
    RitualLine.SilenceOn -> resources.getString(R.string.ritual_silence_on)
    RitualLine.SilenceBackOn -> resources.getString(R.string.ritual_silence_back)
    RitualLine.SilenceStillOn -> resources.getString(R.string.ritual_silence_still_on, resources.getString(ModeR.string.reading_mode_name))
    is RitualLine.ReadFor -> resources.getString(R.string.ritual_read_for, readingTime(resources, line.time))
}

/** "24 minutes", "1 hour 5 minutes", with the plural rules of the locale. */
fun readingTime(resources: Resources, time: Duration): String {
    val totalMinutes = ((time.inWholeSeconds + 30) / 60).toInt().coerceAtLeast(1)
    val hours = totalMinutes / 60
    val minutes = totalMinutes % 60
    val hoursText = resources.getQuantityString(R.plurals.duration_hours, hours, hours)
    val minutesText = resources.getQuantityString(R.plurals.duration_minutes, minutes, minutes)
    return when {
        hours == 0 -> resources.getQuantityString(R.plurals.duration_minutes, totalMinutes, totalMinutes)
        minutes == 0 -> hoursText
        else -> resources.getString(R.string.duration_hours_minutes, hoursText, minutesText)
    }
}

/** First entry only: why the app asks for Do Not Disturb access. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PermissionScreen(onAllow: () -> Unit, onSkip: () -> Unit, retry: Boolean = false) {
    val palette = LocalPalette.current
    Box(
        Modifier
            .fillMaxSize()
            .background(palette.background)
            .windowInsetsPadding(WindowInsets.systemBarsIgnoringVisibility)
            .padding(horizontal = 32.dp),
        contentAlignment = Alignment.Center,
    ) {
        // Scrolls when large system text or a long title make it taller than the screen.
        Column(
            Modifier.widthIn(max = 460.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 24.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            Text(stringResource(R.string.permission_title), style = Type.serif(TextSize.Hero, FontWeight.Medium))
            Spacer(Modifier.height(18.dp))
            Text(stringResource(R.string.permission_text), style = Type.sans(18.sp, color = palette.textSoft))
            if (retry) {
                // Back from the system page without access: said plainly, without blame.
                Spacer(Modifier.height(20.dp))
                Text(stringResource(R.string.permission_denied), style = Type.sans(18.sp, FontWeight.Medium))
            }
            Spacer(Modifier.height(40.dp))
            QuietButton(stringResource(if (retry) R.string.permission_retry else R.string.permission_allow), onAllow, Modifier.fillMaxWidth(), filled = true)
            Spacer(Modifier.height(10.dp))
            QuietTextButton(stringResource(R.string.permission_skip), onSkip, Modifier.fillMaxWidth())
        }
    }
}

/** A title short enough for a button line or two: cut at a word, with an ellipsis inside the quotes. */
internal fun shortTitle(title: String, max: Int = 48): String {
    val trimmed = title.trim()
    if (trimmed.length <= max) return trimmed
    val cut = trimmed.take(max)
    val space = cut.lastIndexOf(' ')
    return (if (space > max / 2) cut.take(space) else cut).trimEnd(' ', ',', ';', ':', '.', '—', '-') + "…"
}
