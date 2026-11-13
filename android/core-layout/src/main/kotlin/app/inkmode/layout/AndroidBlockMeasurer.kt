package app.inkmode.layout

import android.graphics.BitmapFactory
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.text.LineBreaker
import android.text.Layout
import android.text.Spannable
import android.text.SpannableString
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.LeadingMarginSpan
import android.text.style.LineHeightSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.text.style.SubscriptSpan
import android.text.style.SuperscriptSpan
import app.inkmode.model.Block
import app.inkmode.model.BookMeta
import app.inkmode.model.ParagraphKind
import app.inkmode.model.ResourceProvider
import app.inkmode.model.Span
import app.inkmode.model.SpanStyle
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Text lines of one block, backed by a [StaticLayout] that the renderer draws directly.
 * The laid-out text may differ from the block text (see [DashBinding]); [binding] maps offsets back.
 */
class TextBlockLayout(val layout: StaticLayout, private val binding: DashBinding? = null) : BlockLayout {
    override val lineCount: Int get() = layout.lineCount
    override fun lineTop(line: Int) = layout.getLineTop(line)
    override fun lineBottom(line: Int) = layout.getLineBottom(line)
    override fun lineStart(line: Int): Int = layout.getLineStart(line).let { binding?.toSource(it) ?: it }
}

/** An image scaled to fit the page; one "line" as tall as the image. */
class ImageBlockLayout(val resource: String, val width: Int, val height: Int, val left: Int) : BlockLayout {
    override val lineCount: Int get() = 1
    override fun lineTop(line: Int) = 0
    override fun lineBottom(line: Int) = height
    override fun lineStart(line: Int) = 0
}

/**
 * Lays out blocks with Android's own text engine. Publisher styles are gone, so all typography
 * decisions live here: indents, heading sizes, spacing.
 */
