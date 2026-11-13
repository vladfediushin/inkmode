package app.inkmode.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.material3.DropdownMenu
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.runtime.mutableFloatStateOf
import app.inkmode.TapZones
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.Typeface as ComposeTypeface
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.draw.scale
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.ime
import app.inkmode.reader.SearchResult
import kotlinx.coroutines.delay
import androidx.compose.foundation.layout.imePadding
import androidx.compose.ui.text.SpanStyle as TextSpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.Path
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.border
import app.inkmode.data.Bookmark
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.inkmode.Appearance
import app.inkmode.CropMode
import app.inkmode.CustomFonts
import app.inkmode.ReaderApp
import app.inkmode.fixed.FixedMode
import app.inkmode.FontChoice
import app.inkmode.Margins
import app.inkmode.Orientation
import app.inkmode.MenuPanel
import app.inkmode.R
import app.inkmode.ReaderPrefs
import app.inkmode.Tone
import app.inkmode.model.Book
import app.inkmode.model.Position
import app.inkmode.reader.MenuInfo
import app.inkmode.reader.Place
import java.text.NumberFormat
import kotlin.math.roundToInt

private val SheetShape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)

/**
 * The menu over the page, rising from the bottom in 150 ms. A tap anywhere else closes it; time
 * spent here changes nothing.
 */
@Composable
fun MenuOverlay(
    panel: MenuPanel,
    info: MenuInfo?,
    book: Book?,
    appearance: Appearance,
    onClose: () -> Unit,
    onPanel: (MenuPanel) -> Unit,
    onJump: (Position) -> Unit,
    /** Where the slider would lead, while it is dragged. */
    onPreview: (Float) -> Place?,
    onSeek: (Float) -> Unit,
    onJumpBack: () -> Unit,
    bookmarks: List<Bookmark>,
    onToggleBookmark: (onPage: List<Bookmark>) -> Unit,
    onRemoveBookmark: (Bookmark) -> Unit,
    /** How the menu names a bookmark's place. */
    onPlace: (Position) -> Place?,
    onSearch: suspend (String) -> List<SearchResult>,
    onAppearance: (persist: Boolean, change: (Appearance) -> Appearance) -> Unit,
    /** How a PDF's margins are cropped. */
    cropMode: CropMode,
    onCropMode: (CropMode) -> Unit,
    onEditCrop: () -> Unit,
    onExit: () -> Unit,
    /** Fonts the reader added, a way to add more and to remove one. */
    customFonts: List<CustomFonts.Family> = emptyList(),
    onAddFont: () -> Unit = {},
    onDeleteFont: (CustomFonts.Family) -> Unit = {},
    /** The page's zones, shown over it while the main menu is open: those of [scrolling] or of turning. */
    tapZones: TapZones? = null,
    scrolling: Boolean = false,
) {
    val palette = LocalPalette.current
    // Keeps the content while the sheet slides away.
    var shown by remember { mutableStateOf(MenuPanel.MAIN) }
    if (panel != MenuPanel.NONE) shown = panel
    // Where the sheet begins, from the top of the screen: zone names stay above it.
    var sheetTop by remember { mutableFloatStateOf(Float.MAX_VALUE) }
    var top by remember { mutableFloatStateOf(0f) }

    Box(Modifier.fillMaxSize().onGloballyPositioned { top = it.positionInRoot().y }) {
        if (panel != MenuPanel.NONE) {
            Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { onClose() } })
        }
        // Only with the main menu: contents and appearance cover the page or are about how it looks.
        if (tapZones != null) {
            AnimatedVisibility(visible = panel == MenuPanel.MAIN, enter = fadeIn(tween(150)), exit = fadeOut(tween(120))) {
                ZoneMap(tapZones, scrolling, coveredFrom = sheetTop - top)
            }
        }
        AnimatedVisibility(
            visible = panel != MenuPanel.NONE,
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = slideInVertically(tween(150)) { it / 4 } + fadeIn(tween(150)),
            exit = slideOutVertically(tween(120)) { it / 4 } + fadeOut(tween(120)),
        ) {
            BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.BottomCenter) {
                val maxListHeight = maxHeight * 0.6f
                val screenHeight = maxHeight
                // Landscape: the screen is low, so the menu spreads sideways instead of covering the page.
                val wide = maxWidth > maxHeight
                Column(
                    Modifier
                        .widthIn(max = if (wide) 760.dp else 560.dp)
                        .fillMaxWidth()
                        .sheetSurface(palette)
                        .onGloballyPositioned { sheetTop = it.positionInRoot().y }
                        // Taps on the sheet itself stay here instead of closing it.
                        .pointerInput(Unit) { detectTapGestures { } }
                        .windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom)),
                ) {
                    when (shown) {
                        MenuPanel.CONTENTS -> {
                            Contents(
                                book, info, bookmarks, onPlace, onSearch, maxListHeight, screenHeight,
                                onBack = { onPanel(MenuPanel.MAIN) }, onJump = onJump, onRemoveBookmark = onRemoveBookmark,
                            )
                            Spacer(Modifier.height(12.dp))
                        }
                        MenuPanel.APPEARANCE -> {
                            AppearancePanel(
                                appearance, wide, fixed = book?.fixed != null, cropMode, onCropMode, onEditCrop, screenHeight * 0.85f,
                                onBack = { onPanel(MenuPanel.MAIN) }, onAppearance = onAppearance,
                                customFonts = customFonts, onAddFont = onAddFont, onDeleteFont = onDeleteFont,
                            )
                            Spacer(Modifier.height(12.dp))
                        }
                        else -> {
                            val here = info?.here?.position
                            val onPage = if (here == null) emptyList()
                                else bookmarks.filter { it.position >= here && info.pageEnd.let { end -> end == null || it.position < end } }
                            MainMenu(info, wide, onPanel, onPreview, onSeek, onJumpBack, onPage.isNotEmpty(), { onToggleBookmark(onPage) }, onExit)
                        }
                    }
                }
            }
        }
    }
}

