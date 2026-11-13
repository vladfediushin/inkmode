package app.inkmode.mode

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings

/**
 * The reading mode's system side: silence through the app's own "Reading" DND rule, and the
 * session that decides when silence goes on and off. Synchronous, main thread; every call is a
 * prefs read plus at most a couple of quick binder calls. State lives on disk, so instances are
 * cheap and interchangeable.
 *
 * How the app drives it:
 * - every launch: [recoverOnLaunch]; if it returns true, open the current page in the mode right
 *   away (the process died while reading: a continuation, not a new entry);
 * - the user taps Continue or a book: [enter], then the entry ritual; its line depends on
 *   [EnterResult.silenceOn];
 * - the reading screen's onStart / onStop: [onForeground] / [onBackground]. A rotation produces
 *   both in a row and is harmless. [ForegroundResult] says whether to show the short ritual;
 * - the user held the exit button: [exit]; [ExitResult] has the time read and whether to say
 *   "Notifications are back on".
 *
 * Silence needs Do Not Disturb access ([hasSilencePermission], [permissionIntent]). Without it, or
 * if it is revoked mid-session, everything still works, just with notifications.
 *
 * @param configurationActivity the activity Android 15+ links from the mode's page in Settings
 *   (opened with [android.app.NotificationManager.ACTION_AUTOMATIC_ZEN_RULE]); the app's main
 *   activity is enough. Must be exported and belong to this app.
 */
class ReadingMode(context: Context, configurationActivity: ComponentName) {

    private val context = context.applicationContext
    private val zenRule = ZenRule(this.context, modePrefs(this.context), configurationActivity)
    private val session = readingSession(this.context, zenRule)

    val hasSilencePermission: Boolean get() = zenRule.hasPermission

    /** A session is open, in the foreground or not. */
    val isReading: Boolean get() = session.isReading

    /** Our silence is on right now, as far as the system lets us know. */
    val isSilenceOn: Boolean get() = session.isSilenceOn

    /**
     * Do Not Disturb access was revoked while our silence was on, so the app can no longer switch
     * the "Reading" rule off; it may still be active until the user switches it off in the shade.
     * For telling the user at exit or launch, never for reacting during reading.
     */
    val isSilenceMaybeStuck: Boolean get() = zenRule.mayBeStuckOn

    /**
     * Opens the screen where the user grants DND access: this app's own page where the system has
     * one (the hidden detail action is exported by the stock Settings app), else the list of apps.
     */
    fun permissionIntent(): Intent =
        if (permissionPageIsOurs) detailIntent() else Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)

    /** The system opens the app's own access page, one switch, rather than the list of all apps. */
    val permissionPageIsOurs: Boolean
        get() = detailIntent().resolveActivity(context.packageManager) != null

    private fun detailIntent() = Intent(ACTION_POLICY_ACCESS_DETAIL, Uri.fromParts("package", context.packageName, null))

    fun enter(): EnterResult = session.enter()

    fun exit(): ExitResult = session.exit()

    fun onBackground() = session.onBackground()

    fun onForeground(): ForegroundResult = session.onForeground()

    fun recoverOnLaunch(): Boolean = session.recoverOnLaunch()

    private companion object {
        /** `Settings.ACTION_NOTIFICATION_POLICY_ACCESS_DETAIL_SETTINGS`, a system API, so not in the SDK. */
        const val ACTION_POLICY_ACCESS_DETAIL = "android.settings.NOTIFICATION_POLICY_ACCESS_DETAIL_SETTINGS"
    }
}

internal fun readingSession(context: Context, configurationActivity: ComponentName?) =
    readingSession(context, ZenRule(context, modePrefs(context), configurationActivity))

private fun readingSession(context: Context, silence: Silence) = ReadingSession(
    store = PrefsSessionStore(modePrefs(context)),
    silence = silence,
    alarm = SilenceAlarm(context),
    process = processToken,
    boot = bootCount(context),
    now = SystemClock::elapsedRealtime,
)
