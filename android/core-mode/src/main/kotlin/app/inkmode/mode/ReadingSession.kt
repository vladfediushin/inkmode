package app.inkmode.mode

import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

data class EnterResult(
    /** Silence is actually on: the ritual may say "Notifications are off until you finish reading". */
    val silenceOn: Boolean,
)

data class ExitResult(
    /** Time the page was on screen in this session; background time is not counted. */
    val readingTime: Duration,
    /** Silence was on until now: the ritual may say "Notifications are back on". */
    val silenceWasOn: Boolean,
)

sealed interface ForegroundResult {
    data object NotReading : ForegroundResult

    /** Back within [SILENCE_GRACE]: straight to the page, no ritual, silence on again if it was on when the page left. */
    data class Resumed(val silenceOn: Boolean) : ForegroundResult

    /** Away longer than [SILENCE_GRACE]: silence had been released, so a short entry ritual, silence on again. */
    data class Reentered(val silenceOn: Boolean) : ForegroundResult
}

/**
 * How long the app may be away, the screen locking included, and come back to the page without the
 * entry ritual. Silence does not wait for it: it goes off as soon as the page leaves the screen.
 */
val SILENCE_GRACE: Duration = 1.minutes

/**
 * How often a visible page proves its process alive. Longer than [SILENCE_GRACE], so the phone is
 * not woken every minute while it is read; after a crash silence lasts up to this long.
 */
internal val HEARTBEAT: Duration = 10.minutes

internal enum class Phase { IDLE, FOREGROUND, BACKGROUND }

/**
 * Everything about the session that must survive the process. Times are elapsed-realtime
 * milliseconds of boot [boot]: a moved wall clock must neither stretch nor cut the grace period.
 * Two times of the same record always come from the same boot; a time of another boot means
 * nothing now, so the grace period counts as over (see [ReadingSession.away]).
 */
internal data class SessionRecord(
    val phase: Phase = Phase.IDLE,
    /** Foreground time of the stretches already closed. */
    val readMillis: Long = 0,
    /** Start of the current foreground stretch, or the moment the app went to the background. */
    val since: Long = 0,
    /** Last moment the process showing the page was known to be alive (see [ReadingSession.onAlarm]). */
    val lastAlive: Long = 0,
    /** Process that shows the page; a different one means the reading process died while visible. */
    val process: String = "",
    /** The boot [since] and [lastAlive] belong to. */
    val boot: Int = UNKNOWN_BOOT,
    /**
     * We may have turned silence on and have not released it. Set before asking the system, so it
     * only says what to report to the user; release never depends on it.
     */
    val silence: Boolean = false,
    /** Silence was on when the page left the screen: a return within the grace period turns it on again. */
    val resume: Boolean = false,
)

/** Matches no boot, so a record without one (written by an older version) reads as from another boot. */
internal const val UNKNOWN_BOOT = Int.MIN_VALUE

internal interface SessionStore {
    fun load(): SessionRecord
    fun save(record: SessionRecord)
}

/** The system side of silence. Only ever touches the app's own rule, never the user's DND. */
internal interface Silence {
    /**
     * Turns silence on; false when there is no permission or the system refused. Even then the
     * rule's condition may have been set, so callers treat "maybe on" as on until [off].
     */
    fun on(): Boolean

    /** Idempotent. [byUser]: the user asked for it (exit), as opposed to the timeout or a cleanup. */
    fun off(byUser: Boolean)

    /** Whether our rule is active right now, or null where the system cannot tell (before Android 15). */
    fun isOn(): Boolean?
}

internal interface Alarm {
    /** At [elapsedMillis] of the current boot. */
    fun at(elapsedMillis: Long)
    fun cancel()
}

/**
 * The reading session as a state machine: not reading, page on screen, app in the background since
 * some moment. Pure Kotlin, so every rule about time is tested on the JVM with a fake clock.
 *
 * Nothing here reacts to the user switching silence off, opening the shade or leaving the app
 * (Kobo patent US9785313): the session only records what happened and releases silence on time.
 *
 * The one invariant: once the page is not visibly being read, our rule's condition ends up false,
 * at once when the app is told (onStop), at the next alarm or launch when its process died.
 * So release never trusts what [Silence.on] reported: an alarm is armed for as long as a session
 * is open, and every release path calls [Silence.off]. The record and the alarm are written before
 * silence is turned on, so a death between any two steps leaves a successor something to release.
 *
 * Process death while the page is visible (a crash; a normal kill always comes after onStop) is
 * caught by [process]: the record names the process that shows the page, and a heartbeat alarm
 * keeps [SessionRecord.lastAlive] fresh, so a successor treats the session as backgrounded at that
 * moment and releases silence. It then cannot stay on for longer than about one [HEARTBEAT] after a crash.
 *
 * @param now elapsed realtime, milliseconds since boot.
 * @param boot identifies the current boot; a reboot resets [now].
 */
