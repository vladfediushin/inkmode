package app.inkmode

import android.app.Application
import android.app.NotificationManager
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import app.inkmode.data.Bookmark
import app.inkmode.data.ImportFailure
import app.inkmode.data.ImportResult
import app.inkmode.data.LibraryBook
import app.inkmode.mode.ForegroundResult
import app.inkmode.model.Block
import app.inkmode.model.Position
import app.inkmode.reader.MenuInfo
import app.inkmode.reader.Place
import app.inkmode.reader.SearchResult
import app.inkmode.reader.ReaderController
import app.inkmode.reader.ReaderState
import app.inkmode.reader.Viewport
import java.io.File
import java.io.FileNotFoundException
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

sealed interface Screen {
    /** Deciding between the library and an open session; only the tone background. */
    data object Start : Screen
    data object Library : Screen
    /** The first-run intro: what the app is, the volume buttons, Do Not Disturb access. */
    data class Intro(val step: IntroStep) : Screen
    /** The check of the volume buttons alone, from Settings; [skipped]: "not working", pages turn by taps. */
    data class ButtonSetup(val skipped: Boolean = false) : Screen
    /** [retry]: back from the system page without access; the screen says so and offers it again. */
    data class Permission(val bookId: Long, val retry: Boolean = false) : Screen
    data object Reading : Screen
    data object Settings : Screen
    /** Laying out the tap zones on a full-screen page. */
    data object TapZones : Screen
    data object About : Screen
    data class License(val title: String, val asset: String) : Screen
}

enum class MenuPanel { NONE, MAIN, CONTENTS, APPEARANCE }

/**
 * The intro's screens. BUTTONS_SKIPPED: the buttons did not answer, pages turn by taps;
 * SILENCE_RETRY: back from the system page without access.
 */
enum class IntroStep { OVERVIEW, BUTTONS, BUTTONS_SKIPPED, SILENCE, SILENCE_RETRY, DONE }

/** A line of a ritual, resolved in the UI so it follows the current locale. */
sealed interface RitualLine {
    data object SilenceOn : RitualLine
    data object SilenceBackOn : RitualLine

    /** Access was revoked mid-session: our "Reading" mode may still be on, and only the user can switch it off. */
    data object SilenceStillOn : RitualLine
    data class ReadFor(val time: Duration) : RitualLine
}

/**
 * The tone-coloured veil of the entry and exit rituals. While it exists, touches go nowhere. Its
 * lines appear only once the veil is opaque and go, over [RITUAL_TEXT_FADE_MS], before it fades.
 */
data class Ritual(
    val id: Int,
    val lines: List<RitualLine>,
    val visible: Boolean,
    val fadeInMillis: Int,
    val fadeOutMillis: Int,
)

const val RITUAL_TEXT_FADE_MS = 150

data class ImportProgress(val done: Int, val total: Int)

/** Quiet dialogs; no toasts or snackbars anywhere. */
sealed interface Notice {
    /** [batch]: more than one file came in, so the dialog says which of them failed, even if only one did. */
    data class ImportFailed(val fileNames: List<String>, val reason: ImportFailure, val batch: Boolean) : Notice
    data class AlreadyInLibrary(val bookId: Long, val title: String) : Notice
    data object NothingToOpen : Notice
    data class BookMissing(val title: String) : Notice
    data object OpenFailed : Notice

    /** The app closed twice while reopening the book it was reading; back in the library instead. */
    data object ReopenFailed : Notice

    /** A part of the book could not be laid out for a turn; the page stays. */
    data object PageFailed : Notice

    /** At launch: access was revoked while the "Reading" mode was on, and it may still be on. */
    data object SilenceStillOn : Notice
    data object LogEmpty : Notice

    /** Files picked as fonts that are not fonts Android can use. */
    data class FontFailed(val fileNames: List<String>) : Notice

    /** Removing an added font: asked first, the books read in it go back to the bundled font. */
    data class DeleteFont(val id: String, val name: String) : Notice
}

/**
 * The app's state and navigation: which screen is up, the rituals, the open book, imports.
 * Screens are plain state here rather than a navigation library: there are few, and the reading
 * session, not a back stack, decides where the app opens.
 */
class AppViewModel(application: Application, private val saved: SavedStateHandle) : AndroidViewModel(application) {

    private val app = application as ReaderApp
    private val library = app.library
    private val readingMode = app.readingMode
    private val prefs = app.prefs
    private val fixedSettings = FixedSettings(app)
    private val errorLog = app.errorLog
    private val notifications = app.getSystemService(NotificationManager::class.java)

    /**
     * Books whose files an import brought back. Library.import restores them without touching the
     * row, so the database does not announce it; the list is corrected here.
     */
    private val restored = MutableStateFlow<Set<Long>>(emptySet())

