package app.inkmode.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import android.graphics.Typeface
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import android.content.Context
import androidx.compose.ui.text.font.AndroidFont
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontLoadingStrategy
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import app.inkmode.FontChoice
import app.inkmode.Fonts
import app.inkmode.ReaderApp
import app.inkmode.Tone
import kotlinx.coroutines.launch

/** Colours of the whole interface, all derived from the page tone: no pure white or black, no accents. */
@Immutable
data class Palette(
    val tone: Tone,
    val background: Color,
    val text: Color,
    /** Secondary text: authors, percents, hints. */
    val muted: Color,
    /** Disabled controls and the faintest hints. */
    val faint: Color,
    /** Hairlines, dividers, the edge of panels, the soft fill of a chosen option. */
    val line: Color,
    /**
     * The edge of things to press: outlined buttons, choices, fields. Twice as visible as a hairline,
     * about 2.2–2.7:1. Strict 3:1 takes ~55% ink and turns every chip into a dark box; their labels
     * already name them, which is what WCAG 1.4.11 asks of a button.
     */
    val outline: Color,
    /** Text a little softer than the main one: explanations under a title. */
    val textSoft: Color,
    /** Panels over the page. */
    val surface: Color,
    /** The soft shadow of panels over the page. */
    val shade: Color,
)

fun paletteOf(tone: Tone): Palette {
    val background = Color(tone.background)
    val text = Color(tone.text)
    return Palette(
        tone = tone,
        background = background,
        text = text,
        // At least 4.5:1 on the background and on panels in every tone (WCAG AA), still clearly secondary.
        muted = lerp(background, text, mutedShare(tone)),
        faint = lerp(background, text, 0.36f),
        line = lerp(background, text, 0.16f),
        outline = lerp(background, text, 0.45f),
        textSoft = lerp(background, text, 0.86f),
        surface = lerp(background, text, if (tone.isDark) 0.07f else 0.045f),
        shade = if (tone.isDark) Color.Black.copy(alpha = 0.5f) else text.copy(alpha = 0.10f),
    )
}

/** How far muted text goes from the background towards the text colour; darker tones need more. */
private fun mutedShare(tone: Tone): Float = when (tone) {
    Tone.PAPER -> 0.70f
    Tone.SEPIA -> 0.76f
    Tone.NIGHT -> 0.78f
}

@Immutable
class ReaderFonts(val serif: FontFamily, val sans: FontFamily) {
    fun of(choice: FontChoice) = if (choice == FontChoice.LITERATA) serif else sans
}

/**
 * The interface fonts, made from the same platform typefaces as the page (see [Fonts]), so each
 * font file is mapped once for the whole app instead of loaded again by Compose.
 */
fun readerFonts(fonts: Fonts) = ReaderFonts(
    serif = interfaceFamily(fonts.interfaceTypeface(FontChoice.LITERATA)),
    sans = interfaceFamily(fonts.interfaceTypeface(FontChoice.SOURCE_SANS)),
)

/**
 * A family Compose picks weights from, one font per weight the typeface holds. FontFamily(Typeface)
 * would be simpler, but it ignores fontWeight: medium and semi-bold came out regular.
 */
private fun interfaceFamily(typeface: Typeface): FontFamily = FontFamily(
    INTERFACE_WEIGHTS.map { LoadedTypeface(Typeface.create(typeface, it.weight, false), it, FontStyle.Normal) } +
        LoadedTypeface(Typeface.create(typeface, FontWeight.Normal.weight, true), FontWeight.Normal, FontStyle.Italic),
)

/** The weights [Fonts.interfaceTypeface] loads. */
private val INTERFACE_WEIGHTS = listOf(FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold, FontWeight.Bold)

/** A font of an already loaded typeface: Compose takes it as is, without reading a file. */
private class LoadedTypeface(val typeface: Typeface, override val weight: FontWeight, override val style: FontStyle) :
    AndroidFont(FontLoadingStrategy.Blocking, Loader, FontVariation.Settings()) {

    private object Loader : AndroidFont.TypefaceLoader {
        override fun loadBlocking(context: Context, font: AndroidFont): Typeface = (font as LoadedTypeface).typeface
        override suspend fun awaitLoad(context: Context, font: AndroidFont): Typeface = (font as LoadedTypeface).typeface
    }
}

val LocalPalette = staticCompositionLocalOf { paletteOf(Tone.PAPER) }
val LocalReaderFonts = staticCompositionLocalOf<ReaderFonts> { error("No fonts") }

