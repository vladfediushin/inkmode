package app.inkmode.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.inkmode.Area
import app.inkmode.R
import app.inkmode.TapZone
import app.inkmode.TapZones
import app.inkmode.Zone

/**
 * The tap zones on a full-screen page, laid out by hand: a zone is dragged by its middle and resized
 * by the corners of the selected one. The layout edited is the one for the screen as it stands; the
 * turn button shows the other. The toolbar never keeps a part of the page out of reach: it fades
 * while a zone is dragged, and stands at the edge away from the selected zone.
 */
@Composable
fun ZonesEditor(zones: TapZones, onChange: (TapZones) -> Unit, onTurn: () -> Unit, onDone: () -> Unit) {
    val palette = LocalPalette.current
    BoxWithConstraints(Modifier.fillMaxSize().background(palette.background)) {
        val landscape = maxWidth > maxHeight
        // Keyed on the orientation only: the touch handler lives as long as it does and writes into this
        // state. A new state on every save would leave it writing into an old one, unseen until the finger lifts.
        var draft by remember(landscape) { mutableStateOf(zones.of(landscape)) }
        var selected by remember(landscape) { mutableStateOf<Int?>(null) }
        var dragging by remember { mutableStateOf(false) }
        val current by rememberUpdatedState(draft)
        val currentZones by rememberUpdatedState(zones)
        fun commit(list: List<TapZone>) {
            draft = list
            onChange(currentZones.with(landscape, list))
        }

        val measurer = rememberTextMeasurer()
        val labelStyle = Type.sans(13.sp, FontWeight.Medium)
        val labels = zoneLabels()

        // Screen readers cannot drag: the chosen zone moves and resizes by actions instead.
        val zoneActions = zoneActions(
            draft = draft,
            selected = selected,
            labels = labels,
            onSelect = { selected = it },
            onChange = { index, area -> commit(draft.toMutableList().also { it[index] = it[index].copy(area = area) }) },
        )
        Canvas(
            Modifier
                .fillMaxSize()
                .then(zoneActions)
                .pointerInput(landscape) {
                    val reach = 28.dp.toPx()
                    val minWidth = 56.dp.toPx() / size.width
                    val minHeight = 56.dp.toPx() / size.height
                    val slop = viewConfiguration.touchSlop
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        val w = size.width.toFloat()
                        val h = size.height.toFloat()
                        val list = current
                        val x = down.position.x / w
                        val y = down.position.y / h
                        // A corner of the selected zone first: corners may lie inside another zone.
                        val corner = selected?.let { index ->
                            val a = list[index].area
                            listOf(a.left to a.top, a.right to a.top, a.left to a.bottom, a.right to a.bottom)
                                .indexOfFirst { (cx, cy) -> Offset((cx - x) * w, (cy - y) * h).getDistance() <= reach }
                                .takeIf { it >= 0 }
                        }
                        val target = if (corner != null) selected else list.indexOfLast { it.area.contains(x, y) }.takeIf { it >= 0 }
                        selected = target
                        if (target == null) return@awaitEachGesture
                        val start = list[target].area
                        var moved = false
                        while (true) {
                            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) break
                            val dxPx = change.position.x - down.position.x
                            val dyPx = change.position.y - down.position.y
                            if (!moved && Offset(dxPx, dyPx).getDistance() < slop) continue
                            moved = true
                            dragging = true
                            change.consume()
                            val dx = dxPx / w
                            val dy = dyPx / h
                            val area = if (corner == null) {
                                val left = (start.left + dx).coerceIn(0f, 1f - start.width)
                                val top = (start.top + dy).coerceIn(0f, 1f - start.height)
                                Area(left, top, left + start.width, top + start.height)
                            } else {
                                val leftEdge = corner % 2 == 0
                                val topEdge = corner < 2
                                Area(
                                    left = if (leftEdge) (start.left + dx).coerceIn(0f, start.right - minWidth) else start.left,
                                    top = if (topEdge) (start.top + dy).coerceIn(0f, start.bottom - minHeight) else start.top,
                                    right = if (!leftEdge) (start.right + dx).coerceIn(start.left + minWidth, 1f) else start.right,
                                    bottom = if (!topEdge) (start.bottom + dy).coerceIn(start.top + minHeight, 1f) else start.bottom,
                                )
                            }
                            draft = list.toMutableList().also { it[target] = list[target].copy(area = area) }
                        }
                        dragging = false
                        if (moved) commit(draft)
                    }
                },
        ) {
            drawPageLines(palette.text.copy(alpha = 0.1f), landscape)
            val radius = CornerRadius(12.dp.toPx())
            draft.forEachIndexed { index, zone ->
                val rect = zone.area.toRect(size)
                drawZoneShape(zone.action, rect)
                if (index == selected) {
                    val gap = 3.dp.toPx()
                    drawRoundRect(
                        palette.text,
                        Offset(rect.left - gap, rect.top - gap),
                        Size(rect.width + gap * 2, rect.height + gap * 2),
                        CornerRadius(radius.x + gap),
                        Stroke(2.dp.toPx()),
                    )
                }
            }
            draft.forEach { zone ->
                drawZoneLabel(measurer.measure(labels.getValue(zone.action), labelStyle), zone.area.toRect(size).center, palette.background)
            }
            selected?.let { index ->
                val rect = draft.getOrNull(index)?.area?.toRect(size) ?: return@let
                for (corner in listOf(rect.topLeft, rect.topRight, rect.bottomLeft, rect.bottomRight)) {
                    drawCircle(palette.background, 8.dp.toPx(), corner)
                    drawCircle(palette.text, 8.dp.toPx(), corner, style = Stroke(2.dp.toPx()))
                }
            }
        }

        // The toolbar stands at the edge farther from the selected zone, and fades while a zone moves.
        val chosen = selected?.let { draft.getOrNull(it) }
        val atTop = chosen != null && 1f - chosen.area.bottom < chosen.area.top
        val shown by animateFloatAsState(if (dragging) 0f else 1f, label = "toolbar")
        val lockedLast = chosen != null && (chosen.action == Zone.MENU || chosen.action == Zone.SCROLL) &&
            draft.count { it.action == chosen.action } == 1
        ZonesToolbar(
            hint = when {
                chosen == null -> stringResource(R.string.zones_hint_select)
                lockedLast && chosen.action == Zone.MENU -> stringResource(R.string.zones_hint_last_menu)
                lockedLast -> stringResource(R.string.zones_hint_last_scroll)
                else -> null
            },
            chosen = chosen?.action,
            // The last menu zone stays a menu zone: without it the book could not be left. The last
            // scroll zone stays too: without it a scrolling book could not move.
            lockedMenu = lockedLast,
            onKind = { kind -> selected?.let { i -> commit(draft.toMutableList().also { it[i] = it[i].copy(action = kind) }) } },
            onAdd = {
                commit(draft + TapZone(Zone.FORWARD, freeSpot(draft.map { it.area })))
                selected = draft.lastIndex
            },
            onDelete = {
                selected?.let { i -> commit(draft.filterIndexed { index, _ -> index != i }) }
                selected = null
            },
            onReset = {
                selected = null
                commit(TapZones.DEFAULT)
            },
            onTurn = onTurn,
            onDone = onDone,
            modifier = Modifier
                .align(if (atTop) Alignment.TopCenter else Alignment.BottomCenter)
                .windowInsetsPadding(WindowInsets.displayCutout)
                .padding(16.dp)
                .graphicsLayer { alpha = shown },
        )
    }
}