/**
 * Where the reader is and the ways to move: the chapter, the page and its count over a slider
 * through the whole book, then contents, appearance, the bookmark and exit. Dragging the slider
 * names the place it leads to; letting go opens it, and the info line then offers the way back.
 * [wide]: one row, the slider between the buttons and exit; otherwise a stack of three.
 */
@Composable
private fun MainMenu(
    info: MenuInfo?,
    wide: Boolean,
    onPanel: (MenuPanel) -> Unit,
    onPreview: (Float) -> Place?,
    onSeek: (Float) -> Unit,
    onJumpBack: () -> Unit,
    marked: Boolean,
    onToggleBookmark: () -> Unit,
    onExit: () -> Unit,
) {
    var dragged by remember { mutableStateOf<Float?>(null) }
    val place = dragged?.let(onPreview) ?: info?.here
    val where = placeLabel(place, info?.pageCount)
    val progress = @Composable { modifier: Modifier ->
        Column(modifier) {
            InfoLine(place, where, info?.pageCount, info?.returnTo, onJumpBack)
            // The book runs left to right like its pages and tap zones, also in a right-to-left interface.
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                BookSlider(
                    value = dragged ?: info?.progress ?: 0f,
                    marks = info?.chapterMarks.orEmpty(),
                    state = where,
                    onDrag = { dragged = it },
                    onRelease = {
                        dragged?.let(onSeek)
                        dragged = null
                    },
                )
            }
        }
    }
    val goTo = stringResource(R.string.menu_go_to)
    val appearanceLabel = stringResource(R.string.appearance_title)
    val aa = stringResource(R.string.menu_appearance_short)
    val exit = stringResource(R.string.menu_exit)
    val hold = stringResource(R.string.menu_hold_short)
    val gap = Arrangement.spacedBy(MenuGap)
    if (wide) {
        Row(Modifier.fillMaxWidth().padding(10.dp), horizontalArrangement = gap, verticalAlignment = Alignment.CenterVertically) {
            MenuButton(goTo, 16.sp, { onPanel(MenuPanel.CONTENTS) }, Modifier.widthIn(min = 76.dp))
            MenuButton(aa, 18.sp, { onPanel(MenuPanel.APPEARANCE) }, Modifier.width(MenuButtonHeight), appearanceLabel)
            BookmarkButton(marked, onToggleBookmark, Modifier.width(MenuButtonHeight))
            progress(Modifier.weight(1f).padding(horizontal = 10.dp))
            HoldButton(exit, null, onExit, Modifier.width(114.dp), sublabel = hold)
        }
        return
    }
    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 16.dp), verticalArrangement = gap) {
        progress(Modifier.padding(horizontal = 4.dp))
        Row(horizontalArrangement = gap) {
            MenuButton(goTo, 16.sp, { onPanel(MenuPanel.CONTENTS) }, Modifier.weight(1f))
            MenuButton(aa, 18.sp, { onPanel(MenuPanel.APPEARANCE) }, Modifier.weight(1f), appearanceLabel)
            BookmarkButton(marked, onToggleBookmark, Modifier.width(64.dp))
        }
        HoldButton(exit, null, onExit, Modifier.fillMaxWidth(), sublabel = hold)
    }
}

/**
 * The chapter on the left; on the right the page, "12 / 340 · 4%", and after a jump the way back
 * before it, so the way back never takes a row of its own.
 */
@Composable
private fun InfoLine(place: Place?, where: String, pageCount: Int?, returnTo: Place?, onJumpBack: () -> Unit) {
    val palette = LocalPalette.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            place?.chapterTitle.orEmpty(),
            Modifier.weight(1f),
            style = Type.sans(14.sp, FontWeight.SemiBold),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        returnTo?.let { back ->
            val label = if (back.page != null) stringResource(R.string.menu_back_to_page, back.page)
                else stringResource(R.string.menu_back_to_percent, back.percent)
            Text(
                "← $label",
                Modifier
                    .padding(start = 8.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(role = Role.Button, onClick = onJumpBack)
                    .padding(horizontal = 8.dp, vertical = 10.dp),
                style = Type.sans(13.sp, FontWeight.SemiBold),
                maxLines = 1,
            )
        }
        val count = if (place?.page != null && pageCount != null) {
            "${place.page} / $pageCount · " + stringResource(R.string.library_percent, place.percent)
        } else where
        Text(
            count,
            Modifier.padding(start = 8.dp).semantics { contentDescription = where },
            style = Type.sans(13.sp, color = palette.muted),
            maxLines = 1,
        )
    }
}