internal class ReadingSession(
    private val store: SessionStore,
    private val silence: Silence,
    private val alarm: Alarm,
    private val process: String,
    private val boot: Int,
    private val now: () -> Long,
) {
    private val grace = SILENCE_GRACE.inWholeMilliseconds
    private val heartbeat = HEARTBEAT.inWholeMilliseconds

    val isReading: Boolean get() = current().phase != Phase.IDLE

    val isSilenceOn: Boolean get() = current().silence && silence.isOn() != false

    /** Entering by the user's tap. Inside a session already, this continues it instead of starting anew. */
    fun enter(): EnterResult {
        val record = current()
        val read = if (record.phase == Phase.FOREGROUND) record.readMillis + stretch(record, now()) else record.readMillis
        return EnterResult(turnOn(startForeground(SessionRecord(readMillis = read, silence = true))))
    }

    fun exit(): ExitResult {
        val record = current()
        val read = when (record.phase) {
            Phase.FOREGROUND -> record.readMillis + stretch(record, now())
            else -> record.readMillis
        }
        val silenceWasOn = record.silence && silence.isOn() != false
        silence.off(byUser = true)
        store.save(SessionRecord())
        alarm.cancel()
        return ExitResult(read.milliseconds, silenceWasOn)
    }

    /**
     * The page left the screen: minimized, closed, covered by another app, or the screen went off.
     * Silence goes off now; the alarm stays as a retry for a death before that.
     */
    fun onBackground() {
        val record = current()
        if (record.phase != Phase.FOREGROUND) return
        val t = now()
        // Switched off by the user meanwhile (Android 15+ tells): not turned on again on return.
        val wasOn = record.silence && silence.isOn() != false
        val away = record.copy(phase = Phase.BACKGROUND, readMillis = record.readMillis + stretch(record, t), since = t, resume = wasOn)
        store.save(away)
        alarm.at(t + grace)
        release(away)
    }

    fun onForeground(): ForegroundResult {
        val record = current()
        return when (record.phase) {
            Phase.IDLE -> ForegroundResult.NotReading
            Phase.FOREGROUND -> ForegroundResult.Resumed(record.silence && silence.isOn() != false)
            // Decided by time, not by whether the alarm has fired: an inexact alarm may still be pending.
            Phase.BACKGROUND -> if (away(record) < grace) {
                val started = startForeground(record.copy(silence = record.resume, resume = false))
                ForegroundResult.Resumed(record.resume && turnOn(started))
            } else {
                ForegroundResult.Reentered(turnOn(startForeground(record.copy(silence = true, resume = false))))
            }
        }
    }

    /**
     * At every app start, before showing anything. Returns whether a session is open: the app then
     * reopens the page in the mode, as a continuation rather than a new entry.
     */
    fun recoverOnLaunch(): Boolean {
        val record = current()
        if (record.phase == Phase.IDLE) {
            // Unconditionally: isOn() cannot tell a condition left true on a rule the system keeps inactive.
            silence.off(byUser = false)
            alarm.cancel()
            return false
        }
        // Alarms are lost to force-stop: release whatever a death before the release left on.
        if (record.phase == Phase.BACKGROUND) release(record)
        return true
    }

    /** The alarm (or boot) wake-up: release silence left on by a death, or keep the heartbeat going. */
    fun onAlarm() {
        val record = current()
        when (record.phase) {
            Phase.IDLE -> silence.off(byUser = false)
            Phase.FOREGROUND -> {
                val t = now()
                store.save(record.copy(lastAlive = t))
                alarm.at(t + heartbeat)
            }
            Phase.BACKGROUND -> release(record)
        }
    }

    /** Asks the system for silence; the record and the alarm are already in place for a death meanwhile. */
    private fun turnOn(record: SessionRecord): Boolean {
        val on = silence.on()
        if (!on) store.save(record.copy(silence = false))
        return on
    }

    /** Releases silence whatever the record says about it: [Silence.off] of a released rule costs nothing. */
    private fun release(record: SessionRecord): SessionRecord {
        silence.off(byUser = false)
        return if (record.silence) record.copy(silence = false).also(store::save) else record
    }

    /**
     * While the page is shown the alarm is a heartbeat, armed whether or not silence is on: the
     * system may hold our condition true even when [Silence.on] said no.
     */
    private fun startForeground(record: SessionRecord): SessionRecord {
        val t = now()
        val started = record.copy(phase = Phase.FOREGROUND, since = t, lastAlive = t, process = process, boot = boot)
        store.save(started)
        alarm.at(t + heartbeat)
        return started
    }

    /**
     * The stored record. A page left "visible" by a dead process becomes a background since its
     * last sign of life, with silence released and the grace period counted from then.
     */
    private fun current(): SessionRecord {
        val record = store.load()
        if (record.phase != Phase.FOREGROUND || record.process == process) return record
        val diedAt = maxOf(record.since, record.lastAlive)
        return record.copy(phase = Phase.BACKGROUND, readMillis = record.readMillis + diedAt - record.since, since = diedAt, resume = record.silence)
            .also(store::save)
            .let(::release)
    }

    /**
     * Time since [SessionRecord.since]. Across a reboot it is unknown, and taken as forever: the
     * boot count tells most reboots, a clock behind the record the rest.
     */
    private fun away(record: SessionRecord): Long {
        val t = now()
        return if (record.boot != boot || t < record.since) Long.MAX_VALUE else t - record.since
    }

    /** Length of the open foreground stretch. */
    private fun stretch(record: SessionRecord, end: Long) = (end - record.since).coerceAtLeast(0)
}
