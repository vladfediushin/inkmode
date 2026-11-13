package app.inkmode.ui

import android.os.Build
import android.view.Window
import android.view.WindowInsets
import android.view.WindowInsetsAnimation
import android.view.WindowInsetsAnimationControlListener
import android.view.WindowInsetsAnimationController
import android.view.WindowManager
import androidx.annotation.RequiresApi
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.inkmode.AppViewModel
import app.inkmode.Appearance
import app.inkmode.IntroStep
import app.inkmode.VolumeButton
import app.inkmode.MenuPanel
import app.inkmode.Notice
import app.inkmode.R
import app.inkmode.Screen
import app.inkmode.data.ImportFailure
import app.inkmode.mode.enterImmersive
import app.inkmode.mode.exitImmersive
import app.inkmode.mode.keepScreenOn
import app.inkmode.mode.R as ModeR
import app.inkmode.reader.viewportOf

/** What the screens ask of the activity: things that need an Activity to start. */
interface ActivityActions {
    fun pickBooks()
    fun pickFolder()
    fun pickFonts()
    /** [returnHere]: the app goes on from where it asked once the user comes back. */
    fun openSilenceSettings(returnHere: Boolean)
    fun shareLog()
}

@Composable
fun AppRoot(vm: AppViewModel, actions: ActivityActions) {
    ReaderTheme(vm.appearance.tone) {
        val palette = LocalPalette.current
        val view = LocalView.current
        val books by vm.books.collectAsStateWithLifecycle()
        Box(
            Modifier
                .fillMaxSize()
                .background(palette.background)
                .onGloballyPositioned { viewportOf(view)?.let { vm.viewport = it } },
        ) {
            when (val screen = vm.screen) {
                Screen.Start -> Unit
                Screen.Library -> LibraryScreen(
                    books = books,
                    importing = vm.importing,
                    onOpen = { vm.requestEnter(it.id) },
                    onAdd = actions::pickBooks,
                    onSettings = vm::showSettings,
                    onDelete = { vm.delete(it.id) },
                    coverOf = vm::coverOf,
                )
                is Screen.Intro -> {
                    // From the first step the system takes Back: the app closes, as from the library.
                    BackHandler(enabled = screen.step != IntroStep.OVERVIEW) { vm.introBack(screen.step) }
                    when (screen.step) {
                        IntroStep.OVERVIEW -> IntroOverview(onNext = { vm.showIntroStep(IntroStep.BUTTONS) }, onSkip = vm::finishIntro)
                        IntroStep.BUTTONS -> vm.buttonCheck?.let { check ->
                            ButtonsScreen(check, fromSettings = false, onNext = vm::introAfterButtons, onSkip = vm::skipButtonCheck, onSkipBoth = vm::skipBothButtons)
                        }
                        IntroStep.BUTTONS_SKIPPED -> ButtonsSkippedScreen(
                            vm.tapZones.portrait.filter { it.action.turning },
                            fromSettings = false,
                            onNext = vm::introAfterButtons,
                            onRetry = vm::retryButtonCheck,
                        )
                        IntroStep.SILENCE, IntroStep.SILENCE_RETRY -> IntroSilence(
                            retry = screen.step == IntroStep.SILENCE_RETRY,
                            pageIsOurs = vm.accessPageIsOurs,
                            onAllow = { actions.openSilenceSettings(returnHere = true) },
                            onWithout = vm::introWithoutSilence,
                        )
                        IntroStep.DONE -> IntroDone(
                            openBook = vm.introBook != null,
                            onAddBook = {
                                vm.finishIntro()
                                actions.pickBooks()
                            },
                            onAddFolder = {
                                vm.finishIntro()
                                actions.pickFolder()
                            },
                            onOpenBook = vm::finishIntro,
                        )
                    }
                }
                is Screen.ButtonSetup -> {
                    BackHandler { vm.showSettings() }
                    val check = vm.buttonCheck
                    if (screen.skipped || check == null) {
                        ButtonsSkippedScreen(vm.tapZones.portrait.filter { it.action.turning }, fromSettings = true, onNext = vm::showSettings, onRetry = vm::retryButtonCheck)
                    } else {
                        ButtonsScreen(check, fromSettings = true, onNext = vm::finishButtonSetup, onSkip = vm::skipButtonCheck, onSkipBoth = vm::skipBothButtons)
                    }
                }
                is Screen.Permission -> {
                    BackHandler { vm.showLibrary() }
                    PermissionScreen(
                        onAllow = {
                            vm.onPermissionAllow(screen.bookId)
                            actions.openSilenceSettings(returnHere = true)
                        },
                        onSkip = { vm.onPermissionSkip(screen.bookId) },
                        retry = screen.retry,
                    )
                }
                Screen.Reading -> {
                    BackHandler { vm.onReadingBack() }
                    ReadingWindow(vm.appearance.brightness)
                    vm.controller?.let { controller ->
                        key(controller) {
                            ReadingPage(controller, swipeTurns = vm.swipeTurns, tapZones = vm.tapZones, keysOnly = vm.keysOnly, onExit = vm::exitReading)
                            val pageMap by controller.pageMap.collectAsStateWithLifecycle()
                            LaunchedEffect(pageMap) { vm.refreshMenu() }
                            val bookmarks by remember(controller) { vm.bookmarksOf(controller.bookId) }.collectAsStateWithLifecycle(emptyList())
                            val cropMode by controller.cropMode.collectAsStateWithLifecycle()
                            val scrolling by controller.scrolling.collectAsStateWithLifecycle()
                            MenuOverlay(
                                panel = vm.menu,
                                info = vm.menuInfo,
                                book = controller.book,
                                appearance = vm.appearance,
                                onClose = { vm.showPanel(MenuPanel.NONE) },
                                onPanel = vm::showPanel,
                                onJump = vm::jumpTo,
                                onPreview = vm::placeAt,
                                onSeek = vm::seek,
                                onJumpBack = vm::jumpBack,
                                bookmarks = bookmarks,
                                onToggleBookmark = vm::toggleBookmark,
                                onRemoveBookmark = vm::removeBookmark,
                                onPlace = vm::placeOf,
                                onSearch = vm::search,
                                onAppearance = { persist, change -> vm.updateAppearance(persist, change) },
                                cropMode = cropMode,
                                onCropMode = controller::setCropMode,
                                onEditCrop = vm::editCrop,
                                onExit = vm::exitReading,
                                customFonts = vm.customFonts,
                                onAddFont = actions::pickFonts,
                                onDeleteFont = vm::askDeleteFont,
                                // Only the keys: the page has no zones to show.
                                tapZones = vm.tapZones.takeUnless { vm.keysOnly },
                                scrolling = scrolling,
                            )
                            LaunchedEffect(Unit) { vm.refreshFonts() }
                            NoteOverlay(vm.note, vm.appearance, onClose = vm::closeNote)
                            if (vm.cropEditing) {
                                val source = remember(controller) { controller.cropSource() }
                                if (source != null) CropEditor(source, onDone = { vm.closeCrop(it) }, onCancel = { vm.closeCrop(null) })
                            }
                        }
                    }
                }
                Screen.Settings -> {
                    BackHandler { vm.showLibrary() }
                    SettingsScreen(
                        volumeKeys = vm.volumeKeys,
                        onVolumeKeys = vm::changeVolumeKeys,
                        volumeUpForward = vm.volumeForward == VolumeButton.UP,
                        onSetUpButtons = vm::showButtonSetup,
                        keysOnly = vm.keysOnlyChosen,
                        onKeysOnly = vm::changeKeysOnly,
                        swipeTurns = vm.swipeTurns,
                        onSwipeTurns = vm::changeSwipeTurns,
                        tapZones = vm.tapZones,
                        onEditTapZones = vm::showTapZones,
                        hasSilencePermission = vm.hasSilencePermission,
                        askOnEntry = vm.askPermissionOnEntry,
                        onAskOnEntry = vm::changeAskPermission,
                        onOpenSilenceSettings = { actions.openSilenceSettings(returnHere = false) },
                        orientation = vm.appearance.orientation,
                        onOrientation = { option -> vm.updateAppearance { it.copy(orientation = option) } },
                        folders = vm.bookFolders,
                        onAddFolder = actions::pickFolder,
                        onRemoveFolder = vm::removeFolder,
                        onShareLog = actions::shareLog,
                        onAbout = vm::showAbout,
                        onBack = vm::showLibrary,
                    )
                }
                Screen.TapZones -> {
                    BackHandler { vm.closeTapZones() }
                    ZonesEditor(vm.tapZones, onChange = vm::changeTapZones, onTurn = vm::turnTapZones, onDone = vm::closeTapZones)
                }
                Screen.About -> {
                    BackHandler { vm.showSettings() }
                    AboutScreen(onLicense = vm::showLicense, onBack = vm::showSettings)
                }
                is Screen.License -> {
                    BackHandler { vm.showAbout() }
                    LicenseScreen(screen.title, screen.asset, onBack = vm::showAbout)
                }
            }
            // Full screen for the page and for every ritual, so no bar shows over the veil.
            ImmersiveWindow(vm.screen == Screen.Reading || vm.screen == Screen.TapZones || vm.ritual != null)
            vm.ritual?.let { ritual ->
                // Back during a ritual does nothing either.
                BackHandler {}
                RitualOverlay(ritual, onCovered = vm::onRitualCovered)
            }
            vm.notice?.let { Notices(it, vm) }
        }
    }
}

