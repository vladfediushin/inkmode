package app.inkmode.ui

import app.inkmode.Zone
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.CustomAccessibilityAction
import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.inkmode.R
import app.inkmode.fixed.Box as CropBox
import app.inkmode.fixed.Crop
import kotlin.math.abs
import kotlin.math.roundToInt

/** What the crop editor needs of the open book. */
interface CropSource {
    val pageCount: Int

    /** The page the reader is on, from 0. */
    val currentPage: Int

    /** The crop to start from: the one set by hand before, else the automatic one. */
    fun startingCrop(): Crop

    /** Page [index] whole, at most [width] × [height], in the colours of the page. */
    suspend fun picture(index: Int, width: Int, height: Int): Bitmap?
}

/**
 * Cropping by hand: a page whole, the part kept framed, each of its four edges dragged on its
 * own. Odd and even pages have their own frame, since books mirror their margins; the arrows
 * step through pages of the same side to check the frame fits them all.
 */
@Composable
fun CropEditor(source: CropSource, onDone: (Crop) -> Unit, onCancel: () -> Unit) {
    val palette = LocalPalette.current
    var crop by remember { mutableStateOf(source.startingCrop()) }
    // 0 for odd pages (index 0, 2, …), 1 for even.
    var side by remember { mutableStateOf(source.currentPage % 2) }
    var page by remember { mutableStateOf(source.currentPage) }
    BackHandler(onBack = onCancel)

    Column(Modifier.fillMaxSize().background(palette.background).windowInsetsPadding(WindowInsets.safeDrawing)) {
        var area by remember { mutableStateOf(IntSize.Zero) }
        Box(
            Modifier.weight(1f).fillMaxWidth().padding(16.dp).onSizeChanged { area = it },
            contentAlignment = Alignment.Center,
        ) {
            val picture by produceState<Bitmap?>(null, page, area) {
                value = if (area.width > 0) source.picture(page, area.width, area.height) else null
            }
            picture?.let { bitmap ->
                val box = if (side == 0) crop.odd else crop.even
                CropFrame(bitmap, box) { changed -> crop = if (side == 0) crop.copy(odd = changed) else crop.copy(even = changed) }
            }
        }
        Text(
            stringResource(R.string.crop_hint),
            Modifier.fillMaxWidth().padding(horizontal = 24.dp),
            style = Type.sans(TextSize.Secondary, color = palette.textSoft),
            textAlign = TextAlign.Center,
        )
        Text(
            stringResource(R.string.crop_page, page + 1, source.pageCount),
            Modifier.fillMaxWidth(),
            style = Type.sans(14.sp, color = palette.muted),
            textAlign = TextAlign.Center,
        )
        // Pages go left to right as in the book, whatever the interface's direction.
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GlyphButton(Glyph.BACK, stringResource(R.string.crop_previous), {
                    val target = page - 2
                    if (target >= 0) page = target
                }, enabled = page - 2 >= 0)
                for (s in 0..1) {
                    ChoiceChip(side == s, {
                        if (side != s) {
                            side = s
                            // The nearest page of that side.
                            page = if (page + 1 < source.pageCount) page + 1 else (page - 1).coerceAtLeast(0)
                        }
                    }, Modifier.weight(1f)) {
                        ChipText(stringResource(if (s == 0) R.string.crop_odd else R.string.crop_even), Type.sans(14.sp))
                    }
                }
                GlyphButton(Glyph.FORWARD, stringResource(R.string.crop_next), {
                    val target = page + 2
                    if (target < source.pageCount) page = target
                }, enabled = page + 2 < source.pageCount)
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // Actions, not a choice: an outlined Cancel and the one filled Done.
            QuietButton(stringResource(R.string.cancel), onCancel, Modifier.weight(1f))
            QuietButton(stringResource(R.string.zones_done), { onDone(crop) }, Modifier.weight(1f), filled = true)
        }
    }
}

private enum class Edge { LEFT, TOP, RIGHT, BOTTOM }