/**
 * Two rows on a floating panel: the kinds of zone, then what to do with zones and Done. A line above
 * says what to do when nothing is chosen, or why a zone cannot change. Every target is 48 dp.
 */
@Composable
private fun ZonesToolbar(
    hint: String?,
    chosen: Zone?,
    lockedMenu: Boolean,
    onKind: (Zone) -> Unit,
    onAdd: () -> Unit,
    onDelete: () -> Unit,
    onReset: () -> Unit,
    onTurn: () -> Unit,
    onDone: () -> Unit,
    modifier: Modifier,
) {
    val palette = LocalPalette.current
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier
            .widthIn(max = 420.dp)
            .fillMaxWidth()
            .shadow(6.dp, shape, ambientColor = palette.shade, spotColor = palette.shade)
            .clip(shape)
            .background(palette.surface)
            .border(1.dp, palette.line, shape)
            .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (hint != null) {
            Text(hint, Modifier.padding(horizontal = 8.dp, vertical = 4.dp), style = Type.sans(TextSize.Label, color = palette.muted))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            for ((kind, glyph, label) in listOf(
                Triple(Zone.FORWARD, Glyph.FORWARD, R.string.zone_forward),
                Triple(Zone.BACK, Glyph.BACK, R.string.zone_back),
                Triple(Zone.MENU, Glyph.MENU, R.string.zone_menu),
                Triple(Zone.SCROLL, Glyph.SCROLL, R.string.zone_scroll),
            )) {
                KindButton(kind, glyph, stringResource(label), selected = chosen == kind, enabled = chosen != null && (!lockedMenu || kind == chosen)) {
                    onKind(kind)
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            GlyphButton(Glyph.PLUS, stringResource(R.string.zones_add), onAdd)
            GlyphButton(Glyph.TRASH, stringResource(R.string.zones_delete), onDelete, enabled = chosen != null && !lockedMenu)
            GlyphButton(Glyph.RESET, stringResource(R.string.zones_reset), onReset)
            GlyphButton(Glyph.TURN, stringResource(R.string.zones_turn), onTurn)
            Spacer(Modifier.weight(1f))
            QuietButton(stringResource(R.string.zones_done), onDone, filled = true)
        }
    }
}

/** A kind of zone, in its colour; the selected zone's kind is outlined. */
@Composable
private fun KindButton(kind: Zone, glyph: Glyph, description: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val palette = LocalPalette.current
    val tint = Color(kind.tint)
    val shape = RoundedCornerShape(10.dp)
    Box(
        Modifier
            .size(48.dp)
            .clip(shape)
            .background(tint.copy(alpha = if (enabled) 0.3f else 0.12f))
            .border(if (selected) 2.dp else 1.dp, if (selected) palette.text else tint.copy(alpha = if (enabled) 0.9f else 0.3f), shape)
            .clickable(enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .semantics {
                this.selected = selected
                contentDescription = description
            },
        contentAlignment = Alignment.Center,
    ) {
        // Forward and back are the book's directions: the arrows stay as on the page.
        GlyphIcon(glyph, if (enabled) palette.text else palette.faint, mirrorInRtl = false)
    }
}

/** Where a new zone covers the least of the others, the middle of the page winning a tie. */
private fun freeSpot(taken: List<Area>): Area {
    val width = 0.34f
    val height = 0.16f
    val steps = 20
    return (0..steps).flatMap { i -> (0..steps).map { j -> i to j } }
        .map { (i, j) ->
            val left = (1f - width) * i / steps
            val top = (1f - height) * j / steps
            Area(left, top, left + width, top + height)
        }
        .minBy { spot ->
            val covered = taken.sumOf { other ->
                val w = (minOf(spot.right, other.right) - maxOf(spot.left, other.left)).coerceAtLeast(0f)
                val h = (minOf(spot.bottom, other.bottom) - maxOf(spot.top, other.top)).coerceAtLeast(0f)
                (w * h).toDouble()
            }
            val cx = (spot.left + spot.right) / 2 - 0.5f
            val cy = (spot.top + spot.bottom) / 2 - 0.5f
            covered * 1000 + cx * cx + cy * cy
        }
}

/**
 * The zones that answer taps now, over the page while the menu is open: the reader sees where the
 * page turns, scrolls and opens the menu without going to Settings. Taps pass through to what is
 * under it. [coveredFrom]: where the menu's sheet begins, in pixels from the top; a zone's name sits
 * in the part of it above the sheet, and a zone wholly under the sheet is not named.
 */
@Composable
fun ZoneMap(zones: TapZones, scrolling: Boolean, coveredFrom: Float, modifier: Modifier = Modifier) {
    val palette = LocalPalette.current
    val measurer = rememberTextMeasurer()
    val labelStyle = Type.sans(13.sp, FontWeight.Medium)
    val labels = zoneLabels()
    Canvas(modifier.fillMaxSize()) {
        val shown = zones.of(landscape = size.width > size.height).filter { it.action.activeWhen(scrolling) }
        // In order: where zones overlap, the later one is on top, as it is for taps.
        shown.forEach { drawZoneShape(it.action, it.area.toRect(size)) }
        for (zone in shown) {
            val rect = zone.area.toRect(size)
            val bottom = minOf(rect.bottom, coveredFrom)
            val text = measurer.measure(labels.getValue(zone.action), labelStyle)
            if (bottom - rect.top < text.size.height) continue
            drawZoneLabel(text, Offset(rect.center.x, (rect.top + bottom) / 2), palette.background)
        }
    }
}

@Composable
private fun zoneLabels(): Map<Zone, String> = mapOf(
    Zone.BACK to stringResource(R.string.zone_back),
    Zone.FORWARD to stringResource(R.string.zone_forward),
    Zone.MENU to stringResource(R.string.zone_menu),
    Zone.SCROLL to stringResource(R.string.zone_scroll),
)

/** A zone as the page shows it: a light patch of its colour with an outline of the same colour. */
private fun DrawScope.drawZoneShape(zone: Zone, rect: Rect) {
    val tint = Color(zone.tint)
    val radius = CornerRadius(12.dp.toPx())
    drawRoundRect(tint.copy(alpha = 0.22f), rect.topLeft, rect.size, radius)
    drawRoundRect(tint.copy(alpha = 0.9f), rect.topLeft, rect.size, radius, Stroke(1.5.dp.toPx()))
}

/** A zone's name centred on [center], on a pill of the page's [background] so it reads over the text. */
private fun DrawScope.drawZoneLabel(text: TextLayoutResult, center: Offset, background: Color) {
    val padH = 10.dp.toPx()
    val padV = 4.dp.toPx()
    val pill = Size(text.size.width + padH * 2, text.size.height + padV * 2)
    val topLeft = Offset(center.x - pill.width / 2, center.y - pill.height / 2)
    drawRoundRect(background.copy(alpha = 0.92f), topLeft, pill, CornerRadius(pill.height / 2))
    drawText(text, topLeft = Offset(topLeft.x + padH, topLeft.y + padV))
}

private fun Area.toRect(size: Size) = Rect(left * size.width, top * size.height, right * size.width, bottom * size.height)

/** Grey bars where the lines of a page would be: the zones are laid out over text, not over nothing. */
private fun DrawScope.drawPageLines(color: Color, landscape: Boolean) {
    val side = (if (landscape) 96.dp else 28.dp).toPx()
    val step = 26.dp.toPx()
    val bar = 9.dp.toPx()
    var y = 40.dp.toPx()
    var line = 0
    while (y + bar < size.height - 24.dp.toPx()) {
        // Every seventh line ends a paragraph: shorter, then a gap.
        val end = line % 7 == 6
        val width = (size.width - side * 2) * if (end) 0.55f else 1f
        drawRoundRect(color, Offset(side, y), Size(width, bar), CornerRadius(bar / 2))
        y += if (end) step * 1.5f else step
        line++
    }
}

/**
 * Actions on the editor for screen readers: choose the next zone, move the chosen one a step, make it
 * larger or smaller. A step is a twentieth of the screen; the size never goes under the editor's minimum.
 */
@Composable
private fun zoneActions(
    draft: List<TapZone>,
    selected: Int?,
    labels: Map<Zone, String>,
    onSelect: (Int) -> Unit,
    onChange: (Int, Area) -> Unit,
): Modifier {
    val next = stringResource(R.string.zones_a11y_next)
    val left = stringResource(R.string.zones_a11y_left)
    val right = stringResource(R.string.zones_a11y_right)
    val up = stringResource(R.string.zones_a11y_up)
    val down = stringResource(R.string.zones_a11y_down)
    val larger = stringResource(R.string.zones_a11y_larger)
    val smaller = stringResource(R.string.zones_a11y_smaller)
    val described = selected?.let { draft.getOrNull(it) }?.let { labels.getValue(it.action) }
    return Modifier.semantics {
        contentDescription = described ?: ""
        customActions = buildList {
            if (draft.isNotEmpty()) add(CustomAccessibilityAction(next) { onSelect(((selected ?: -1) + 1) % draft.size); true })
            val index = selected ?: return@buildList
            val area = draft.getOrNull(index)?.area ?: return@buildList
            fun move(dx: Float, dy: Float): Boolean {
                val l = (area.left + dx).coerceIn(0f, 1f - area.width)
                val t = (area.top + dy).coerceIn(0f, 1f - area.height)
                onChange(index, Area(l, t, l + area.width, t + area.height))
                return true
            }
            fun grow(by: Float): Boolean {
                val w = (area.width + by).coerceIn(A11Y_MIN, 1f)
                val h = (area.height + by).coerceIn(A11Y_MIN, 1f)
                val l = (area.left - (w - area.width) / 2).coerceIn(0f, 1f - w)
                val t = (area.top - (h - area.height) / 2).coerceIn(0f, 1f - h)
                onChange(index, Area(l, t, l + w, t + h))
                return true
            }
            add(CustomAccessibilityAction(left) { move(-A11Y_STEP, 0f) })
            add(CustomAccessibilityAction(right) { move(A11Y_STEP, 0f) })
            add(CustomAccessibilityAction(up) { move(0f, -A11Y_STEP) })
            add(CustomAccessibilityAction(down) { move(0f, A11Y_STEP) })
            add(CustomAccessibilityAction(larger) { grow(A11Y_STEP) })
            add(CustomAccessibilityAction(smaller) { grow(-A11Y_STEP) })
        }
    }
}

private const val A11Y_STEP = 0.05f
private const val A11Y_MIN = 0.1f