class AndroidBlockMeasurer(
    private val settings: LayoutSettings,
    meta: BookMeta,
    private val resources: ResourceProvider,
) : BlockMeasurer {

    private val locale: Locale = meta.language?.let { Locale.forLanguageTag(it) } ?: Locale.getDefault()

    private val bodyPaint = paint(settings.textSizePx, Typeface.NORMAL)
    private val headingPaints = listOf(1.45f, 1.25f, 1.1f).map { paint(settings.textSizePx * it, Typeface.BOLD) }
    private val smallPaint = paint(settings.textSizePx * 0.92f, Typeface.NORMAL)

    /** Paints shared by every layout this measurer makes; the renderer sets their colour before drawing. */
    val paints: List<TextPaint> = listOf(bodyPaint, smallPaint) + headingPaints

    private val em = settings.textSizePx
    private val indent = (em * 1.5f).roundToInt()

    /** Height of one line of body text, spacing included. */
    val lineHeight: Int

    /**
     * StaticLayout does not add line spacing after the last line of a block, so consecutive paragraphs
     * would sit closer than lines inside one. This much space after each text block evens it out.
     */
    val lastLineDeficit: Int

    init {
        val probe = staticLayout(SpannableString("A\nA"), bodyPaint, Layout.Alignment.ALIGN_NORMAL, justify = false)
        lineHeight = probe.getLineBottom(0) - probe.getLineTop(0)
        lastLineDeficit = (lineHeight - (probe.getLineBottom(1) - probe.getLineTop(1))).coerceAtLeast(0)
    }

    override fun measure(block: Block): MeasuredBlock = when (block) {
        is Block.Paragraph -> paragraph(block)
        is Block.Heading -> heading(block)
        is Block.Image -> image(block)
        // Half a line above and below, so with the line itself the text after it stays on the line grid.
        Block.FixedPage -> error("A fixed page is drawn by its engine, not laid out")
        Block.Separator -> MeasuredBlock(
            TextBlockLayout(staticLayout(SpannableString("*   *   *"), bodyPaint, Layout.Alignment.ALIGN_CENTER, justify = false)),
            spaceBefore = lineHeight / 2 + lastLineDeficit,
            spaceAfter = lineHeight - lineHeight / 2 + lastLineDeficit,
        )
    }

    private fun paragraph(p: Block.Paragraph): MeasuredBlock {
        val binding = DashBinding.of(p.text)
        val text = styled(binding, p.spans)
        var paint = bodyPaint
        var alignment = Layout.Alignment.ALIGN_NORMAL
        var justify = settings.justify
        var spaceAround = 0
        when (p.kind) {
            ParagraphKind.NORMAL -> text.margin(indent, 0)
            // The rest of a paragraph cut for length: an indent here would read as a new paragraph.
            ParagraphKind.CONTINUATION -> Unit
            ParagraphKind.QUOTE -> {
                text.margin(indent, indent)
                spaceAround = lineHeight / 4
            }
            ParagraphKind.EPIGRAPH -> {
                paint = smallPaint
                text.margin((settings.pageWidth * 0.3f).roundToInt(), (settings.pageWidth * 0.3f).roundToInt())
                text.setSpan(StyleSpan(Typeface.ITALIC), 0, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                justify = false
                spaceAround = lineHeight / 4
            }
            ParagraphKind.POEM, ParagraphKind.POEM_STANZA -> {
                // Wrapped verse lines hang further in, so the start of each verse line stays visible.
                text.margin(indent * 2, indent * 3)
                justify = false
            }
            ParagraphKind.CENTERED -> {
                alignment = Layout.Alignment.ALIGN_CENTER
                justify = false
            }
        }
        return MeasuredBlock(
            TextBlockLayout(staticLayout(text, paint, alignment, justify), binding),
            spaceBefore = if (p.kind == ParagraphKind.POEM_STANZA) lineHeight / 2 else spaceAround,
            spaceAfter = spaceAround + lastLineDeficit,
            onGrid = p.kind == ParagraphKind.NORMAL || p.kind == ParagraphKind.CONTINUATION,
        )
    }

    private fun heading(h: Block.Heading): MeasuredBlock {
        val paint = headingPaints[(h.level - 1).coerceIn(0, headingPaints.lastIndex)]
        val binding = DashBinding.of(h.text)
        // Body spacing is for runs of reading lines; between the lines of a large heading it splits it in two.
        val spacing = minOf(settings.lineSpacing, HEADING_LINE_SPACING)
        val layout = staticLayout(styled(binding, h.spans), paint, Layout.Alignment.ALIGN_CENTER, justify = false, spacing)
        return MeasuredBlock(
            TextBlockLayout(layout, binding),
            // The deficit makes up for the one the paragraph before leaves in its space after, which margins collapse with.
            spaceBefore = lineHeight * 2 + lastLineDeficit,
            spaceAfter = gridSpaceAfter(layout.height),
            keepWithNext = true,
        )
    }

    /**
     * Space after a block of [height] that is not made of body lines (a heading), so the text after
     * it lands on the same line grid as a page of plain text: about a line, rounded to the grid, but
     * never less than half a line. Otherwise every line below a heading sits a fraction of a line
     * lower than on other pages, and the gap at the bottom of the page shrinks.
     */
    private fun gridSpaceAfter(height: Int): Int {
        var total = (height + lineHeight + lastLineDeficit + lineHeight / 2) / lineHeight * lineHeight
        if (total - height < lineHeight / 2) total += lineHeight
        return total - height
    }

    private fun image(image: Block.Image): MeasuredBlock {
        val size = ImageSizes.get(resources, image.resource) { bytes ->
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            ImageSize(bounds.outWidth, bounds.outHeight)
        }
        if (size.width <= 0 || size.height <= 0) {
            // Missing or unreadable image: keep its place in positions, show nothing.
            return MeasuredBlock(ImageBlockLayout(image.resource, 0, 0, 0))
        }
        val maxHeight = settings.pageHeight - lineHeight
        val scale = minOf(settings.pageWidth.toFloat() / size.width, maxHeight.toFloat() / size.height, 2f)
        val width = (size.width * scale).roundToInt().coerceAtLeast(1)
        val height = (size.height * scale).roundToInt().coerceAtLeast(1)
        return MeasuredBlock(
            ImageBlockLayout(image.resource, width, height, (settings.pageWidth - width) / 2),
            spaceBefore = lineHeight / 2,
            spaceAfter = lineHeight / 2,
            splittable = false,
        )
    }

    private fun staticLayout(
        text: CharSequence,
        paint: TextPaint,
        alignment: Layout.Alignment,
        justify: Boolean,
        lineSpacing: Float = settings.lineSpacing,
    ): StaticLayout {
        if (text is Spannable && text.hasShifts()) {
            text.setSpan(SteadyLineHeight(paint.fontMetricsInt), 0, text.length, Spanned.SPAN_PARAGRAPH)
        }
        return StaticLayout.Builder.obtain(text, 0, text.length, paint, settings.pageWidth)
            .setAlignment(alignment)
            .setLineSpacing(0f, lineSpacing)
            .setIncludePad(false)
            .setBreakStrategy(LineBreaker.BREAK_STRATEGY_HIGH_QUALITY)
            .setHyphenationFrequency(if (justify) Layout.HYPHENATION_FREQUENCY_FULL else Layout.HYPHENATION_FREQUENCY_NONE)
            .setJustificationMode(if (justify) LineBreaker.JUSTIFICATION_MODE_INTER_WORD else LineBreaker.JUSTIFICATION_MODE_NONE)
            .build()
    }

    private fun Spanned.hasShifts() =
        getSpans(0, length, SuperscriptSpan::class.java).isNotEmpty() || getSpans(0, length, SubscriptSpan::class.java).isNotEmpty()

    /**
     * Raised and lowered text is set once per character however many spans cover it: nested markup such as
     * a `sup` inside a footnote link would otherwise shrink and shift the text twice. Superscript wins over
     * subscript where both apply.
     */
    private fun styled(binding: DashBinding, spans: List<Span>): SpannableString {
        val s = SpannableString(binding.text)
        val flags = Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        var shifts: ByteArray? = null
        for (span in spans) {
            val start = binding.toDisplay(span.start)
            val end = binding.toDisplay(span.end)
            if (start >= end || end > s.length) continue
            when (span.style) {
                SpanStyle.ITALIC -> s.setSpan(StyleSpan(Typeface.ITALIC), start, end, flags)
                SpanStyle.BOLD -> s.setSpan(StyleSpan(Typeface.BOLD), start, end, flags)
                SpanStyle.SUPERSCRIPT, SpanStyle.FOOTNOTE_REF, SpanStyle.SUBSCRIPT -> {
                    span.ref?.let { s.setSpan(NoteMark(it), start, end, flags) }
                    val shift = if (span.style == SpanStyle.SUBSCRIPT) SUB else SUPER
                    val levels = shifts ?: ByteArray(s.length).also { shifts = it }
                    for (i in start until end) if (levels[i] < shift) levels[i] = shift
                }
            }
        }
        val levels = shifts ?: return s
        var start = 0
        while (start < levels.size) {
            var end = start + 1
            while (end < levels.size && levels[end] == levels[start]) end++
            when (levels[start]) {
                SUPER -> s.setSpan(SuperscriptSpan(), start, end, flags)
                SUB -> s.setSpan(SubscriptSpan(), start, end, flags)
            }
            if (levels[start] != NONE) s.setSpan(RelativeSizeSpan(SHIFTED_SIZE), start, end, flags)
            start = end
        }
        return s
    }

    /**
     * Every line of a block as tall as a plain one: raised and lowered text grows the line it sits on
     * by the shift, and a footnote marker or H₂O would break the even rhythm of the page. The shifted
     * glyphs stay within the line spacing.
     */
    private class SteadyLineHeight(private val plain: Paint.FontMetricsInt) : LineHeightSpan {
        override fun chooseHeight(text: CharSequence, start: Int, end: Int, spanstartv: Int, lineHeight: Int, fm: Paint.FontMetricsInt) {
            fm.ascent = plain.ascent
            fm.descent = plain.descent
            fm.top = plain.top
            fm.bottom = plain.bottom
        }
    }

    private fun SpannableString.margin(first: Int, rest: Int) {
        setSpan(LeadingMarginSpan.Standard(first, rest), 0, length, Spanned.SPAN_PARAGRAPH)
    }

    private fun paint(size: Float, style: Int) = TextPaint(TextPaint.ANTI_ALIAS_FLAG).apply {
        textSize = size
        typeface = Typeface.create(settings.typeface, style)
        textLocale = locale
    }

    private companion object {
        const val HEADING_LINE_SPACING = 1.2f
        const val SHIFTED_SIZE = 0.7f
        const val NONE: Byte = 0
        const val SUB: Byte = 1
        const val SUPER: Byte = 2
    }
}
