package app.inkmode

import app.inkmode.mode.enterImmersive
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ComponentName
import android.content.ContentResolver
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.snapshotFlow
import androidx.core.content.FileProvider
import androidx.core.content.IntentCompat
import androidx.core.graphics.drawable.toDrawable
import androidx.lifecycle.lifecycleScope
import app.inkmode.ui.ActivityActions
import app.inkmode.ui.AppRoot
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The app's only activity: library, rituals, the page, settings. It is also the activity Android
 * 15+ links from the "Reading" mode in Settings, so it must stay exported.
 */
class MainActivity : ComponentActivity(), ActivityActions {

    private val vm: AppViewModel by viewModels()
    private val app get() = application as ReaderApp

    private val pickBooks = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        vm.importPicked(uris)
    }

    private val pickFonts = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        vm.addFonts(uris)
    }

    private val pickFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree != null) vm.addFolder(tree)
    }

    /** The system page for Do Not Disturb access; on the way back the entry continues, granted or not. */
    private val silenceSettings = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        vm.onPermissionReturned()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applyTone(vm.appearance.tone)
        requestedOrientation = vm.screenOrientation.request
        setContent { AppRoot(vm, this) }
        lifecycleScope.launch {
            snapshotFlow { vm.appearance.tone }.collect(::applyTone)
        }
        lifecycleScope.launch {
            snapshotFlow { vm.screenOrientation }.collect { requestedOrientation = it.request }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            // No screenshot of the page for the way back: after a long absence the return is a
            // ritual, and the system would show the page with both bars over it before the veil.
            // Without one it shows the tone's background, the colour of the veil.
            lifecycleScope.launch {
                snapshotFlow { vm.screen == Screen.Reading }.collect { reading -> setRecentsScreenshotEnabled(!reading) }
            }
        }
        if (savedInstanceState == null) handleIntent(intent)
    }

    /**
     * Bars hidden before the window has focus can stay shown: a book reopened at a cold start (after
     * the process died while reading) kept the navigation bar. With focus, the page hides them again.
     */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // Keys released while another window had focus never come here.
        if (!hasFocus) {
            chord.reset()
            vm.releaseCheckButtons()
        }
        if (hasFocus && (vm.screen == Screen.Reading || vm.screen == Screen.TapZones || vm.ritual != null)) window.enterImmersive()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        vm.onStart()
    }

    override fun onResume() {
        super.onResume()
        vm.onResume()
    }

    override fun onStop() {
        vm.onStop()
        super.onStop()
    }

    private val keys = Handler(Looper.getMainLooper())

    /** Only-the-keys mode: one key turns, both together are the menu. */
    private val chord = VolumeChord(
        post = { delay, action ->
            val run = Runnable(action)
            keys.postDelayed(run, delay)
            ({ keys.removeCallbacks(run) })
        },
        onTurn = { forward -> vm.onVolumeKey(forward) },
        onChord = { vm.onVolumeChord() },
    )

    /**
     * Volume keys turn pages when enabled; one press is one page, a held key does not repeat. While
     * they are being checked, they go to the check and the volume stays as it is.
     */
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val button = volumeButton(keyCode) ?: return super.onKeyDown(keyCode, event)
        if (vm.checkingButtons) {
            if (event.repeatCount == 0) vm.onCheckButton(button, down = true)
            return true
        }
        val forward = button == vm.volumeForward
        if (vm.keysOnly && vm.turnsWithVolumeKeys) {
            if (event.repeatCount == 0) chord.down(forward)
            return true
        }
        val used = if (event.repeatCount == 0) vm.onVolumeKey(forward) else vm.turnsWithVolumeKeys
        return used || super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        val button = volumeButton(keyCode) ?: return super.onKeyUp(keyCode, event)
        if (vm.checkingButtons) {
            vm.onCheckButton(button, down = false)
            return true
        }
        if (chord.up(button == vm.volumeForward) || vm.turnsWithVolumeKeys) return true
        return super.onKeyUp(keyCode, event)
    }

    private fun volumeButton(keyCode: Int): VolumeButton? = when (keyCode) {
        KeyEvent.KEYCODE_VOLUME_DOWN -> VolumeButton.DOWN
        KeyEvent.KEYCODE_VOLUME_UP -> VolumeButton.UP
        else -> null
    }

    // --- Intents from other apps ---

    private fun handleIntent(intent: Intent) {
        // Reopened from Recents (after a reboot, say): the intent is the old one that started the
        // task, its book long imported and its permission to read it gone.
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        try {
            if (BuildConfig.DEBUG) {
                // Testing via adb: am start -n app.inkmode/.MainActivity --es import_path /path/to/book
                intent.getStringExtra(EXTRA_IMPORT_PATH)?.let { path ->
                    vm.importDebugFile(File(path), openAfter = !intent.getBooleanExtra(EXTRA_IMPORT_ONLY, false))
                    return
                }
            }
            when (intent.action) {
                Intent.ACTION_VIEW -> intent.data?.let(::openExternal)
                Intent.ACTION_SEND -> {
                    val uri = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                        ?: intent.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri
                    if (uri != null) openExternal(uri) else vm.nothingToOpen()
                }
            }
        } catch (e: RuntimeException) {
            // Extras another app sent that do not unparcel (BadParcelableException and the like).
            app.errorLog.log("Could not read an intent from another app", e)
            vm.nothingToOpen()
        }
    }

    /**
     * Only content another app grants: never a file path, which would let a sender make the
     * reader copy its own private files, nor our own provider, which serves the error log.
     */
    private fun openExternal(uri: Uri) {
        val ours = uri.authority?.let { it == packageName || it.startsWith("$packageName.") } == true
        if (uri.scheme != ContentResolver.SCHEME_CONTENT || ours) {
            vm.nothingToOpen()
            return
        }
        vm.openExternal(uri)
    }

    // --- ActivityActions ---

    /**
     * What the picker lets the reader choose: the types of supported formats, so pictures
     * and the like are greyed out. Untyped files (octet-stream) stay choosable, since messengers and
     * browsers save books so, and so does text of any kind; the content is checked on import anyway.
     */
    private val BOOK_TYPES = arrayOf(
        "application/epub+zip",
        "application/x-fictionbook+xml",
        "application/x-fictionbook",
        "text/fb2+xml",
        "application/x-zip-compressed-fb2",
        "application/zip",
        "application/x-zip-compressed",
        "application/x-mobipocket-ebook",
        "application/vnd.amazon.ebook",
        "application/vnd.amazon.mobi8-ebook",
        "application/msword",
        "application/pdf",
        "image/vnd.djvu",
        "image/x-djvu",
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "application/vnd.oasis.opendocument.text",
        "application/rtf",
        "application/xhtml+xml",
        "application/octet-stream",
        "text/*",
    )

    /** Font files as phones and browsers label them; anything unlabelled is checked when added. */
    private val FONT_TYPES = arrayOf(
        "font/*",
        "application/x-font-ttf",
        "application/x-font-otf",
        "application/x-font-truetype",
        "application/x-font-opentype",
        "application/vnd.ms-opentype",
        "application/font-sfnt",
        "application/octet-stream",
    )

    override fun pickFonts() {
        try {
            pickFonts.launch(FONT_TYPES)
        } catch (e: ActivityNotFoundException) {
            app.errorLog.log("No document picker for fonts", e)
        }
    }

    override fun pickBooks() {
        try {
            pickBooks.launch(BOOK_TYPES)
        } catch (e: ActivityNotFoundException) {
            app.errorLog.log("No document picker", e)
        }
    }

    override fun pickFolder() {
        try {
            pickFolder.launch(null)
        } catch (e: ActivityNotFoundException) {
            app.errorLog.log("No folder picker", e)
        }
    }

    override fun openSilenceSettings(returnHere: Boolean) {
        val intent = app.readingMode.permissionIntent()
        try {
            if (returnHere) silenceSettings.launch(intent) else startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            app.errorLog.log("No Do Not Disturb access settings", e)
            if (returnHere) vm.onPermissionReturned()
        }
    }

    override fun shareLog() {
        lifecycleScope.launch {
            val file = withContext(Dispatchers.IO) { app.errorLog.exportForSharing() }
            if (file == null) {
                vm.showNotice(Notice.LogEmpty)
                return@launch
            }
            val uri = FileProvider.getUriForFile(this@MainActivity, "$packageName.files", file)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, getString(R.string.share_log_subject, getString(R.string.app_name)))
                clipData = ClipData.newRawUri(null, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            try {
                val chooser = Intent.createChooser(send, getString(R.string.settings_send_log))
                    // The reader takes text files too, but the journal is not a book.
                    .putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(ComponentName(this@MainActivity, MainActivity::class.java)))
                startActivity(chooser)
            } catch (e: ActivityNotFoundException) {
                app.errorLog.log("Nothing to share the log with", e)
            }
        }
    }

    // --- Window ---

    /** System bar icons and the window background follow the tone; so does the next cold-start splash. */
    private fun applyTone(tone: Tone) {
        val style = if (tone.isDark) SystemBarStyle.dark(Color.TRANSPARENT) else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
        window.setBackgroundDrawable(tone.background.toDrawable())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            splashScreen.setSplashScreenTheme(
                when (tone) {
                    Tone.PAPER -> R.style.Theme_Reader_Splash_Paper
                    Tone.SEPIA -> R.style.Theme_Reader_Splash_Sepia
                    Tone.NIGHT -> R.style.Theme_Reader_Splash_Night
                },
            )
        }
    }

    private companion object {
        const val EXTRA_IMPORT_PATH = "import_path"
        const val EXTRA_IMPORT_ONLY = "import_only"
    }
}