/** The page fitted in the space, the cut-off parts veiled, the frame's edges each with a handle. */
@Composable
private fun CropFrame(bitmap: Bitmap, box: CropBox, onChange: (CropBox) -> Unit) {
    val palette = LocalPalette.current
    val image = remember(bitmap) { bitmap.asImageBitmap() }
    val current by rememberUpdatedState(box)
    val change by rememberUpdatedState(onChange)
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val tighter = stringResource(R.string.crop_a11y_smaller)
        val looser = stringResource(R.string.crop_a11y_larger)
        Canvas(
            Modifier
                .fillMaxSize()
                // Screen readers cannot drag an edge: the frame closes in or opens out a step on every side.
                .semantics {
                    customActions = listOf(
                        CustomAccessibilityAction(tighter) { change(current.inset(CROP_STEP)); true },
                        CustomAccessibilityAction(looser) { change(current.inset(-CROP_STEP)); true },
                    )
                }
                .pointerInput(bitmap) {
                    val reach = 36.dp.toPx()
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        val page = pageRect(size.width.toFloat(), size.height.toFloat(), bitmap)
                        val frame = frameRect(page, current)
                        // The edge nearest the finger, if it is near enough to one.
                        val distances = listOf(
                            Edge.LEFT to abs(down.position.x - frame.left).takeIf { down.position.y in frame.top - reach..frame.bottom + reach },
                            Edge.RIGHT to abs(down.position.x - frame.right).takeIf { down.position.y in frame.top - reach..frame.bottom + reach },
                            Edge.TOP to abs(down.position.y - frame.top).takeIf { down.position.x in frame.left - reach..frame.right + reach },
                            Edge.BOTTOM to abs(down.position.y - frame.bottom).takeIf { down.position.x in frame.left - reach..frame.right + reach },
                        ).mapNotNull { (edge, d) -> d?.let { edge to it } }.filter { it.second <= reach }
                        val edge = distances.minByOrNull { it.second }?.first ?: return@awaitEachGesture
                        down.consume()
                        while (true) {
                            val event = awaitPointerEvent()
                            val drag = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!drag.pressed) break
                            drag.consume()
                            val fx = ((drag.position.x - page.left) / page.width).coerceIn(0f, 1f)
                            val fy = ((drag.position.y - page.top) / page.height).coerceIn(0f, 1f)
                            val b = current
                            change(
                                when (edge) {
                                    Edge.LEFT -> b.copy(left = fx.coerceAtMost(b.right - MIN_SIZE))
                                    Edge.RIGHT -> b.copy(right = fx.coerceAtLeast(b.left + MIN_SIZE))
                                    Edge.TOP -> b.copy(top = fy.coerceAtMost(b.bottom - MIN_SIZE))
                                    Edge.BOTTOM -> b.copy(bottom = fy.coerceAtLeast(b.top + MIN_SIZE))
                                },
                            )
                        }
                    }
                },
        ) {
            val page = pageRect(size.width, size.height, bitmap)
            drawImage(
                image,
                dstOffset = IntOffset(page.left.roundToInt(), page.top.roundToInt()),
                dstSize = IntSize(page.width.roundToInt(), page.height.roundToInt()),
            )
            val frame = frameRect(page, box)
            val veil = palette.text.copy(alpha = 0.35f)
            drawRect(veil, Offset(page.left, page.top), Size(page.width, frame.top - page.top))
            drawRect(veil, Offset(page.left, frame.bottom), Size(page.width, page.bottom - frame.bottom))
            drawRect(veil, Offset(page.left, frame.top), Size(frame.left - page.left, frame.height))
            drawRect(veil, Offset(frame.right, frame.top), Size(page.right - frame.right, frame.height))
            // The colour of the zones, the one accent the app has besides the tone.
            val accent = Color(Zone.BACK.tint)
            drawRect(accent, frame.topLeft, frame.size, style = Stroke(2.dp.toPx()))
            val handle = 7.dp.toPx()
            for (point in listOf(
                Offset(frame.left, frame.center.y), Offset(frame.right, frame.center.y),
                Offset(frame.center.x, frame.top), Offset(frame.center.x, frame.bottom),
            )) {
                drawCircle(accent, handle, point)
                drawCircle(palette.background, handle / 2.2f, point)
            }
        }
    }
}

/** Where the page is drawn: fitted in [width] × [height], in the middle. */
private fun pageRect(width: Float, height: Float, bitmap: Bitmap): Rect {
    val scale = minOf(width / bitmap.width, height / bitmap.height)
    val w = bitmap.width * scale
    val h = bitmap.height * scale
    val left = (width - w) / 2
    val top = (height - h) / 2
    return Rect(left, top, left + w, top + h)
}

private fun frameRect(page: Rect, box: CropBox) = Rect(
    page.left + box.left * page.width,
    page.top + box.top * page.height,
    page.left + box.right * page.width,
    page.top + box.bottom * page.height,
)

private const val MIN_SIZE = 0.1f

private const val CROP_STEP = 0.02f

/** The frame moved in by [step] on every side (out when negative), never past the page or under the minimum. */
private fun CropBox.inset(step: Float): CropBox {
    val l = (left + step).coerceIn(0f, right - MIN_SIZE)
    val r = (right - step).coerceIn(l + MIN_SIZE, 1f)
    val t = (top + step).coerceIn(0f, bottom - MIN_SIZE)
    val b = (bottom - step).coerceIn(t + MIN_SIZE, 1f)
    return copy(left = l, top = t, right = r, bottom = b)
}