    val books: StateFlow<List<LibraryBook>?> = library.books()
        .combine(restored) { books, restored ->
            if (restored.isEmpty()) books else books.map { if (it.id in restored && !it.isAvailable) it.copy(isAvailable = true) else it }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    var screen by mutableStateOf<Screen>(Screen.Start)
        private set
    var menu by mutableStateOf(MenuPanel.NONE)
        private set
    var menuInfo by mutableStateOf<MenuInfo?>(null)
        private set
    /** The footnote shown over the page, after a tap on its marker. */
    var note by mutableStateOf<List<Block.Paragraph>?>(null)
        private set
    /**
     * A jump was made since the menu opened: further ones keep its return point, so scrubbing with
     * the slider still leads back to where the reader was before.
     */
    private var jumpedInMenu = false
    var ritual by mutableStateOf<Ritual?>(null)
        private set
    var controller by mutableStateOf<ReaderController?>(null)
        private set
    var appearance by mutableStateOf(prefs.appearance)
        private set
    var volumeKeys by mutableStateOf(prefs.volumeKeys)
        private set
    var volumeForward by mutableStateOf(prefs.volumeForward)
        private set
    /** The volume buttons being checked, in the intro or from Settings. */
    var buttonCheck by mutableStateOf<ButtonCheck?>(null)
        private set
    var swipeTurns by mutableStateOf(prefs.swipeTurns)
        private set
    /** The setting as chosen; it works only while the volume keys turn pages, see [keysOnly]. */
    var keysOnlyChosen by mutableStateOf(prefs.keysOnly)
        private set
    var tapZones by mutableStateOf(prefs.tapZones)
        private set
    var askPermissionOnEntry by mutableStateOf(prefs.askPermissionOnEntry)
        private set
    var hasSilencePermission by mutableStateOf(readingMode.hasSilencePermission)
        private set
    var importing by mutableStateOf<ImportProgress?>(null)
        private set

    /** Waiting notices, the first one shown; a failed book comes first and is never replaced. */
    private val notices = mutableStateListOf<Notice>()
    val notice: Notice? get() = notices.firstOrNull()

    /** Last known size of the window, so a book can be laid out while the entry ritual plays. */
    var viewport: Viewport? = null

    private var ritualJob: Job? = null
    private var ritualCount = 0
    private var importJob: Job? = null
    private var entryCheck: Job? = null

    /** A book asked for while a ritual played (shared from another app, say): entered when it ends. */
    private var pendingEntry: Long? = null

    /** The controller of the entry ritual in progress, before it replaces the current one. */
    private var entering: ReaderController? = null

    /** The last ritual whose veil the overlay reported opaque. */
    private val coveredRitual = MutableStateFlow(0)

    private var cleared = false

    private val folderStore = BookFolders(app)
    private var scanJob: Job? = null
    /** A scan was asked for while one ran, which may have listed the folders before the change. */
    private var rescan = false

    /** Folders whose new books join the library by themselves. */
    var bookFolders by mutableStateOf<List<BookFolder>>(emptyList())
        private set

    init {
        viewModelScope.launch {
            try {
                library.migrateLegacy()
            } catch (e: Exception) {
                errorLog.log("Moving the stage 1 book failed", e)
            }
        }
        refreshFolders()
        val recovering = prefs.recoveringBookId
        if (readingMode.recoverOnLaunch()) {
            if (recovering != null) {
                // The process died twice in a row reopening the same book: stop trying.
                errorLog.log("Book $recovering did not reopen after the app closed; back to the library")
                leaveSilently()
                showNotice(Notice.ReopenFailed)
            } else {
                // The process died while reading: back to the same page, as a continuation, no ritual.
                val id = prefs.readingBookId
                if (id != null) {
                    openRecovered(id)
                } else {
                    viewModelScope.launch {
                        val current = library.current()
                        if (current != null) openRecovered(current.id) else leaveSilently()
                    }
                }
            }
        } else {
            if (recovering != null) prefs.recoveringBookId = null
            if (prefs.introDone) screen = Screen.Library else startIntro()
            if (silenceStuck()) showNotice(Notice.SilenceStillOn)
        }
    }

    // --- The first-run intro ---

    /**
     * Only on a first run: whoever used the app before the intro existed (books in the library,
     * the access explainer answered, access given) goes on to the library and never sees it.
     */
    private fun startIntro() {
        viewModelScope.launch {
            val used = prefs.permissionAnswered || readingMode.hasSilencePermission || try {
                library.books().first().isNotEmpty()
            } catch (e: Exception) {
                errorLog.log("Could not list the books before the intro", e)
                false
            }
            if (screen != Screen.Start) return@launch
            if (used) {
                prefs.introDone = true
                screen = Screen.Library
            } else {
                screen = Screen.Intro(IntroStep.OVERVIEW)
            }
        }
    }

    /** The system page of access is the app's own, one switch, rather than a list to find it in. */
    val accessPageIsOurs: Boolean get() = readingMode.permissionPageIsOurs

    /** A book that came from another app during the intro: offered at its end, opened after it. */
    val introBook: Long? get() = saved[KEY_INTRO_BOOK]

    fun showIntroStep(step: IntroStep) {
        if (step == IntroStep.BUTTONS && buttonCheck == null) buttonCheck = ButtonCheck()
        screen = Screen.Intro(step)
    }

    /** "Next" after the buttons: access already given (a reinstall keeps nothing, but still) skips its screen. */
    fun introAfterButtons() {
        saveButtonCheck()
        showIntroStep(if (readingMode.hasSilencePermission) IntroStep.DONE else IntroStep.SILENCE)
    }

    /** Back on the intro: one step back; from the overview the system takes it (the app closes). */
    fun introBack(step: IntroStep) {
        when (step) {
            IntroStep.OVERVIEW -> Unit
            IntroStep.BUTTONS, IntroStep.BUTTONS_SKIPPED -> {
                buttonCheck = null
                showIntroStep(IntroStep.OVERVIEW)
            }
            IntroStep.SILENCE, IntroStep.SILENCE_RETRY ->
                showIntroStep(if (buttonCheck?.stage == ButtonCheck.Stage.DONE) IntroStep.BUTTONS else IntroStep.BUTTONS_SKIPPED)
            IntroStep.DONE -> finishIntro()
        }
    }

    /** "Read without it" on the intro: not asked again before a book either. */
    fun introWithoutSilence() {
        changeAskPermission(false)
        finishIntro()
    }

    /** The intro is over (or skipped): the library, or the book that came meanwhile. */
    fun finishIntro() {
        prefs.introDone = true
        buttonCheck = null
        screen = Screen.Library
        val book = saved.remove<Long>(KEY_INTRO_BOOK) ?: return
        requestEnter(book)
    }

    // --- Checking the volume buttons ---

    /** The buttons go to the check, not to the volume, while it is on screen. */
    val checkingButtons: Boolean
        get() = buttonCheck != null && ritual == null &&
            (screen == Screen.Intro(IntroStep.BUTTONS) || screen == Screen.ButtonSetup(skipped = false))

    fun onCheckButton(button: VolumeButton, down: Boolean) {
        val check = buttonCheck ?: return
        buttonCheck = if (down) check.down(button) else check.up(button)
    }

    fun releaseCheckButtons() {
        buttonCheck = buttonCheck?.release()
    }

    fun skipBothButtons() {
        buttonCheck = buttonCheck?.skipBoth()
    }

    /** "Not working? Skip": the buttons stop turning pages; Settings can set them up again. */
    fun skipButtonCheck() {
        changeVolumeKeys(false)
        buttonCheck = null
        screen = if (screen is Screen.ButtonSetup) Screen.ButtonSetup(skipped = true) else Screen.Intro(IntroStep.BUTTONS_SKIPPED)
    }

    /** Checked again after a skip, or from the start. */
    fun retryButtonCheck() {
        buttonCheck = ButtonCheck()
        screen = if (screen is Screen.ButtonSetup) Screen.ButtonSetup() else Screen.Intro(IntroStep.BUTTONS)
    }

    fun showButtonSetup() {
        buttonCheck = ButtonCheck()
        screen = Screen.ButtonSetup()
    }

    /** "Done" on the check from Settings: what was checked is kept. */
    fun finishButtonSetup() {
        saveButtonCheck()
        buttonCheck = null
        screen = Screen.Settings
    }

    /** A finished check turns the buttons on, with the direction it found. */
    private fun saveButtonCheck() {
        val check = buttonCheck ?: return
        val forward = check.forward ?: return
        if (check.stage != ButtonCheck.Stage.DONE) return
        volumeForward = forward
        prefs.volumeForward = forward
        changeVolumeKeys(true)
    }

    override fun onCleared() {
        cleared = true
        controller?.close()
        controller = null
    }

    // --- Lifecycle, from the activity ---

    fun onStart() {
        hasSilencePermission = readingMode.hasSilencePermission
        if (!readingMode.isReading) {
            // Back to the app outside a book: books saved meanwhile into a connected folder come in.
            scanFolders()
            return
        }
        val filterBefore = notifications.currentInterruptionFilter
        val result = readingMode.onForeground()
        Log.i(TAG, "Back to the page: $result")
        when (result) {
            is ForegroundResult.Reentered -> {
                // Away longer than the grace period: a short ritual, silence on again.
                val controller = controller ?: return
                val line = RitualLine.SilenceOn.takeIf { result.silenceOn && filterBefore == NotificationManager.INTERRUPTION_FILTER_ALL }
                runEntryRitual(controller, listOfNotNull(line), short = true)
            }
            // Back within the grace period: silence went off when the page left, it is on again, no ritual.
            is ForegroundResult.Resumed, ForegroundResult.NotReading -> Unit
        }
    }

    fun onStop() {
        if (readingMode.isReading) readingMode.onBackground()
        app.appScope.launch { library.flushPositions() }
    }

    fun onResume() {
        hasSilencePermission = readingMode.hasSilencePermission
    }

    // --- Entering and leaving the mode ---

    /**
     * The user tapped Continue or a book, or a book came from another app. Availability is checked
     * on the stored row, not the list: a file brought back by an import does not show there yet.
     */
    fun requestEnter(bookId: Long) {
        // Shared from another app at the very first launch: the intro goes first, then this book.
        if (screen is Screen.Intro) {
            saved[KEY_INTRO_BOOK] = bookId
            return
        }
        if (ritual != null) {
            pendingEntry = bookId
            return
        }
        // A second tap while the first is being checked.
        if (entryCheck?.isActive == true) return
        entryCheck = viewModelScope.launch {
            val book = try {
                library.book(bookId)
            } catch (e: Exception) {
                errorLog.log("Reading book $bookId from the library failed", e)
                null
            } ?: return@launch
            if (!book.isAvailable) {
                showNotice(Notice.BookMissing(book.title))
                return@launch
            }
            if (ritual != null) {
                pendingEntry = bookId
                return@launch
            }
            if (!readingMode.isReading && !readingMode.hasSilencePermission && prefs.askPermissionOnEntry) {
                screen = Screen.Permission(bookId)
                return@launch
            }
            enter(bookId)
        }
    }

    /** "Allow" on the explainer: the activity opens the system page, then calls [onPermissionReturned]. */
    fun onPermissionAllow(bookId: Long) {
        // Not "don't ask again" yet: that is only for "Read without it", or once access is given.
        saved[KEY_PENDING_ENTRY] = bookId
    }

    /**
     * Back from the system page. With access, on into the book. Without it the book does not open
     * as if all were well: the explainer comes back saying access is still off, so reading with
     * notifications is a choice and not a surprise.
     */
    fun onPermissionReturned() {
        hasSilencePermission = readingMode.hasSilencePermission
        val intro = screen as? Screen.Intro
        if (intro != null && (intro.step == IntroStep.SILENCE || intro.step == IntroStep.SILENCE_RETRY)) {
            if (hasSilencePermission) {
                changeAskPermission(false)
                showIntroStep(IntroStep.DONE)
            } else {
                showIntroStep(IntroStep.SILENCE_RETRY)
            }
            return
        }
        val bookId = saved.remove<Long>(KEY_PENDING_ENTRY) ?: return
        if (hasSilencePermission) {
            changeAskPermission(false)
            enter(bookId)
        } else {
            screen = Screen.Permission(bookId, retry = true)
        }
    }

    fun onPermissionSkip(bookId: Long) {
        changeAskPermission(false)
        enter(bookId)
    }

    private fun enter(bookId: Long) {
        if (ritual != null) {
            pendingEntry = bookId
            return
        }
        // "Notifications are off" only when that is news: the user's own DND was not on already.
        val filterBefore = notifications.currentInterruptionFilter
        val silenceBefore = readingMode.isReading && readingMode.isSilenceOn
        val result = readingMode.enter()
        prefs.readingBookId = bookId
        app.appScope.launch {
            // Once the veil covers the library, so the list does not reorder under it.
            delay(ENTRY_FADE_IN_MS.toLong())
            library.markOpened(bookId)
        }
        val next = controller?.takeIf { it.bookId == bookId } ?: newController(bookId)
        val news = result.silenceOn && !silenceBefore && filterBefore == NotificationManager.INTERRUPTION_FILTER_ALL
        runEntryRitual(next, listOfNotNull(RitualLine.SilenceOn.takeIf { news }), short = false)
    }

    private fun runEntryRitual(next: ReaderController, lines: List<RitualLine>, short: Boolean) {
        ritualJob?.cancel()
        entering = next
        ritualJob = viewModelScope.launch {
            try {
                val fadeIn = if (short) 0 else ENTRY_FADE_IN_MS
                ritual = Ritual(++ritualCount, lines, visible = true, fadeInMillis = fadeIn, fadeOutMillis = ENTRY_FADE_OUT_MS)
                awaitCovered(fadeIn)
                // Behind the veil: the page replaces whatever was there.
                menu = MenuPanel.NONE
                if (controller !== next) {
                    controller?.close()
                    controller = next
                }
                screen = Screen.Reading
                delay(if (short) SHORT_HOLD_MS else ENTRY_HOLD_MS)
                // A failure is handled by the controller's watcher, which ends this ritual.
                if (next.state.first { it != ReaderState.Loading } !is ReaderState.Ready) return@launch
                next.showZoneHint()
                ritual = ritual?.copy(visible = false)
                delay(textFade(lines) + ENTRY_FADE_OUT_MS)
                endRitual()
            } finally {
                if (entering === next) entering = null
                // Replaced before it was shown: nothing else holds it.
                if (controller !== next) next.close()
            }
        }
    }

    /** The exit button was held to the end. */
    fun exitReading() {
        if (ritual != null) return
        val result = readingMode.exit()
        prefs.readingBookId = null
        prefs.recoveringBookId = null
        app.appScope.launch { library.flushPositions() }
        ritualJob?.cancel()
        ritualJob = viewModelScope.launch {
            ritual = Ritual(++ritualCount, emptyList(), visible = true, fadeInMillis = EXIT_FADE_MS, fadeOutMillis = EXIT_FADE_MS)
            awaitCovered(EXIT_FADE_MS)
            closeReading()
            // Decided now, with the system settled: only what is true after leaving is said.
            val filterAll = notifications.currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_ALL
            val stuck = readingMode.isSilenceMaybeStuck && !filterAll
            val lines = listOfNotNull(
                RitualLine.SilenceStillOn.takeIf { stuck },
                RitualLine.SilenceBackOn.takeIf { result.silenceWasOn && filterAll },
                RitualLine.ReadFor(result.readingTime).takeIf { result.readingTime > MIN_READ_TIME },
            )
            ritual = ritual?.copy(lines = lines)
            delay(EXIT_HOLD_MS + if (stuck) STUCK_EXTRA_HOLD_MS else 0)
            ritual = ritual?.copy(visible = false)
            delay(textFade(lines) + EXIT_FADE_MS)
            endRitual()
        }
    }

    /**
     * Waits until the veil really covers the screen: its animation runs on frames, which a busy
     * device delivers late, and nothing behind it may change before then. A window that draws no
     * frames (in the background) still gets on after a while.
     */
    private suspend fun awaitCovered(fadeIn: Int) {
        val id = ritualCount
        withTimeoutOrNull(fadeIn + COVER_TIMEOUT_MS) { coveredRitual.first { it == id } }
    }

    /** From the overlay: the veil of ritual [id] is opaque. */
    fun onRitualCovered(id: Int) {
        coveredRitual.value = id
    }

    private fun textFade(lines: List<RitualLine>) = if (lines.isEmpty()) 0L else RITUAL_TEXT_FADE_MS.toLong()

    /** The veil is gone; a book asked for meanwhile opens now, unless it is the one on screen. */
    private fun endRitual() {
        ritual = null
        val pending = pendingEntry ?: return
        pendingEntry = null
        if (screen == Screen.Reading && controller?.bookId == pending) return
        requestEnter(pending)
    }

    /** The book of a session the process died in: the same page, in the mode, no ritual. */
    private fun openRecovered(bookId: Long) {
        // Committed first: if opening it takes the process down again, the next launch stops here.
        prefs.recoveringBookId = bookId
        openReading(bookId).showZoneHint()
    }

    /** Any open or opening book that fails: out of the mode, back to the library, and say so. */
    private fun onOpenFailed(failed: ReaderController) {
        if (failed !== controller && failed !== entering) return
        ritualJob?.cancel()
        ritual = null
        pendingEntry = null
        failed.close()
        leaveSilently()
        showNotice(Notice.OpenFailed)
    }

    private fun leaveSilently() {
        if (readingMode.isReading) readingMode.exit()
        prefs.readingBookId = null
        prefs.recoveringBookId = null
        closeReading()
    }

    private fun closeReading() {
        menu = MenuPanel.NONE
        controller?.close()
        controller = null
        screen = Screen.Library
    }

    private fun openReading(bookId: Long): ReaderController {
        val next = newController(bookId)
        controller?.close()
        controller = next
        screen = Screen.Reading
        return next
    }

    private fun newController(bookId: Long) = ReaderController(
        bookId = bookId,
        context = app,
        library = library,
        fonts = app.fonts,
        errorLog = errorLog,
        fixedSettings = fixedSettings,
        parentScope = viewModelScope,
        appearance = appearance,
        onMenu = ::openMenu,
        onPageFailed = { showNotice(Notice.PageFailed) },
        onNote = { paragraphs -> if (ritual == null && menu == MenuPanel.NONE) note = paragraphs },
    ).also { controller ->
        viewport?.let(controller::setViewport)
        watch(controller)
    }

    /** Every controller, however it was opened, ends in the library if its book fails to open. */
    private fun watch(controller: ReaderController) {
        viewModelScope.launch {
            when (controller.state.first { it != ReaderState.Loading }) {
                is ReaderState.Failed -> onOpenFailed(controller)
                ReaderState.Ready -> if (prefs.recoveringBookId == controller.bookId) {
                    // Past the first frames of the page too, where a broken image would strike.
                    delay(RECOVERY_SETTLE_MS)
                    if (prefs.recoveringBookId == controller.bookId) prefs.recoveringBookId = null
                }
                ReaderState.Loading -> Unit
            }
        }
    }

    /** The "Reading" mode may have outlived access to it and still be silencing the phone. */
    private fun silenceStuck(): Boolean =
        readingMode.isSilenceMaybeStuck && notifications.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL

    fun bookmarksOf(bookId: Long): Flow<List<Bookmark>> = library.bookmarks(bookId)

    fun placeOf(position: Position): Place? = controller?.place(position)

    suspend fun search(query: String): List<SearchResult> = controller?.search(query).orEmpty()

    /** Marks the current page, or, if it is marked already, removes the marks on it. */
    fun toggleBookmark(onPage: List<Bookmark>) {
        val controller = controller ?: return
        val info = menuInfo ?: return
        viewModelScope.launch {
            if (onPage.isNotEmpty()) library.removeBookmarks(onPage.map { it.id })
            else library.addBookmark(controller.bookId, info.here.position, controller.snippetHere())
        }
    }

    fun removeBookmark(bookmark: Bookmark) {
        viewModelScope.launch { library.removeBookmarks(listOf(bookmark.id)) }
    }

    /** The cover of a library book, made on first ask for books imported before covers were kept. */
    suspend fun coverOf(id: Long): File? = library.cover(id)

    // --- On the page ---

    fun openMenu() {
        val controller = controller ?: return
        if (ritual != null || controller.state.value != ReaderState.Ready) return
        menuInfo = controller.menuInfo()
        jumpedInMenu = false
        menu = MenuPanel.MAIN
    }

    /** The menu again, for pages counted or a jump made while it is open. */
    fun refreshMenu() {
        if (menu != MenuPanel.NONE) menuInfo = controller?.menuInfo()
    }

    /** Where the slider at [fraction] would lead, while it is being dragged. */
    fun placeAt(fraction: Float): Place? = controller?.placeAt(fraction)

    /** The slider let go at [fraction]: the page there, with the menu left open. */
    fun seek(fraction: Float) {
        val controller = controller ?: return
        val place = controller.placeAt(fraction) ?: return
        controller.jumpTo(place.position, remember = !jumpedInMenu)
        jumpedInMenu = true
        refreshMenu()
    }

    fun jumpBack() {
        controller?.jumpBack()
        jumpedInMenu = false
        refreshMenu()
    }

    /** The PDF crop editor is over the page. */
    var cropEditing by mutableStateOf(false)
        private set

    fun editCrop() {
        menu = MenuPanel.NONE
        cropEditing = true
    }

    fun closeCrop(crop: app.inkmode.fixed.Crop?) {
        cropEditing = false
        if (crop != null) controller?.setManualCrop(crop)
    }

    fun showPanel(panel: MenuPanel) {
        if (panel != MenuPanel.NONE) menuInfo = controller?.menuInfo()
        menu = panel
    }

    fun closeNote() {
        note = null
    }

    /** System back: from a note or a panel back towards the page, from the page to the menu. */
    fun onReadingBack() {
        when {
            ritual != null -> Unit
            note != null -> note = null
            menu == MenuPanel.CONTENTS || menu == MenuPanel.APPEARANCE -> menu = MenuPanel.MAIN
            menu == MenuPanel.MAIN -> menu = MenuPanel.NONE
            controller?.atEnd?.value == true -> controller?.backFromEnd()
            else -> openMenu()
        }
    }

    fun jumpTo(position: Position) {
        controller?.jumpTo(position, remember = !jumpedInMenu)
        menu = MenuPanel.NONE
    }

    /**
     * Volume keys turn pages when enabled, the menu open or not, so an appearance can be tried on the next pages.
     * Returns whether the key was used.
     */
    fun onVolumeKey(forward: Boolean): Boolean {
        if (!turnsWithVolumeKeys) return false
        controller?.onTurn(forward)
        refreshMenu()
        return true
    }

    /** The page ignores touches and the volume keys are its controls: both together are the menu. */
    val keysOnly: Boolean
        get() = keysOnlyChosen && volumeKeys

    /** Both volume keys together in [keysOnly]: the menu opens, or closes when it is open. */
    fun onVolumeChord() {
        if (!turnsWithVolumeKeys) return
        if (menu == MenuPanel.NONE) openMenu() else menu = MenuPanel.NONE
    }

    val turnsWithVolumeKeys: Boolean
        get() = volumeKeys && screen == Screen.Reading && ritual == null && note == null && !cropEditing &&
            controller?.state?.value == ReaderState.Ready

    /** Applies at once; [persist] is false while the brightness slider is being dragged. */
    fun updateAppearance(persist: Boolean = true, change: (Appearance) -> Appearance) {
        val updated = change(appearance)
        if (updated != appearance) {
            appearance = updated
            controller?.setAppearance(updated)
        }
        if (persist) prefs.appearance = appearance
    }

    // --- Navigation outside the page ---

    fun showLibrary() {
        if (screen != Screen.Reading) screen = Screen.Library
    }

    fun showSettings() {
        screen = Screen.Settings
    }

    fun showAbout() {
        screen = Screen.About
    }

    fun showLicense(title: String, asset: String) {
        screen = Screen.License(title, asset)
    }

    fun changeVolumeKeys(on: Boolean) {
        volumeKeys = on
        prefs.volumeKeys = on
    }

    fun changeKeysOnly(on: Boolean) {
        keysOnlyChosen = on
        prefs.keysOnly = on
    }

    fun changeSwipeTurns(on: Boolean) {
        swipeTurns = on
        prefs.swipeTurns = on
    }

    fun changeTapZones(zones: TapZones) {
        tapZones = zones
        prefs.tapZones = zones
    }

    /**
     * While the tap zones are laid out, the screen can be turned to the other orientation to lay out
     * its zones too, without touching the reader's choice of orientation. Null: as chosen.
     */
    var zonesOrientation by mutableStateOf<Orientation?>(null)
        private set

    /** The orientation the activity asks for. */
    val screenOrientation: Orientation get() = zonesOrientation ?: appearance.orientation

    /** Opens the editor on the upright or the sideways layout, turning the screen if it stands the other way. */
    fun showTapZones(wide: Boolean) {
        zonesOrientation = when {
            wide == appearance.orientation.wide -> null
            wide -> Orientation.LANDSCAPE
            else -> Orientation.PORTRAIT
        }
        screen = Screen.TapZones
    }

    /** Lays out the other orientation's zones: tall turns to wide, wide to tall. */
    fun turnTapZones() {
        zonesOrientation = if (screenOrientation.wide) Orientation.PORTRAIT else Orientation.LANDSCAPE
    }

    fun closeTapZones() {
        zonesOrientation = null
        screen = Screen.Settings
    }

    fun changeAskPermission(on: Boolean) {
        askPermissionOnEntry = on
        prefs.askPermissionOnEntry = on
    }

    fun dismissNotice() {
        notices.removeFirstOrNull()
    }

    /** Queues [value]; a failed book goes first, and the same notice is not queued twice. */
    fun showNotice(value: Notice) {
        if (value in notices) return
        if (value == Notice.OpenFailed || value == Notice.ReopenFailed) notices.add(0, value) else notices.add(value)
    }

    fun delete(bookId: Long) {
        viewModelScope.launch {
            try {
                library.delete(bookId)
                fixedSettings.forget(bookId)
            } catch (e: Exception) {
                errorLog.log("Deleting book $bookId failed", e)
            }
        }
    }

    // --- Import ---

    /** Files from the picker: they join the library, nothing opens. */
    /** The fonts the reader added, for "Aa → Font". */
    var customFonts by mutableStateOf<List<CustomFonts.Family>>(emptyList())
        private set

    fun refreshFonts() {
        viewModelScope.launch {
            customFonts = withContext(Dispatchers.IO) { runCatching { app.fonts.custom.families() }.getOrDefault(emptyList()) }
        }
    }

    /** Font files from the picker: each one kept if Android can use it; the last family added is chosen at once. */
    fun addFonts(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            val failed = mutableListOf<String>()
            var added: CustomFonts.Family? = null
            for (uri in uris) {
                val info = describe(uri)
                try {
                    added = withContext(Dispatchers.IO) { app.fonts.custom.add(open(uri), info.name) }
                } catch (e: Exception) {
                    failed += info.name
                    errorLog.log("Adding a font failed: ${describeForLog(info.name, info.size)}", e)
                }
            }
            customFonts = withContext(Dispatchers.IO) { app.fonts.custom.families() }
            added?.let { family -> updateAppearance { it.copy(customFont = family.id) } }
            if (failed.isNotEmpty()) showNotice(Notice.FontFailed(failed))
        }
    }