/** "Page 12 of 340" once the pages are counted, "Read 73%" until then. */
@Composable
private fun placeLabel(place: Place?, pageCount: Int?): String =
    if (place?.page != null && pageCount != null) stringResource(R.string.menu_page_of, place.page, pageCount)
    else stringResource(R.string.menu_progress, place?.percent ?: 0)

/** A button of the menu: 56 high, on the page's colour so it stands out of the panel. */
@Composable
private fun MenuButton(text: String, size: androidx.compose.ui.unit.TextUnit, onClick: () -> Unit, modifier: Modifier, description: String? = null) {
    val palette = LocalPalette.current
    Box(
        modifier
            .heightIn(min = MenuButtonHeight)
            .clip(MenuButtonShape)
            .background(palette.background, MenuButtonShape)
            .border(1.dp, palette.line, MenuButtonShape)
            .clickable(role = Role.Button, onClick = onClick)
            .then(if (description != null) Modifier.semantics { contentDescription = description } else Modifier)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = Type.sans(size, color = palette.text), maxLines = 1)
    }
}

/**
 * The place in the book: a thin track, dark up to the thumb, and a round thumb ringed in the
 * panel's colour. 28 high, so it fits the one-row menu in landscape.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BookSlider(
    value: Float,
    marks: List<Float>,
    state: String,
    onDrag: (Float) -> Unit,
    onRelease: () -> Unit,
    label: String = stringResource(R.string.menu_seek),
) {
    val palette = LocalPalette.current
    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) {
        Slider(
            value = value,
            onValueChange = onDrag,
            onValueChangeFinished = onRelease,
            modifier = Modifier
                .fillMaxWidth()
                // The track stays thin; the height is for the finger.
                .height(SliderHeight)
                .semantics {
                    contentDescription = label
                    stateDescription = state
                },
            thumb = {
                Canvas(Modifier.size(ThumbSize)) {
                    drawCircle(palette.surface)
                    drawCircle(palette.text, radius = size.minDimension / 2 - ThumbRing.toPx())
                }
            },
            track = { sliderState ->
                val range = sliderState.valueRange
                val fraction = ((sliderState.value - range.start) / (range.endInclusive - range.start)).coerceIn(0f, 1f)
                // The slider puts its start on the right in a right-to-left interface; so does the fill.
                val mirror = LocalLayoutDirection.current == LayoutDirection.Rtl
                Canvas(Modifier.fillMaxWidth().height(TrackHeight).then(if (mirror) Modifier.scale(scaleX = -1f, scaleY = 1f) else Modifier)) {
                    val radius = CornerRadius(size.height / 2)
                    drawRoundRect(palette.line, cornerRadius = radius)
                    drawRoundRect(palette.text, size = Size(size.width * fraction, size.height), cornerRadius = radius)
                    drawChapterMarks(marks, fraction, onRead = palette.surface, onUnread = palette.muted)
                }
            },
        )
    }
}

/**
 * A dot where each chapter starts, light on the read part of the track, dark on the rest. Of
 * chapters too close together only the first gets a dot, so short ones do not merge into a line.
 */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawChapterMarks(marks: List<Float>, value: Float, onRead: Color, onUnread: Color) {
    val radius = MarkRadius.toPx()
    val gap = MarkGap.toPx()
    // Not closer to the ends than the track's rounded caps.
    val inset = size.height / 2
    var last = Float.NEGATIVE_INFINITY
    for (mark in marks) {
        val x = inset + (size.width - 2 * inset) * mark
        if (x - last < gap) continue
        last = x
        drawCircle(if (mark <= value) onRead else onUnread, radius, Offset(x, size.height / 2))
    }
}

private val MenuGap = 8.dp
private val MenuButtonHeight = 56.dp
private val MenuButtonShape = RoundedCornerShape(14.dp)
private val TrackHeight = 6.dp
private val SliderHeight = 40.dp
private val ThumbSize = 22.dp
private val ThumbRing = 4.dp

/**
 * A panel rising over the page: the menu and the footnote alike. Rounded top, a soft shadow upwards,
 * the panel colour and a hairline along the top and sides.
 */
internal fun Modifier.sheetSurface(palette: Palette): Modifier = this
    .shadow(10.dp, SheetShape, clip = false, ambientColor = palette.shade, spotColor = palette.shade)
    .clip(SheetShape)
    .background(palette.surface)
    .sheetEdge(palette.line)

/** The sheet's outline along its rounded top and sides; the bottom edge, at the screen's, has none. */
private fun Modifier.sheetEdge(color: Color): Modifier = drawWithContent {
    drawContent()
    val stroke = 1.dp.toPx()
    // Drawn twice as thick and taller than the sheet: the clip keeps the inner half and drops the bottom.
    val outline = SheetShape.createOutline(Size(size.width, size.height + 2 * stroke), layoutDirection, this)
    drawOutline(outline, color, style = Stroke(2 * stroke))
}