/** A screen that stays on, and the brightness of the window only, while the page is up. */
@Composable
private fun ReadingWindow(brightness: Float) {
    val window = LocalActivity.current?.window ?: return
    DisposableEffect(window) {
        window.keepScreenOn(true)
        onDispose {
            window.keepScreenOn(false)
            window.attributes = window.attributes.apply { screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE }
        }
    }
    LaunchedEffect(window, brightness) {
        window.attributes = window.attributes.apply {
            screenBrightness = if (brightness == Appearance.SYSTEM_BRIGHTNESS) WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE else brightness
        }
    }
}

/** Hides the status and navigation bars while [on]. */
@Composable
private fun ImmersiveWindow(on: Boolean) {
    val window = LocalActivity.current?.window ?: return
    DisposableEffect(window, on) {
        if (on) window.enterImmersive() else window.exitImmersive()
        if (on && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) window.hideBarsAtOnce()
        onDispose {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) window.decorView.setWindowInsetsAnimationCallback(null)
        }
    }
    // Bars shown by a swipe hide again by themselves; this covers coming back from elsewhere.
    LifecycleResumeEffect(window, on) {
        if (on) window.enterImmersive()
        onPauseOrDispose { }
    }
}

/**
 * Coming back to the app, the window gets the bars as the screen it came from left them, visible,
 * and slides them away over a third of a second: the clock over the veil or the page. Any hiding
 * animation of the bars is cut short here, so they are simply gone.
 */