    fun askDeleteFont(family: CustomFonts.Family) = showNotice(Notice.DeleteFont(family.id, family.name))

    fun deleteFont(id: String) {
        dismissNotice()
        // Off the font first, so the page is laid out again before its file goes.
        if (appearance.customFont == id) updateAppearance { it.copy(customFont = null) }
        viewModelScope.launch {
            customFonts = withContext(Dispatchers.IO) {
                app.fonts.custom.delete(id)
                app.fonts.custom.families()
            }
        }
    }

    fun importPicked(uris: List<Uri>) {
        if (uris.isEmpty()) return
        runImport(uris.map(::sourceOf), openAfter = false)
    }

    /** "Open with" or "Share" from another app: the book opens in the mode right away. */
    fun openExternal(uri: Uri) {
        runImport(listOf(sourceOf(uri)), openAfter = true)
    }

    /** Debug builds only: `adb shell am start ... --es import_path <file>`. */
    fun importDebugFile(file: File, openAfter: Boolean) {
        runImport(listOf(Source({ SourceInfo(file.name, file.length()) }) { file.inputStream() }), openAfter)
    }

    fun nothingToOpen() {
        showNotice(Notice.NothingToOpen)
    }

    private class SourceInfo(val name: String, val size: Long?)

    private class Source(val info: suspend () -> SourceInfo, val input: () -> InputStream)

