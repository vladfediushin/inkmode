package app.inkmode.ui

import android.text.format.Formatter
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.inkmode.ImportProgress
import app.inkmode.R
import app.inkmode.data.BookFormat
import app.inkmode.data.LibraryBook
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.produceState
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import java.io.File
import java.text.DateFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Date

/**
 * The library: the current book large at the top with its cover and Continue, the other books
 * below with small covers. No statistics; a muted percent only for books that have been opened.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LibraryScreen(
    books: List<LibraryBook>?,
    importing: ImportProgress?,
    onOpen: (LibraryBook) -> Unit,
    onAdd: () -> Unit,
    onSettings: () -> Unit,
    onDelete: (LibraryBook) -> Unit,
    coverOf: suspend (Long) -> File?,
) {
    val palette = LocalPalette.current
    var card by remember { mutableStateOf<LibraryBook?>(null) }

    Column(
        Modifier
            .fillMaxSize()
            .background(palette.background)
            // Steady while a ritual hides the bars over it.
            .windowInsetsPadding(WindowInsets.systemBarsIgnoringVisibility),
    ) {
        // Settings and adding books, as two glyphs in the corner: a word in grey down below read as
        // one more caption, not as a way in. The empty library adds with its own big button.
        Row(Modifier.fillMaxWidth().padding(top = 8.dp, start = 14.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Spacer(Modifier.weight(1f))
            GlyphButton(Glyph.SETTINGS, stringResource(R.string.library_settings), onSettings)
            if (!books.isNullOrEmpty()) GlyphButton(Glyph.PLUS, stringResource(R.string.library_add_description), onAdd)
        }
        when {
            // Still loading: the tone alone, rather than a flash of the empty state.
            books == null -> Spacer(Modifier.weight(1f))
            books.isEmpty() -> EmptyLibrary(importing, onAdd, Modifier.weight(1f))
            else -> {
                val list = rememberLazyListState()
                // Faded at both ends: rows pass under neither the corner glyphs nor the screen's edge with a hard cut.
                LazyColumn(Modifier.weight(1f).fillMaxWidth().fadingEdges(list), state = list) {
                    val current = books.first()
                    item(key = current.id) {
                        CurrentBook(current, coverOf, onContinue = { onOpen(current) }, onCard = { card = current })
                    }
                    if (importing != null) item(key = "importing") { ImportLine(importing, Modifier.padding(horizontal = 28.dp, vertical = 8.dp)) }
                    if (books.size > 1) {
                        item(key = "others") {
                            Text(
                                stringResource(R.string.library_others),
                                Modifier.padding(start = 28.dp, end = 28.dp, top = 28.dp, bottom = 4.dp),
                                style = Type.sans(14.sp, FontWeight.Medium, palette.muted),
                            )
                        }
                    }
                    items(books.drop(1), key = { it.id }) { book ->
                        Column {
                            Hairline(Modifier.padding(horizontal = 28.dp))
                            BookRow(book, coverOf, onClick = { onOpen(book) }, onLongClick = { card = book })
                        }
                    }
                    item(key = "bottom") { Spacer(Modifier.height(16.dp)) }
                }
            }
        }
    }

    card?.let { book ->
        BookCard(book, onDismiss = { card = null }, onRead = {
            card = null
            onOpen(book)
        }, onDelete = {
            card = null
            onDelete(book)
        })
    }
}

@Composable
private fun EmptyLibrary(importing: ImportProgress?, onAdd: () -> Unit, modifier: Modifier) {
    Column(
        modifier.fillMaxWidth().padding(horizontal = 32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        QuietButton(stringResource(R.string.library_add_book), onAdd, filled = true, enabled = importing == null)
        Spacer(Modifier.height(14.dp))
        Text(
            stringResource(R.string.library_formats_hint),
            style = Type.sans(15.sp, color = LocalPalette.current.muted),
            textAlign = TextAlign.Center,
        )
        if (importing != null) {
            Spacer(Modifier.height(28.dp))
            ImportLine(importing, Modifier.widthIn(max = 280.dp))
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CurrentBook(book: LibraryBook, coverOf: suspend (Long) -> File?, onContinue: () -> Unit, onCard: () -> Unit) {
    val palette = LocalPalette.current
    Column(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 12.dp)) {
        Row(
            Modifier
                .fillMaxWidth()
                .combinedClickable(role = Role.Button, onClickLabel = stringResource(R.string.library_continue), onLongClick = onCard, onClick = onContinue)
                .padding(horizontal = 28.dp, vertical = 8.dp),
        ) {
            BookCover(book, coverOf, Modifier.width(104.dp))
            Spacer(Modifier.width(20.dp))
            Column(Modifier.weight(1f)) {
                Text(book.title, style = Type.serif(24.sp, FontWeight.Medium), maxLines = 5, overflow = TextOverflow.Ellipsis)
                if (book.authors.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Text(book.authors.joinToString(", "), style = Type.sans(17.sp, color = palette.muted), maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        Row(Modifier.padding(start = 28.dp, end = 28.dp, top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            QuietButton(stringResource(R.string.library_continue), onContinue, filled = true)
            Spacer(Modifier.width(20.dp))
            BookStatus(book)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BookRow(book: LibraryBook, coverOf: suspend (Long) -> File?, onClick: () -> Unit, onLongClick: () -> Unit) {
    val palette = LocalPalette.current
    Row(
        Modifier
            .fillMaxWidth()
            .combinedClickable(role = Role.Button, onLongClick = onLongClick, onClick = onClick)
            .padding(horizontal = 28.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BookCover(book, coverOf, Modifier.width(44.dp))
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(book.title, style = Type.serif(19.sp), maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (book.authors.isNotEmpty()) {
                Spacer(Modifier.height(2.dp))
                Text(book.authors.joinToString(", "), style = Type.sans(15.sp, color = palette.muted), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Spacer(Modifier.width(16.dp))
        BookStatus(book)
    }
}

/**
 * The cover at 2:3, cropped to it, or in its place a quiet card with the title's first letter. A
 * cover not made yet (a book imported before covers were kept) is made in the background.
 */