private val MarkRadius = 1.5.dp
private val MarkGap = 10.dp

@Composable
private fun PanelHeader(title: String, onBack: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 24.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        GlyphButton(Glyph.BACK, stringResource(R.string.menu_back), onBack)
        Spacer(Modifier.width(4.dp))
        Text(title, style = Type.sans(18.sp, FontWeight.Medium))
    }
}

/** The contents and the bookmarks, one tab each; a tap on an entry opens its page. */
@Composable
private fun Contents(
    book: Book?,
    info: MenuInfo?,
    bookmarks: List<Bookmark>,
    onPlace: (Position) -> Place?,
    onSearch: suspend (String) -> List<SearchResult>,
    maxHeight: androidx.compose.ui.unit.Dp,
    screenHeight: androidx.compose.ui.unit.Dp,
    onBack: () -> Unit,
    onJump: (Position) -> Unit,
    onRemoveBookmark: (Bookmark) -> Unit,
) {
    var tab by rememberSaveable { mutableStateOf(ContentsTab.TOC) }
    Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 16.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        GlyphButton(Glyph.BACK, stringResource(R.string.menu_back), onBack)
        Spacer(Modifier.width(4.dp))
        // Tab names run long in some languages (Tamil, Malayalam): the row scrolls instead of breaking a word.
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState())) {
            Tab(stringResource(R.string.menu_contents), tab == ContentsTab.TOC) { tab = ContentsTab.TOC }
            Tab(stringResource(R.string.menu_bookmarks), tab == ContentsTab.BOOKMARKS) { tab = ContentsTab.BOOKMARKS }
            Tab(stringResource(R.string.menu_search), tab == ContentsTab.SEARCH) { tab = ContentsTab.SEARCH }
        }
    }
    when (tab) {
        ContentsTab.TOC -> Toc(book, info, maxHeight, onJump)
        ContentsTab.BOOKMARKS -> Bookmarks(bookmarks, onPlace, maxHeight, onJump, onRemoveBookmark)
        ContentsTab.SEARCH -> Search(onSearch, screenHeight, onJump)
    }
}

private enum class ContentsTab { TOC, BOOKMARKS, SEARCH }

/**
 * Search through the book as you type: from the second character, after a short pause. Each
 * result shows the words around the match, the match in bold, and where it is.
 */
