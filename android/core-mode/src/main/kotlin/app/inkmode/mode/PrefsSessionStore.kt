package app.inkmode.mode

import android.content.Context
import android.content.SharedPreferences
import android.provider.Settings
import androidx.core.content.edit
import java.util.UUID

internal fun modePrefs(context: Context): SharedPreferences =
    context.getSharedPreferences("reading_mode", Context.MODE_PRIVATE)

/** Changes on every process start; see [ReadingSession] for how it detects a crash while reading. */
internal val processToken: String = UUID.randomUUID().toString()

/** Changes on every boot; [UNKNOWN_BOOT] where the system keeps no count. */
internal fun bootCount(context: Context): Int =
    Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, UNKNOWN_BOOT)

/**
 * An unchanged record is not written: onStart and onStop come on the main thread, often in pairs
 * (rotation). What a successor process must see goes with commit, not apply, since the app is
 * often killed right after going to the background: leaving the foreground (exit, background) and
 * silence going on or off. The rest (a new foreground stretch, the heartbeat) goes with apply. It
 * is lost only if the process dies within moments, and then the page is no longer shown anyway,
 * and the armed alarm releases silence.
 */
internal class PrefsSessionStore(private val prefs: SharedPreferences) : SessionStore {

    override fun load() = SessionRecord(
        phase = prefs.getString(PHASE, null)?.let { runCatching { Phase.valueOf(it) }.getOrNull() } ?: Phase.IDLE,
        readMillis = prefs.getLong(READ, 0),
        since = prefs.getLong(SINCE, 0),
        lastAlive = prefs.getLong(LAST_ALIVE, 0),
        process = prefs.getString(PROCESS, null).orEmpty(),
        boot = prefs.getInt(BOOT, UNKNOWN_BOOT),
        silence = prefs.getBoolean(SILENCE, false),
        resume = prefs.getBoolean(RESUME, false),
    )

    override fun save(record: SessionRecord) {
        val old = load()
        if (record == old) return
        val durable = (record.phase != old.phase && record.phase != Phase.FOREGROUND) || record.silence != old.silence
        prefs.edit(commit = durable) {
            putString(PHASE, record.phase.name)
            putLong(READ, record.readMillis)
            putLong(SINCE, record.since)
            putLong(LAST_ALIVE, record.lastAlive)
            putString(PROCESS, record.process)
            putInt(BOOT, record.boot)
            putBoolean(SILENCE, record.silence)
            putBoolean(RESUME, record.resume)
        }
    }

    private companion object {
        const val PHASE = "session.phase"
        const val READ = "session.readMillis"
        const val SINCE = "session.since"
        const val LAST_ALIVE = "session.lastAlive"
        const val PROCESS = "session.process"
        const val BOOT = "session.boot"
        const val SILENCE = "session.silence"
        const val RESUME = "session.resume"
    }
}
