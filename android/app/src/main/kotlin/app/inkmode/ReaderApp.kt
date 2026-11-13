package app.inkmode

import android.app.Application
import android.content.ComponentName
import android.os.StrictMode
import app.inkmode.data.Library
import app.inkmode.mode.ReadingMode
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking

/** Process-wide objects. No DI framework: there are only a few of them. */
class ReaderApp : Application() {

    lateinit var errorLog: ErrorLog
        private set

    val library: Library by lazy { Library.get(this) }

    val readingMode: ReadingMode by lazy { ReadingMode(this, ComponentName(this, MainActivity::class.java)) }

    val prefs: ReaderPrefs by lazy { ReaderPrefs(this) }

    val fonts: Fonts by lazy { Fonts(assets, CustomFonts(filesDir)) }

    /**
     * For short writes that must finish even when the screen that asked for them is gone, such as
     * saving positions on the way to the background. Lives as long as the process.
     */
    val appScope: CoroutineScope by lazy {
        CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + CoroutineExceptionHandler { _, e -> errorLog.log("Background task failed", e) })
    }

    override fun onCreate() {
        super.onCreate()
        errorLog = ErrorLog(this).apply { catchCrashes() }
        // The first screen needs the settings, the session state and the library at once; reading
        // their files here, off the main thread, lets onCreate find them loaded.
        // Only reads: the session itself is touched on the main thread alone.
        Thread({
            try {
                val appearance = prefs.appearance
                getSharedPreferences(MODE_PREFS, MODE_PRIVATE).all
                getSharedPreferences(ReaderPrefs.SESSION_PREFS, MODE_PRIVATE).all
                // The interface fonts first: the first frame waits for them. Then the database and
                // the page fonts, before the first book opens.
                fonts.interfaceTypeface(FontChoice.SOURCE_SANS)
                fonts.interfaceTypeface(FontChoice.LITERATA)
                runBlocking { library.current() }
                fonts.pageTypeface(appearance)
                fonts.typeface(FontChoice.SOURCE_SANS)
            } catch (e: Exception) {
                errorLog.log("Warm-up failed", e)
            }
        }, "warm-up").start()
        if (BuildConfig.DEBUG) {
            // Logged, not fatal: core-mode and settings read small preference files on purpose.
            StrictMode.setThreadPolicy(StrictMode.ThreadPolicy.Builder().detectAll().penaltyLog().build())
            StrictMode.setVmPolicy(StrictMode.VmPolicy.Builder().detectLeakedClosableObjects().detectActivityLeaks().detectLeakedRegistrationObjects().penaltyLog().build())
        }
    }

    private companion object {
        /** The preferences file of core-mode's session state. */
        const val MODE_PREFS = "reading_mode"
    }
}