/**
 * The sizes of the interface, one per role. The page itself has its own sizes (see ReaderPrefs).
 * Hero: the one title of a whole-screen message (permission, paywall, the end); Screen: the title
 * of a screen of the library side; Heading: a dialog's or a card's title; Body: what is read and
 * pressed; Secondary: hints and values under it; Label: small captions, section names, tabs' info.
 */
object TextSize {
    val Hero = 28.sp
    val Screen = 24.sp
    val Heading = 22.sp
    val Body = 17.sp
    val Secondary = 15.sp
    val Label = 14.sp
    val Caption = 13.sp
}

/** Shorthands for the interface text styles. */
object Type {
    @Composable
    fun sans(size: TextUnit, weight: FontWeight = FontWeight.Normal, color: Color = LocalPalette.current.text) =
        TextStyle(fontFamily = LocalReaderFonts.current.sans, fontSize = size, fontWeight = weight, color = color, lineHeight = size * 1.3f)

    @Composable
    fun serif(size: TextUnit, weight: FontWeight = FontWeight.Normal, color: Color = LocalPalette.current.text) =
        TextStyle(fontFamily = LocalReaderFonts.current.serif, fontSize = size, fontWeight = weight, color = color, lineHeight = size * 1.28f)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderTheme(tone: Tone, content: @Composable () -> Unit) {
    val palette = remember(tone) { paletteOf(tone) }
    val context = LocalContext.current
    val fonts = remember(context) { readerFonts((context.applicationContext as ReaderApp).fonts) }
    val colors = remember(palette) { colorSchemeOf(palette) }
    val typography = remember(fonts) { typographyOf(fonts) }
    MaterialTheme(colorScheme = colors, typography = typography) {
        CompositionLocalProvider(
            LocalPalette provides palette,
            LocalReaderFonts provides fonts,
            // No ripples: a press shows as a short, soft shade instead.
            LocalRippleConfiguration provides null,
            LocalIndication provides CalmIndication,
            LocalTextSelectionColors provides TextSelectionColors(palette.text, palette.line),
            content = content,
        )
    }
}

private fun colorSchemeOf(palette: Palette) =
    if (palette.tone.isDark) {
        darkColorScheme(
            primary = palette.text, onPrimary = palette.background, secondary = palette.muted, onSecondary = palette.background,
            background = palette.background, onBackground = palette.text, surface = palette.surface, onSurface = palette.text,
            surfaceVariant = palette.line, onSurfaceVariant = palette.muted, outline = palette.outline, outlineVariant = palette.line,
            surfaceContainerHighest = palette.line,
        )
    } else {
        lightColorScheme(
            primary = palette.text, onPrimary = palette.background, secondary = palette.muted, onSecondary = palette.background,
            background = palette.background, onBackground = palette.text, surface = palette.surface, onSurface = palette.text,
            surfaceVariant = palette.line, onSurfaceVariant = palette.muted, outline = palette.outline, outlineVariant = palette.line,
            surfaceContainerHighest = palette.line,
        )
    }

private fun typographyOf(fonts: ReaderFonts): Typography {
    val base = TextStyle(fontFamily = fonts.sans)
    return Typography().run {
        Typography(
            bodyLarge = bodyLarge.merge(base), bodyMedium = bodyMedium.merge(base), bodySmall = bodySmall.merge(base),
            labelLarge = labelLarge.merge(base), labelMedium = labelMedium.merge(base), labelSmall = labelSmall.merge(base),
            titleLarge = titleLarge.merge(base), titleMedium = titleMedium.merge(base), titleSmall = titleSmall.merge(base),
        )
    }
}

/** Press feedback that fades in and out, never a spreading circle or a flash. */
object CalmIndication : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode = CalmIndicationNode(interactionSource)
    override fun equals(other: Any?) = other === this
    override fun hashCode() = 7
}

private class CalmIndicationNode(private val source: InteractionSource) :
    Modifier.Node(), DrawModifierNode, CompositionLocalConsumerModifierNode {

    private val shade = Animatable(0f)

    override fun onAttach() {
        coroutineScope.launch {
            var presses = 0
            source.interactions.collect { interaction ->
                when (interaction) {
                    is PressInteraction.Press -> presses++
                    is PressInteraction.Release, is PressInteraction.Cancel -> presses = (presses - 1).coerceAtLeast(0)
                }
                val target = if (presses > 0) 1f else 0f
                launch { shade.animateTo(target, tween(if (target > 0f) 80 else 260)) }
            }
        }
    }

    override fun ContentDrawScope.draw() {
        drawContent()
        val amount = shade.value
        if (amount > 0f) drawRect(currentValueOf(LocalPalette).text.copy(alpha = amount * 0.07f))
    }
}
