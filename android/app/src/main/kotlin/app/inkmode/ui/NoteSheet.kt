package app.inkmode.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.SpanStyle as TextSpanStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import app.inkmode.Appearance
import app.inkmode.ReaderPrefs
import app.inkmode.model.Block
import app.inkmode.model.SpanStyle

/**
 * A footnote over the page, from a tap on its marker: the note's text in a sheet from the bottom,
 * like the menu. A tap anywhere else, or Back, closes it; the page stays where it was.
 */
@Composable
fun NoteOverlay(note: List<Block.Paragraph>?, appearance: Appearance, onClose: () -> Unit) {
    val palette = LocalPalette.current
    // The page's own font, one size step smaller: a note is an aside, but it grows with the page.
    val size = ReaderPrefs.TEXT_SIZES_SP[(appearance.sizeStep - 1).coerceAtLeast(0)].sp
    val textStyle = TextStyle(
        fontFamily = noteFamily(appearance),
        fontSize = size,
        color = palette.text,
        lineHeight = size * 1.5f,
    )
    // Keeps the text while the sheet slides away.
    var shown by remember { mutableStateOf(emptyList<Block.Paragraph>()) }
    if (note != null) shown = note

    Box(Modifier.fillMaxSize()) {
        if (note != null) {
            Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { onClose() } })
        }
        AnimatedVisibility(
            visible = note != null,
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = slideInVertically(tween(150)) { it / 4 } + fadeIn(tween(150)),
            exit = slideOutVertically(tween(120)) { it / 4 } + fadeOut(tween(120)),
        ) {
            BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.BottomCenter) {
                val maxTextHeight = maxHeight * 0.5f
                Column(
                    Modifier
                        .widthIn(max = 560.dp)
                        .fillMaxWidth()
                        // The same panel as the menu.
                        .sheetSurface(palette)
                        // A tap on the note closes it too: there is nothing in it to press.
                        .pointerInput(Unit) { detectTapGestures { onClose() } }
                        .windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom)),
                ) {
                    Column(
                        Modifier
                            .heightIn(max = maxTextHeight)
                            .verticalScroll(rememberScrollState())
                            .padding(start = 24.dp, end = 24.dp, top = 20.dp, bottom = 20.dp),
                    ) {
                        shown.forEachIndexed { index, paragraph ->
                            if (index > 0) Spacer(Modifier.height(8.dp))
                            Text(styled(paragraph), style = textStyle)
                        }
                    }
                }
            }
        }
    }
}

/** The note's own emphasis, as on the page: italic, bold, raised and lowered text. */
private fun styled(paragraph: Block.Paragraph): AnnotatedString {
    val builder = AnnotatedString.Builder(paragraph.text)
    for (span in paragraph.spans) {
        if (span.start >= span.end || span.end > paragraph.text.length) continue
        val style = when (span.style) {
            SpanStyle.ITALIC -> TextSpanStyle(fontStyle = FontStyle.Italic)
            SpanStyle.BOLD -> TextSpanStyle(fontWeight = FontWeight.Bold)
            SpanStyle.SUPERSCRIPT, SpanStyle.FOOTNOTE_REF -> TextSpanStyle(baselineShift = BaselineShift.Superscript, fontSize = 0.7.em)
            SpanStyle.SUBSCRIPT -> TextSpanStyle(baselineShift = BaselineShift.Subscript, fontSize = 0.7.em)
        }
        builder.addStyle(style, span.start, span.end)
    }
    return builder.toAnnotatedString()
}

/** The page's family for the note: the reader's own font when one is chosen, else the bundled one. */
@Composable
private fun noteFamily(appearance: Appearance): androidx.compose.ui.text.font.FontFamily {
    val bundled = LocalReaderFonts.current.of(appearance.font)
    val id = appearance.customFont ?: return bundled
    val app = androidx.compose.ui.platform.LocalContext.current.applicationContext as app.inkmode.ReaderApp
    return remember(id) {
        app.fonts.custom.typeface(id)?.let { androidx.compose.ui.text.font.FontFamily(androidx.compose.ui.text.font.Typeface(it)) }
    } ?: bundled
}