@Composable
private fun Search(onSearch: suspend (String) -> List<SearchResult>, screenHeight: androidx.compose.ui.unit.Dp, onJump: (Position) -> Unit) {
    val palette = LocalPalette.current
    var query by rememberSaveable { mutableStateOf("") }
    var results by remember { mutableStateOf<List<SearchResult>?>(null) }
    LaunchedEffect(query) {
        if (query.trim().length < MIN_QUERY) {
            results = null
            return@LaunchedEffect
        }
        delay(SEARCH_PAUSE_MS)
        results = onSearch(query)
    }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    BasicTextField(
        value = query,
        onValueChange = { query = it },
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 8.dp)
            .focusRequester(focus),
        textStyle = Type.sans(17.sp),
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        cursorBrush = SolidColor(palette.text),
        decorationBox = { field ->
            Box(
                Modifier
                    .fillMaxWidth()
                    .border(1.dp, palette.outline, ButtonShape)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
            ) {
                if (query.isEmpty()) Text(stringResource(R.string.search_hint), style = Type.sans(17.sp, color = palette.muted))
                field()
            }
        },
    )
    val found = results
    when {
        found == null -> Unit
        found.isEmpty() -> Text(
            stringResource(R.string.search_nothing),
            Modifier.padding(horizontal = 24.dp, vertical = 12.dp),
            style = Type.sans(16.sp, color = palette.muted),
        )
        else -> {
            // What the keyboard, the tabs and the field leave of the screen, so the field stays in sight.
            val keyboard = WindowInsets.ime.asPaddingValues().calculateBottomPadding()
            val room = if (keyboard > 0.dp) screenHeight - keyboard - SEARCH_CHROME else screenHeight * 0.6f
            LazyColumn(Modifier.heightIn(max = room.coerceAtLeast(MIN_RESULTS_HEIGHT)).fillMaxWidth()) {
            itemsIndexed(found) { _, result ->
                val hit = result.hit
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(role = Role.Button) { onJump(hit.position) }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                ) {
                    val snippet = buildAnnotatedString {
                        append(hit.snippet)
                        addStyle(TextSpanStyle(fontWeight = FontWeight.Bold), hit.start, hit.end)
                    }
                    Text(snippet, style = Type.serif(16.sp), maxLines = 3, overflow = TextOverflow.Ellipsis)
                    result.place?.let { place ->
                        val where = if (place.page != null) stringResource(R.string.bookmark_page, place.page) else stringResource(R.string.library_percent, place.percent)
                        Text(
                            listOfNotNull(where, place.chapterTitle).joinToString(" · "),
                            Modifier.padding(top = 2.dp),
                            style = Type.sans(14.sp, color = palette.muted),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            }
        }
    }
}

private val MIN_RESULTS_HEIGHT = 120.dp
/** The tabs, the field and a margin above the sheet. */
private val SEARCH_CHROME = 200.dp
private const val MIN_QUERY = 2
private const val SEARCH_PAUSE_MS = 300L

@Composable
private fun Tab(title: String, selected: Boolean, onClick: () -> Unit) {
    val palette = LocalPalette.current
    Text(
        title,
        Modifier
            .clip(RoundedCornerShape(10.dp))
            .selectable(selected, role = Role.Tab, onClick = onClick)
            // The chosen tab is underlined in ink, not told by its colour alone.
            .drawWithContent {
                drawContent()
                if (selected) {
                    val stroke = 2.dp.toPx()
                    val inset = 8.dp.toPx()
                    drawLine(palette.text, Offset(inset, size.height - stroke * 2), Offset(size.width - inset, size.height - stroke * 2), stroke)
                }
            }
            .padding(horizontal = 8.dp, vertical = 12.dp),
        style = Type.sans(18.sp, FontWeight.Medium, if (selected) palette.text else palette.muted),
        maxLines = 1,
        softWrap = false,
    )
}

@Composable
private fun Toc(book: Book?, info: MenuInfo?, maxHeight: androidx.compose.ui.unit.Dp, onJump: (Position) -> Unit) {
    val palette = LocalPalette.current
    val toc = book?.toc.orEmpty()
    if (toc.isEmpty()) {
        Text(
            stringResource(R.string.menu_no_contents),
            Modifier.padding(horizontal = 24.dp, vertical = 20.dp),
            style = Type.sans(16.sp, color = palette.muted),
        )
        return
    }
    val current = info?.tocIndex ?: -1
    val pages = info?.tocPages
    val state = rememberLazyListState(initialFirstVisibleItemIndex = (current - 2).coerceAtLeast(0))
    LazyColumn(Modifier.heightIn(max = maxHeight).fillMaxWidth().padding(top = 4.dp), state = state) {
        itemsIndexed(toc) { index, entry ->
            val isCurrent = index == current
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp)
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (isCurrent) palette.line.copy(alpha = 0.6f) else Color.Transparent)
                    .clickable(role = Role.Button) { onJump(entry.position) }
                    .padding(start = 12.dp + 18.dp * entry.level.coerceAtMost(4), end = 12.dp, top = 11.dp, bottom = 11.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        entry.title,
                        Modifier.weight(1f),
                        style = if (entry.level == 0) Type.serif(17.sp) else Type.sans(16.sp, color = palette.text.copy(alpha = 0.9f)),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    // Page numbers come once the book is counted; until then the titles have the whole width.
                    pages?.getOrNull(index)?.let { page ->
                        Text(page.toString(), Modifier.padding(start = 12.dp), style = Type.sans(15.sp, color = palette.muted))
                    }
                }
            }
        }
    }
}