@Composable
private fun BookCover(book: LibraryBook, coverOf: suspend (Long) -> File?, modifier: Modifier) {
    val palette = LocalPalette.current
    val bitmap by produceState<ImageBitmap?>(null, book.id, book.cover) {
        value = withContext(Dispatchers.IO) {
            val file = book.cover ?: if (book.isAvailable) coverOf(book.id) else null
            file?.let { BitmapFactory.decodeFile(it.path)?.asImageBitmap() }
        }
    }
    BoxWithConstraints(
        modifier
            .aspectRatio(2f / 3f)
            .clip(CoverShape)
            .background(palette.line),
        contentAlignment = Alignment.Center,
    ) {
        val image = bitmap
        if (image != null) {
            Image(image, contentDescription = null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        } else {
            val letter = book.title.trim().firstOrNull()?.uppercase().orEmpty()
            Text(letter, style = Type.serif((maxWidth.value * 0.42f).sp, color = palette.muted))
        }
    }
}

private val CoverShape = RoundedCornerShape(4.dp)

/** The muted percent, only for opened books; a note when the file is gone. */
@Composable
private fun BookStatus(book: LibraryBook) {
    val palette = LocalPalette.current
    val progress = book.progress
    val text = when {
        !book.isAvailable -> stringResource(R.string.library_missing)
        progress != null -> stringResource(R.string.library_percent, percentOf(progress))
        else -> return
    }
    Text(text, style = Type.sans(15.sp, color = palette.muted))
}

fun percentOf(progress: Float): Int = (progress * 100).toInt().coerceIn(0, 100)

@Composable
fun ImportLine(progress: ImportProgress, modifier: Modifier = Modifier) {
    val palette = LocalPalette.current
    Column(modifier.fillMaxWidth()) {
        Text(
            if (progress.total > 1) stringResource(R.string.library_importing_many, progress.done + 1, progress.total)
            else stringResource(R.string.library_importing),
            style = Type.sans(15.sp, color = palette.muted),
        )
        Spacer(Modifier.height(8.dp))
        // A thin line that slowly breathes, filling up when several files come in: nothing spins or races.
        val breath by rememberInfiniteTransition(label = "import").animateFloat(
            initialValue = 0.35f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(1400), RepeatMode.Reverse),
            label = "breath",
        )
        val share = if (progress.total > 1) progress.done.toFloat() / progress.total else 1f
        Box(Modifier.fillMaxWidth().height(2.dp).background(palette.line)) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(share).graphicsLayer { alpha = breath }.background(palette.muted))
        }
    }
}

/** Long press on a book: what it is, and the way to remove it. */
@Composable
private fun BookCard(book: LibraryBook, onDismiss: () -> Unit, onRead: () -> Unit, onDelete: () -> Unit) {
    val palette = LocalPalette.current
    val context = LocalContext.current
    var confirming by remember { mutableStateOf(false) }

    if (confirming) {
        MessageDialog(
            title = stringResource(R.string.delete_title),
            text = stringResource(R.string.delete_text, book.title),
            confirm = stringResource(R.string.delete_confirm),
            dismiss = stringResource(R.string.cancel),
            onConfirm = onDelete,
            onDismiss = { confirming = false },
        )
        return
    }
    QuietDialog(onDismiss) {
        Text(book.title, style = Type.serif(TextSize.Heading, FontWeight.Medium))
        if (book.authors.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            Text(book.authors.joinToString(", "), style = Type.sans(16.sp, color = palette.muted))
        }
        Spacer(Modifier.height(20.dp))
        val format = when {
            book.format == BookFormat.FB2 && book.fileName.endsWith(".zip", ignoreCase = true) -> "FB2.ZIP"
            book.format == BookFormat.MARKDOWN -> "Markdown"
            book.format == BookFormat.DJVU -> "DjVu"
            book.format == BookFormat.MOBI && book.fileName.endsWith(".azw3", ignoreCase = true) -> "AZW3"
            else -> book.format.name
        }
        CardRow(stringResource(R.string.card_format), format)
        CardRow(stringResource(R.string.card_size), Formatter.formatShortFileSize(context, book.fileSize))
        CardRow(stringResource(R.string.card_added), DateFormat.getDateInstance(DateFormat.LONG).format(Date(book.addedAt)))
        Spacer(Modifier.height(16.dp))
        Hairline()
        // Removal on a line of its own, away from Close and Read: it is the one destructive action here.
        Row(Modifier.fillMaxWidth().padding(top = 6.dp)) {
            QuietTextButton(stringResource(R.string.card_delete), { confirming = true }, Modifier.offset(x = (-14).dp), color = palette.text)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            QuietTextButton(stringResource(R.string.card_close), onDismiss)
            if (book.isAvailable) QuietTextButton(stringResource(R.string.action_read), onRead, color = palette.text)
        }
    }
}

@Composable
private fun CardRow(label: String, value: String) {
    val palette = LocalPalette.current
    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
        Text(label, Modifier.width(120.dp), style = Type.sans(16.sp, color = palette.muted))
        Text(value, style = Type.sans(16.sp))
    }
}