@RequiresApi(Build.VERSION_CODES.R)
private fun Window.hideBarsAtOnce() {
    val bars = WindowInsets.Type.systemBars()
    decorView.setWindowInsetsAnimationCallback(object : WindowInsetsAnimation.Callback(DISPATCH_MODE_CONTINUE_ON_SUBTREE) {
        private var snapping = false

        override fun onStart(animation: WindowInsetsAnimation, bounds: WindowInsetsAnimation.Bounds): WindowInsetsAnimation.Bounds {
            if (animation.typeMask and bars != 0 && !snapping) {
                snapping = true
                // Posted: a new animation of the same bars cancels the one being started.
                decorView.post {
                    insetsController?.controlWindowInsetsAnimation(bars, 0L, null, null, object : WindowInsetsAnimationControlListener {
                        override fun onReady(controller: WindowInsetsAnimationController, types: Int) = controller.finish(false)
                        override fun onFinished(controller: WindowInsetsAnimationController) {
                            snapping = false
                        }
                        override fun onCancelled(controller: WindowInsetsAnimationController?) {
                            snapping = false
                        }
                    })
                }
            }
            return bounds
        }

        override fun onProgress(insets: android.view.WindowInsets, running: List<WindowInsetsAnimation>) = insets
    })
}

@Composable
private fun Notices(notice: Notice, vm: AppViewModel) {
    val ok = stringResource(R.string.ok)
    when (notice) {
        is Notice.ImportFailed -> {
            val reason = stringResource(if (notice.reason == ImportFailure.IO) R.string.import_failed_io else R.string.open_failed)
            // The file is named even when it came alone: shared from a chat, it may not be the one the reader thinks.
            val names = notice.fileNames.filter(String::isNotBlank)
            val text = if (names.isNotEmpty()) reason + "\n\n" + names.joinToString("\n") else reason
            MessageDialog(text = text, confirm = ok, onConfirm = vm::dismissNotice, onDismiss = vm::dismissNotice)
        }
        is Notice.AlreadyInLibrary -> MessageDialog(
            text = stringResource(R.string.already_in_library, notice.title),
            confirm = stringResource(R.string.action_read),
            dismiss = stringResource(R.string.card_close),
            onConfirm = {
                vm.dismissNotice()
                vm.requestEnter(notice.bookId)
            },
            onDismiss = vm::dismissNotice,
        )
        Notice.NothingToOpen -> MessageDialog(stringResource(R.string.nothing_to_open), ok, vm::dismissNotice, vm::dismissNotice)
        is Notice.BookMissing -> MessageDialog(stringResource(R.string.book_missing, notice.title), ok, vm::dismissNotice, vm::dismissNotice)
        Notice.OpenFailed -> MessageDialog(stringResource(R.string.open_failed_reading), ok, vm::dismissNotice, vm::dismissNotice)
        Notice.ReopenFailed -> MessageDialog(stringResource(R.string.reopen_failed), ok, vm::dismissNotice, vm::dismissNotice)
        Notice.PageFailed -> MessageDialog(stringResource(R.string.page_failed), ok, vm::dismissNotice, vm::dismissNotice)
        Notice.SilenceStillOn -> MessageDialog(
            stringResource(R.string.ritual_silence_still_on, stringResource(ModeR.string.reading_mode_name)),
            ok,
            vm::dismissNotice,
            vm::dismissNotice,
        )
        Notice.LogEmpty -> MessageDialog(stringResource(R.string.log_empty), ok, vm::dismissNotice, vm::dismissNotice)
        is Notice.FontFailed -> MessageDialog(
            stringResource(R.string.font_failed) + "\n\n" + notice.fileNames.joinToString("\n"),
            ok,
            vm::dismissNotice,
            vm::dismissNotice,
        )
        is Notice.DeleteFont -> MessageDialog(
            title = stringResource(R.string.font_delete_title),
            text = stringResource(R.string.font_delete_text, notice.name),
            confirm = stringResource(R.string.delete_confirm),
            dismiss = stringResource(R.string.cancel),
            onConfirm = { vm.deleteFont(notice.id) },
            onDismiss = vm::dismissNotice,
        )
    }
}