@Composable
private fun Bookmarks(
    bookmarks: List<Bookmark>,
    onPlace: (Position) -> Place?,
    maxHeight: androidx.compose.ui.unit.Dp,
    onJump: (Position) -> Unit,
    onRemove: (Bookmark) -> Unit,
) {
    val palette = LocalPalette.current
    if (bookmarks.isEmpty()) {
        Text(
            stringResource(R.string.menu_no_bookmarks),
            Modifier.padding(horizontal = 24.dp, vertical = 20.dp),
            style = Type.sans(16.sp, color = palette.muted),
        )
        return
    }
    LazyColumn(Modifier.heightIn(max = maxHeight).fillMaxWidth().padding(top = 4.dp)) {
        itemsIndexed(bookmarks, key = { _, it -> it.id }) { _, bookmark ->
            val place = onPlace(bookmark.position)
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(role = Role.Button) { onJump(bookmark.position) }
                    .padding(start = 12.dp, top = 10.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(bookmark.snippet, style = Type.serif(16.sp), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (place != null) {
                        val where = if (place.page != null) stringResource(R.string.bookmark_page, place.page) else stringResource(R.string.library_percent, place.percent)
                        Text(
                            listOfNotNull(where, place.chapterTitle).joinToString(" · "),
                            Modifier.padding(top = 2.dp),
                            style = Type.sans(14.sp, color = palette.muted),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                GlyphButton(Glyph.CLOSE, stringResource(R.string.bookmark_remove), { onRemove(bookmark) })
            }
        }
    }
}

/** Marks the current page; filled while it is marked, and then a tap removes the mark. */
@Composable
private fun BookmarkButton(marked: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val palette = LocalPalette.current
    val label = stringResource(if (marked) R.string.bookmark_remove_here else R.string.bookmark_add)
    Box(
        modifier
            .height(MenuButtonHeight)
            .clip(MenuButtonShape)
            .background(palette.background, MenuButtonShape)
            .border(1.dp, palette.line, MenuButtonShape)
            .toggleable(marked, role = Role.Switch) { onClick() }
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(width = 11.dp, height = 16.5.dp)) {
            val w = size.width
            val h = size.height
            val ribbon = Path().apply {
                moveTo(0f, 0f)
                lineTo(w, 0f)
                lineTo(w, h)
                lineTo(w / 2, h * 0.72f)
                lineTo(0f, h)
                close()
            }
            if (marked) drawPath(ribbon, palette.text) else drawPath(ribbon, palette.text, style = Stroke(1.65.dp.toPx(), join = StrokeJoin.Round))
        }
    }
}

@Composable
private fun AppearancePanel(
    appearance: Appearance,
    /** Two columns of settings, so the panel fits a landscape screen. */
    wide: Boolean,
    /** A PDF: its text is not laid out, so font, size, margins, spacing and alignment do not apply. */
    fixed: Boolean,
    cropMode: CropMode,
    onCropMode: (CropMode) -> Unit,
    onEditCrop: () -> Unit,
    /** The panel's height at most, header included: with large system text the rows scroll. */
    maxHeight: androidx.compose.ui.unit.Dp,
    onBack: () -> Unit,
    onAppearance: (persist: Boolean, change: (Appearance) -> Appearance) -> Unit,
    customFonts: List<CustomFonts.Family>,
    onAddFont: () -> Unit,
    onDeleteFont: (CustomFonts.Family) -> Unit,
) {
    val palette = LocalPalette.current
    val fonts = LocalReaderFonts.current
    fun set(change: (Appearance) -> Appearance) = onAppearance(true, change)

    val tone: @Composable () -> Unit = {
            SettingRow(stringResource(R.string.appearance_tone)) {
                for (tone in Tone.entries) {
                    ChoiceChip(
                        selected = appearance.tone == tone,
                        onClick = { set { it.copy(tone = tone) } },
                        modifier = Modifier.weight(1f),
                        background = Color(tone.background),
                    ) {
                        ChipText(stringResource(tone.label), Type.sans(14.sp, color = Color(tone.text)))
                    }
                }
            }
        }
    val text: List<@Composable () -> Unit> = listOf(
        {
            SettingRow(stringResource(R.string.appearance_flow)) {
                for (scroll in listOf(false, true)) {
                    ChoiceChip(appearance.textScroll == scroll, { set { it.copy(textScroll = scroll) } }, Modifier.weight(1f)) {
                        ChipText(stringResource(if (scroll) R.string.flow_scroll else R.string.flow_pages), Type.sans(14.sp))
                    }
                }
            }
        },
        {
            FontRow(appearance, customFonts, set = ::set, onAdd = onAddFont, onDelete = onDeleteFont)
        },
        {
            SettingRow(stringResource(R.string.appearance_size)) {
                val step = appearance.sizeStep
                GlyphButton(Glyph.MINUS, stringResource(R.string.size_smaller), { set { it.copy(sizeStep = step - 1) } }, enabled = step > 0)
                Text(
                    appearance.textSizeSp.roundToInt().toString(),
                    Modifier.weight(1f),
                    style = Type.sans(17.sp, FontWeight.Medium),
                    textAlign = TextAlign.Center,
                )
                GlyphButton(Glyph.PLUS, stringResource(R.string.size_larger), { set { it.copy(sizeStep = step + 1) } }, enabled = step < ReaderPrefs.TEXT_SIZES_SP.lastIndex)
            }
        },
        {
            SettingRow(stringResource(R.string.appearance_margins)) {
                for (margins in Margins.entries) {
                    ChoiceChip(appearance.margins == margins, { set { it.copy(margins = margins) } }, Modifier.weight(1f)) {
                        ChipText(stringResource(margins.label), Type.sans(14.sp))
                    }
                }
            }
        },
        {
            SettingRow(stringResource(R.string.appearance_spacing)) {
                val format = remember { NumberFormat.getNumberInstance().apply { minimumFractionDigits = 1; maximumFractionDigits = 1 } }
                ReaderPrefs.LINE_SPACINGS.forEachIndexed { index, spacing ->
                    ChoiceChip(appearance.spacingStep == index, { set { it.copy(spacingStep = index) } }, Modifier.weight(1f)) {
                        ChipText(format.format(spacing), Type.sans(15.sp))
                    }
                }
            }
        },
        {
            SettingRow(stringResource(R.string.appearance_alignment)) {
                ChoiceChip(!appearance.justify, { set { it.copy(justify = false) } }, Modifier.weight(1f)) {
                    ChipText(stringResource(R.string.alignment_left), Type.sans(14.sp))
                }
                ChoiceChip(appearance.justify, { set { it.copy(justify = true) } }, Modifier.weight(1f)) {
                    ChipText(stringResource(R.string.alignment_justified), Type.sans(14.sp))
                }
            }
        },
    )
    val screen: List<@Composable () -> Unit> = listOf(
        {
            SettingRow(stringResource(R.string.appearance_orientation)) {
                for (orientation in Orientation.entries) {
                    OrientationChoice(orientation, appearance.orientation) { set { it.copy(orientation = orientation) } }
                }
            }
        },
        {
            BrightnessRow(appearance.brightness, onAppearance)
        },
    )
    val pages: List<@Composable () -> Unit> = listOf(
        {
            SettingRow(stringResource(R.string.appearance_fixed_mode)) {
                for (mode in FixedMode.entries) {
                    ChoiceChip(appearance.fixedMode == mode, { set { it.copy(fixedMode = mode) } }, Modifier.weight(1f)) {
                        ChipText(
                            stringResource(
                                when (mode) {
                                    FixedMode.PAGED -> R.string.fixed_paged
                                    FixedMode.CONTINUOUS -> R.string.fixed_continuous
                                    FixedMode.SCROLL -> R.string.fixed_scroll
                                },
                            ),
                            Type.sans(14.sp),
                        )
                    }
                }
            }
        },
        {
            SettingRow(stringResource(R.string.appearance_columns)) {
                for (byColumn in listOf(true, false)) {
                    ChoiceChip(appearance.fixedColumns == byColumn, { set { it.copy(fixedColumns = byColumn) } }, Modifier.weight(1f)) {
                        ChipText(stringResource(if (byColumn) R.string.columns_split else R.string.columns_whole), Type.sans(14.sp))
                    }
                }
            }
        },
        {
            SettingRow(stringResource(R.string.appearance_crop)) {
                for (mode in CropMode.entries) {
                    // "Manual" always opens the editor: to set the crop first, or to change it.
                    ChoiceChip(cropMode == mode, { if (mode == CropMode.MANUAL) onEditCrop() else onCropMode(mode) }, Modifier.weight(1f)) {
                        ChipText(stringResource(mode.label), Type.sans(14.sp))
                    }
                }
            }
        },
    )
    val rows = if (fixed) listOf(tone) + pages + screen else listOf(tone) + text + screen

    PanelHeader(stringResource(R.string.appearance_title), onBack)
    val spacing = Arrangement.spacedBy(10.dp)
    val scroll = rememberScrollState()
    val body = Modifier
        .heightIn(max = (maxHeight - PANEL_HEADER).coerceAtLeast(160.dp))
        .fadingEdges(scroll)
        .verticalScroll(scroll)
    if (wide) {
        // The text on the left; spacing, edges, the screen and brightness on the right.
        val left = rows.size / 2
        Row(body.padding(start = 24.dp, end = 20.dp, top = 4.dp), horizontalArrangement = Arrangement.spacedBy(28.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = spacing) { rows.take(left).forEach { it() } }
            Column(Modifier.weight(1f), verticalArrangement = spacing) { rows.drop(left).forEach { it() } }
        }
    } else {
        Column(body.padding(start = 24.dp, end = 20.dp, top = 4.dp), verticalArrangement = spacing) { rows.forEach { it() } }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BrightnessRow(brightness: Float, onAppearance: (persist: Boolean, change: (Appearance) -> Appearance) -> Unit) {
    val palette = LocalPalette.current
    val system = brightness < 0f
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            val labelModifier = if (isLargeText()) Modifier.padding(end = 12.dp) else Modifier.width(LabelWidth)
            Text(stringResource(R.string.appearance_brightness), labelModifier, style = Type.sans(15.sp, color = palette.muted))
            Text(
                if (system) stringResource(R.string.brightness_system) else stringResource(R.string.library_percent, (brightness * 100).roundToInt()),
                style = Type.sans(15.sp),
            )
        }
        // The far left of the scale is "as in the system"; the rest is the window's own brightness.
        // The same slider as the place in the book: one look for one kind of control.
        val value = if (system) stringResource(R.string.brightness_system) else stringResource(R.string.library_percent, (brightness * 100).roundToInt())
        BookSlider(
            value = if (system) 0f else brightness,
            marks = emptyList(),
            state = value,
            onDrag = { position ->
                val target = if (position < SYSTEM_SNAP) Appearance.SYSTEM_BRIGHTNESS else position.coerceAtLeast(MIN_BRIGHTNESS)
                onAppearance(false) { it.copy(brightness = target) }
            },
            onRelease = { onAppearance(true) { it } },
            label = stringResource(R.string.appearance_brightness),
        )
    }
}

/** Wide enough for two short words a line ("Crop / margins"); a longer label wraps to a second line instead of being cut. */
private val LabelWidth = 108.dp

/** The panel's header row: back arrow and title. */
private val PANEL_HEADER = 64.dp
private const val LARGE_FONT_SCALE = 1.15f
private const val SYSTEM_SNAP = 0.04f
private const val MIN_BRIGHTNESS = 0.05f

/** Large system text: labels go above their choices, which then have the whole width. */
@Composable
private fun isLargeText() = LocalDensity.current.fontScale > LARGE_FONT_SCALE

@Composable
private fun SettingRow(label: String, content: @Composable RowScope.() -> Unit) {
    val labelStyle = Type.sans(15.sp, color = LocalPalette.current.muted)
    if (isLargeText()) {
        Column(Modifier.fillMaxWidth()) {
            Text(label, style = labelStyle)
            Spacer(Modifier.height(4.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, content = content)
        }
        return
    }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text(label, Modifier.width(LabelWidth).padding(end = 8.dp), style = labelStyle, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, content = content)
    }
}

/** A choice's name on one line, never cut: it shrinks a little instead when the chip is narrow. */
@Composable
internal fun ChipText(text: String, style: TextStyle) {
    BasicText(
        text,
        style = style.copy(textAlign = TextAlign.Center),
        maxLines = 1,
        autoSize = TextAutoSize.StepBased(minFontSize = 10.sp, maxFontSize = style.fontSize, stepSize = 0.5.sp),
    )
}

private val CropMode.label: Int
    get() = when (this) {
        CropMode.AUTO -> R.string.crop_auto
        CropMode.MANUAL -> R.string.crop_manual
        CropMode.NONE -> R.string.crop_none
    }

/**
 * The page's font as one field: the chosen font, named in its own face, and a list under it — the two
 * bundled fonts, the reader's own (each with a cross to remove it) and "Add a font" below a line.
 */
@Composable
private fun FontRow(
    appearance: Appearance,
    customFonts: List<CustomFonts.Family>,
    set: ((Appearance) -> Appearance) -> Unit,
    onAdd: () -> Unit,
    onDelete: (CustomFonts.Family) -> Unit,
) {
    val palette = LocalPalette.current
    val fonts = LocalReaderFonts.current
    val app = LocalContext.current.applicationContext as ReaderApp
    val density = LocalDensity.current
    val label = stringResource(R.string.appearance_font)
    val chosenCustom = appearance.customFont?.let { id -> customFonts.firstOrNull { it.id == id } }
    val faces = remember(customFonts) {
        customFonts.associate { family -> family.id to app.fonts.custom.typeface(family.id)?.let { FontFamily(ComposeTypeface(it)) } }
    }
    var open by remember { mutableStateOf(false) }
    var fieldWidth by remember { mutableStateOf(0.dp) }
    val field: @Composable () -> Unit = {
        val shape = RoundedCornerShape(10.dp)
        Box(Modifier.fillMaxWidth().onSizeChanged { fieldWidth = with(density) { it.width.toDp() } }) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clip(shape)
                    .border(1.dp, palette.outline, shape)
                    .clickable(role = Role.DropdownList) { open = true }
                    .padding(start = 14.dp, end = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val name = chosenCustom?.name ?: appearance.font.label
                val face = if (chosenCustom != null) faces[chosenCustom.id] else fonts.of(appearance.font)
                Text(name, Modifier.weight(1f), style = Type.sans(15.sp).copy(fontFamily = face ?: fonts.sans), maxLines = 1, overflow = TextOverflow.Ellipsis)
                GlyphIcon(Glyph.CHEVRON, palette.muted, Modifier.rotate(90f), mirrorInRtl = false)
            }
            DropdownMenu(
                expanded = open,
                onDismissRequest = { open = false },
                modifier = Modifier.width(fieldWidth),
                shape = RoundedCornerShape(12.dp),
                containerColor = palette.background,
                tonalElevation = 0.dp,
                shadowElevation = 6.dp,
                border = BorderStroke(1.dp, palette.outline),
            ) {
                for (font in FontChoice.entries) {
                    FontMenuItem(font.label, fonts.of(font), chosenCustom == null && appearance.font == font, {
                        open = false
                        set { it.copy(font = font, customFont = null) }
                    })
                }
                for (family in customFonts) {
                    FontMenuItem(family.name, faces[family.id], chosenCustom?.id == family.id, {
                        open = false
                        set { it.copy(customFont = family.id) }
                    }, onRemove = {
                        open = false
                        onDelete(family)
                    })
                }
                Box(Modifier.padding(vertical = 4.dp).fillMaxWidth().height(1.dp).background(palette.line))
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clickable(role = Role.Button) { open = false; onAdd() }
                        .padding(start = 14.dp, end = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.width(30.dp)) { GlyphIcon(Glyph.PLUS, palette.text, Modifier.size(14.dp)) }
                    Text(stringResource(R.string.font_add), style = Type.sans(15.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
    if (isLargeText()) {
        Column(Modifier.fillMaxWidth()) {
            Text(label, style = Type.sans(15.sp, color = palette.muted))
            Spacer(Modifier.height(4.dp))
            field()
        }
    } else {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text(label, Modifier.width(LabelWidth).padding(end = 8.dp), style = Type.sans(15.sp, color = palette.muted), maxLines = 2)
            Box(Modifier.weight(1f)) { field() }
        }
    }
}

/** A font in the list: its name in its own face, a tick when chosen, and a cross for the reader's own. */
@Composable
private fun FontMenuItem(name: String, face: FontFamily?, selected: Boolean, onClick: () -> Unit, onRemove: (() -> Unit)? = null) {
    val palette = LocalPalette.current
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .selectable(selected, role = Role.RadioButton, onClick = onClick)
            .padding(start = 14.dp, end = if (onRemove != null) 2.dp else 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(30.dp)) { if (selected) GlyphIcon(Glyph.DONE, palette.text, Modifier.size(14.dp)) }
        Text(
            name,
            Modifier.weight(1f),
            style = Type.sans(16.sp).let { style -> if (face != null) style.copy(fontFamily = face) else style },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (onRemove != null) GlyphButton(Glyph.CLOSE, stringResource(R.string.font_remove, name), onRemove, size = 44.dp)
    }
}