    private fun sourceOf(uri: Uri) = Source({ describe(uri) }) { open(uri) }

    /**
     * Runs in the app's scope: on Android 10 and 11 the activity finishes with the back gesture,
     * and an import half done must not be lost with its view model. What follows it (a notice,
     * opening the book) only happens while the view model is alive.
     */
    private fun runImport(sources: List<Source>, openAfter: Boolean, quiet: Boolean = false): Job {
        val previous = importJob
        val job = app.appScope.launch {
            previous?.join()
            importing = ImportProgress(0, sources.size)
            val failed = mutableListOf<Pair<String, ImportFailure>>()
            var opened: Long? = null
            var existing: Pair<Long, String>? = null
            // Books whose files were gone: importing one again brings it back, which is not a duplicate.
            val missing = try {
                library.books().first().filterNot { it.isAvailable }.mapTo(mutableSetOf()) { it.id }
            } catch (e: Exception) {
                Log.w(TAG, "Could not list missing books before an import", e)
                mutableSetOf()
            }
            for ((index, source) in sources.withIndex()) {
                val info = try {
                    source.info()
                } catch (e: Exception) {
                    Log.w(TAG, "No name or size for an imported file", e)
                    SourceInfo("book", null)
                }
                val label = describeForLog(info.name, info.size)
                val started = System.currentTimeMillis()
                val result = if ((info.size ?: 0) > MAX_IMPORT_BYTES) {
                    ImportResult.Failed(ImportFailure.UNSUPPORTED, FileTooLargeException())
                } else {
                    library.import({ CappedInputStream(source.input()) }, info.name)
                }
                when (result) {
                    is ImportResult.Added -> opened = result.id
                    is ImportResult.Existing -> {
                        opened = result.id
                        val book = library.book(result.id)
                        if (book?.isAvailable == true) restored.update { it + result.id }
                        // Restored, it counts as added: no "already in the library" for it.
                        if (!missing.remove(result.id)) existing = result.id to (book?.title ?: info.name)
                    }
                    is ImportResult.Failed -> {
                        // Too large reads as any other file the reader cannot take, not as a read error.
                        val reason = if (result.cause is FileTooLargeException) ImportFailure.UNSUPPORTED else result.reason
                        failed += info.name to reason
                        errorLog.log("Import failed ($reason): $label", result.cause)
                    }
                }
                Log.i(TAG, "Import of $label: ${System.currentTimeMillis() - started} ms")
                importing = ImportProgress(index + 1, sources.size)
            }
            importing = null
            // A folder scan says nothing: what fails there would fail again on every scan.
            if (cleared || quiet) return@launch
            when {
                failed.isNotEmpty() -> showNotice(Notice.ImportFailed(failed.map { it.first }, failed.first().second, batch = sources.size > 1))
                openAfter && opened != null -> requestEnter(opened)
                sources.size == 1 && existing != null -> showNotice(Notice.AlreadyInLibrary(existing.first, existing.second))
            }
        }
        importJob = job
        return job
    }

    // --- Connected folders ---

    private fun refreshFolders() {
        viewModelScope.launch { bookFolders = withContext(Dispatchers.IO) { folderStore.folders() } }
    }

    fun addFolder(tree: Uri) {
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { folderStore.add(tree) }
            } catch (e: SecurityException) {
                errorLog.log("No lasting access to the picked folder", e)
                return@launch
            }
            refreshFolders()
            scanFolders()
        }
    }

    fun removeFolder(folder: BookFolder) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { folderStore.remove(folder.uri) }
            refreshFolders()
        }
    }

    /** New book files of the connected folders join the library quietly; one scan at a time. */
    fun scanFolders() {
        if (scanJob?.isActive == true) {
            rescan = true
            return
        }
        scanJob = app.appScope.launch {
            do {
                rescan = false
                val files = withContext(Dispatchers.IO) { folderStore.newFiles() }
                if (files.isEmpty()) continue
                Log.i(TAG, "${files.size} new files in connected folders")
                runImport(files.map { file -> Source({ SourceInfo(file.name, file.size) }) { open(file.uri) } }, openAfter = false, quiet = true).join()
                folderStore.markSeen(files)
            } while (rescan)
        }
    }

    private fun open(uri: Uri): InputStream =
        app.contentResolver.openInputStream(uri) ?: throw FileNotFoundException("Nothing to read")

    private suspend fun describe(uri: Uri): SourceInfo = withContext(Dispatchers.IO) {
        var name: String? = null
        var size: Long? = null
        try {
            app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    name = cursor.getString(0)
                    if (!cursor.isNull(1)) size = cursor.getLong(1)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not query an imported file", e)
        }
        SourceInfo(name?.takeIf { it.isNotBlank() } ?: uri.lastPathSegment?.substringAfterLast('/') ?: "book", size)
    }

    private companion object {
        const val TAG = "App"
        const val KEY_PENDING_ENTRY = "pending_entry"
        const val KEY_INTRO_BOOK = "intro_book"

        const val ENTRY_FADE_IN_MS = 400
        const val ENTRY_HOLD_MS = 800L
        // Starts in onStart, while the window is still animating in: long enough to be seen after it.
        const val SHORT_HOLD_MS = 1000L
        const val ENTRY_FADE_OUT_MS = 250
        const val EXIT_FADE_MS = 300
        const val EXIT_HOLD_MS = 1000L
        // The line about the mode still being on is longer to read.
        const val STUCK_EXTRA_HOLD_MS = 2500L
        const val RECOVERY_SETTLE_MS = 1000L
        const val COVER_TIMEOUT_MS = 700L
        val MIN_READ_TIME = 1.minutes
    }
}

/** Far beyond any book; a file this large is a video or an archive sent by mistake. */
private const val MAX_IMPORT_BYTES = 200L * 1024 * 1024

private class FileTooLargeException : IOException("Over the import size limit")

/** Stops a copy of a file that did not say its size once it passes the import limit. */
private class CappedInputStream(input: InputStream) : FilterInputStream(input) {
    private var count = 0L

    override fun read(): Int = super.read().also { if (it >= 0) count(1) }

    override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) count(it.toLong()) }

    private fun count(bytes: Long) {
        count += bytes
        if (count > MAX_IMPORT_BYTES) throw FileTooLargeException()
    }
}

/**
 * A file as the error log may name it: its extension, size and a short hash of its name, so two
 * reports of the same file can be matched without the log saying what the user reads.
 */
private fun describeForLog(name: String, size: Long?): String {
    val extension = name.substringAfterLast('.', "").lowercase().takeIf { it.length in 1..5 && it.all(Char::isLetterOrDigit) }
    val hash = MessageDigest.getInstance("SHA-256").digest(name.toByteArray()).take(4).joinToString("") { "%02x".format(it) }
    return "file #$hash, ${extension ?: "no extension"}, ${size?.let { "$it bytes" } ?: "size unknown"}"
}
