package app.inkmode.mode

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * The session with a fake clock, a fake DND rule and a fake alarm. "Process death" is a new
 * [ReadingSession] over the same store with another process token, as after a restart. Every
 * write to the store, the rule or the alarm is a step a process can die before (see [step]).
 */
class ReadingSessionTest {

    private class ProcessDeath : RuntimeException()

    private inner class MemoryStore : SessionStore {
        var record = SessionRecord()
        override fun load() = record
        override fun save(record: SessionRecord) { step(); this.record = record }
    }

    private inner class FakeRule : Silence {
        var permission = true
        /** The condition the system holds for our rule: what decides whether the phone is silenced. */
        var active = false
        /**
         * Android 15+ with the mode disabled in Settings, or lagging: the condition is set, but the
         * rule is not active, so on() reports false and isOn() says off.
         */
        var refuses = false
        var lastOffByUser: Boolean? = null
        override fun on(): Boolean { step(); if (permission) active = true; return permission && !refuses }
        override fun off(byUser: Boolean) { step(); active = false; lastOffByUser = byUser }
        override fun isOn() = active && !refuses
    }

    private inner class FakeAlarm : Alarm {
        var time: Long? = null
        override fun at(elapsedMillis: Long) { step(); time = elapsedMillis }
        override fun cancel() { step(); time = null }
    }

    private var clock = 0L
    private var boot = 1
    private var processes = 0
    private val store = MemoryStore()
    private val rule = FakeRule()
    private val alarm = FakeAlarm()
    private var session = newProcess()

    /** Steps left before the process dies; negative for a process that does not die. */
    private var stepsLeft = -1

    private fun step() {
        if (stepsLeft == 0) throw ProcessDeath()
        if (stepsLeft > 0) stepsLeft--
    }

    private fun newProcess() = ReadingSession(store, rule, alarm, process = "p${++processes}", boot = boot, now = { clock })

    /** Pending alarms are dropped and the clock starts again from zero. */
    private fun reboot() {
        boot++
        clock = 30_000
        alarm.time = null
        session = newProcess()
    }

    private fun advance(minutes: Int) = advance(minutes.minutes)

    private fun advance(time: Duration) { clock += time.inWholeMilliseconds }

    private fun at(minutes: Int) = at(minutes.minutes)

    private fun at(time: Duration) = time.inWholeMilliseconds

    /** The system delivering the pending alarm, if it is due. Delivered late on purpose: alarms are inexact. */
    private fun deliverAlarm() {
        val time = alarm.time ?: return
        if (clock < time) return
        alarm.time = null
        session.onAlarm()
    }

    @Test
    fun `reading time counts only the foreground`() {
        assertTrue(session.enter().silenceOn)
        advance(5)
        session.onBackground()
        advance(30.seconds)
        assertEquals(ForegroundResult.Resumed(silenceOn = true), session.onForeground())
        advance(12)

        val result = session.exit()
        assertEquals(17.minutes, result.readingTime)
        assertTrue(result.silenceWasOn)
        assertFalse(rule.active)
        assertEquals(true, rule.lastOffByUser)
        assertNull(alarm.time)
        assertFalse(session.isReading)
    }

    @Test
    fun `back within the grace period, silence off while away, on again with no ritual`() {
        session.enter()
        advance(2)
        session.onBackground()
        assertFalse(rule.active, "released as soon as the page leaves the screen")
        assertEquals(false, rule.lastOffByUser)
        assertEquals(at(3), alarm.time)
        advance(50.seconds)
        deliverAlarm()
        assertFalse(rule.active)

        assertEquals(ForegroundResult.Resumed(silenceOn = true), session.onForeground())
        assertTrue(rule.active)
        // The background alarm became a heartbeat for the new foreground stretch.
        assertEquals(at(12.minutes + 50.seconds), alarm.time)
    }

    @Test
    fun `away longer than the grace period, ritual and silence on return`() {
        session.enter()
        advance(4)
        session.onBackground()
        assertFalse(rule.active)
        advance(1)
        deliverAlarm()
        assertFalse(rule.active)
        assertEquals(false, rule.lastOffByUser)
        assertTrue(session.isReading)
        assertFalse(session.isSilenceOn)

        advance(5)
        assertEquals(ForegroundResult.Reentered(silenceOn = true), session.onForeground())
        assertTrue(rule.active)
        advance(6)
        assertEquals(10.minutes, session.exit().readingTime)
    }

    @Test
    fun `a locked screen releases silence at once, unlocking turns it on again`() {
        session.enter()
        advance(20)
        session.onBackground() // the screen locks: the activity stops
        assertFalse(rule.active)
        advance(1)
        deliverAlarm()
        assertFalse(rule.active)

        advance(30)
        assertEquals(ForegroundResult.Reentered(silenceOn = true), session.onForeground()) // unlocked
        assertTrue(rule.active)
        assertEquals(at(61), alarm.time, "a heartbeat while the page is shown, not every minute")
    }

    @Test
    fun `a late alarm does not delay the ritual`() {
        session.enter()
        session.onBackground()
        advance(2)
        assertFalse(rule.active, "released without waiting for the alarm")
        assertEquals(ForegroundResult.Reentered(silenceOn = true), session.onForeground())
    }

    @Test
    fun `process killed in the background, alarm still releases silence, launch continues the session`() {
        session.enter()
        advance(7)
        session.onBackground()
        advance(1)
        session = newProcess()
        advance(10)
        deliverAlarm()
        assertFalse(rule.active)

        advance(30)
        session = newProcess()
        assertTrue(session.recoverOnLaunch())
        assertEquals(ForegroundResult.Reentered(silenceOn = true), session.onForeground())
        advance(3)
        assertEquals(10.minutes, session.exit().readingTime)
    }

    @Test
    fun `process killed in the background, relaunched within grace, no ritual`() {
        session.enter()
        advance(7)
        session.onBackground()
        advance(30.seconds)
        session = newProcess()
        assertTrue(session.recoverOnLaunch())
        assertEquals(ForegroundResult.Resumed(silenceOn = true), session.onForeground())
        assertTrue(rule.active)
    }

    @Test
    fun `process died with the page visible, the heartbeat bounds both silence and the counted time`() {
        session.enter()
        advance(10)
        deliverAlarm() // heartbeat in the living process
        assertEquals(at(20), alarm.time)
        advance(3)
        session = newProcess() // crash: no onBackground
        advance(7)
        deliverAlarm() // the pending heartbeat wakes a new process
        assertFalse(rule.active, "released at the next heartbeat after the last sign of life")

        advance(20)
        session = newProcess()
        assertTrue(session.recoverOnLaunch())
        assertEquals(ForegroundResult.Reentered(silenceOn = true), session.onForeground())
        advance(5)
        // 10 minutes up to the last heartbeat, the 3 unconfirmed minutes are lost, then 5 more.
        assertEquals(15.minutes, session.exit().readingTime)
    }

    @Test
    fun `a crash noticed by any call releases silence`() {
        session.enter()
        advance(30.seconds)
        alarm.cancel()
        session = newProcess()
        assertTrue(session.isReading)
        assertFalse(rule.active, "released as soon as the crash is noticed")
        // Relaunched within the grace period of the last sign of life: no ritual, silence on again.
        assertEquals(ForegroundResult.Resumed(silenceOn = true), session.onForeground())
        assertTrue(rule.active)
    }

    @Test
    fun `alarms lost to a force-stop, launch releases an expired silence`() {
        session.enter()
        session.onBackground()
        alarm.cancel()
        advance(60)
        session = newProcess()
        assertTrue(session.recoverOnLaunch())
        assertFalse(rule.active)
    }

    @Test
    fun `a reboot within the grace period releases silence at boot, the return is a re-entry`() {
        advance(60)
        session.enter()
        advance(1)
        session.onBackground()
        reboot()
        session.onAlarm() // BOOT_COMPLETED
        assertFalse(rule.active, "time across a reboot is unknown, so the grace period is over")
        assertNull(alarm.time)

        assertTrue(session.recoverOnLaunch())
        assertEquals(ForegroundResult.Reentered(silenceOn = true), session.onForeground())
        advance(2)
        assertEquals(3.minutes, session.exit().readingTime)
    }

    @Test
    fun `a reboot the boot count misses is caught by the clock being behind the record`() {
        advance(60)
        session.enter()
        session.onBackground()
        alarm.time = null
        clock = 30_000 // rebooted, same boot number
        session = newProcess()
        session.onAlarm()
        assertFalse(rule.active)
    }

    @Test
    fun `a crash followed by a reboot counts the time up to the last sign of life and releases at boot`() {
        advance(60)
        session.enter()
        advance(10)
        deliverAlarm() // heartbeat
        advance(5)
        reboot()
        session.onAlarm()
        assertFalse(rule.active)
        assertEquals(ForegroundResult.Reentered(silenceOn = true), session.onForeground())
        assertEquals(10.minutes, session.exit().readingTime)
    }

    @Test
    fun `launch while not reading releases a rule left active`() {
        rule.active = true
        assertFalse(session.recoverOnLaunch())
        assertFalse(rule.active)
        assertEquals(false, rule.lastOffByUser)
        assertEquals(ForegroundResult.NotReading, session.onForeground())
    }

    @Test
    fun `without permission reading works, silently reporting no silence`() {
        rule.permission = false
        assertFalse(session.enter().silenceOn)
        advance(3)
        session.onBackground()
        advance(20)
        deliverAlarm() // armed all the same: releasing a rule that is off is harmless
        assertEquals(ForegroundResult.Reentered(silenceOn = false), session.onForeground())
        advance(2)
        val result = session.exit()
        assertEquals(5.minutes, result.readingTime)
        assertFalse(result.silenceWasOn)
    }

    @Test
    fun `user switching silence off is respected, not answered`() {
        session.enter()
        advance(1)
        rule.active = false // the user, from the shade
        session.onBackground()
        advance(30.seconds)
        assertEquals(ForegroundResult.Resumed(silenceOn = false), session.onForeground())
        assertFalse(rule.active, "never switched back on behind the user's back")
        assertFalse(session.exit().silenceWasOn)
    }

    @Test
    fun `entering again inside a session continues it`() {
        session.enter()
        advance(4)
        session.enter()
        advance(2)
        assertEquals(6.minutes, session.exit().readingTime)
    }

    @Test
    fun `a condition the system holds without activating the rule is released after backgrounding`() {
        rule.refuses = true
        assertFalse(session.enter().silenceOn)
        assertTrue(rule.active)
        session.onBackground()
        advance(10)
        deliverAlarm()
        assertFalse(rule.active)
    }

    @Test
    fun `a condition the system holds without activating the rule is released after a crash while visible`() {
        rule.refuses = true
        session.enter()
        advance(3)
        session = newProcess()
        advance(7)
        deliverAlarm()
        assertFalse(rule.active)
    }

    @Test
    fun `a condition the system holds without activating the rule is released when returning and exiting`() {
        rule.refuses = true
        session.enter()
        session.onBackground()
        advance(30.seconds)
        assertEquals(ForegroundResult.Resumed(silenceOn = false), session.onForeground())
        assertFalse(session.exit().silenceWasOn)
        assertFalse(rule.active)
    }

    @Test
    fun `a condition the system holds without activating the rule is released by a relaunch after alarms were lost`() {
        rule.refuses = true
        session.enter()
        session.onBackground()
        alarm.time = null
        advance(60)
        session = newProcess()
        assertTrue(session.recoverOnLaunch())
        assertFalse(rule.active)
    }

    @Test
    fun `launch while not reading releases a condition the system holds without activating the rule`() {
        rule.refuses = true
        rule.active = true
        assertFalse(session.recoverOnLaunch())
        assertFalse(rule.active)
    }

    @Test
    fun `a death at any step of entering is released by the alarm alone`() {
        diesAtEveryStep(prepare = {}) { session.enter() }
    }

    @Test
    fun `a death at any step of entering again from the background is released by the alarm alone`() {
        diesAtEveryStep(prepare = { session.enter(); advance(2); session.onBackground(); advance(2) }) { session.enter() }
    }

    @Test
    fun `a death at any step of the re-entry after the grace period is released by the alarm alone`() {
        diesAtEveryStep(prepare = { session.enter(); session.onBackground(); advance(15); deliverAlarm() }) {
            assertIs<ForegroundResult.Reentered>(session.onForeground())
        }
    }

    @Test
    fun `a death at any step of going to the background is released by the alarm alone`() {
        diesAtEveryStep(prepare = { session.enter(); advance(3) }) { session.onBackground() }
    }

    @Test
    fun `a death at any step of exiting is released by the alarm alone`() {
        diesAtEveryStep(prepare = { session.enter(); advance(3) }) { session.exit() }
    }

    /**
     * Runs [action] in a process that dies before its first step, then before its second, and so
     * on, and once more where it dies right after finishing; with a rule that activates and one
     * that does not. After each death no one relaunches the app: only alarms are delivered, and
     * they alone must leave the condition false.
     */
    private fun diesAtEveryStep(prepare: () -> Unit, action: () -> Unit) {
        for (refuses in listOf(false, true)) {
            var steps = 0
            do {
                clock = 0
                store.record = SessionRecord()
                alarm.time = null
                rule.active = false
                rule.refuses = refuses
                session = newProcess()
                prepare()
                stepsLeft = steps
                val died = try {
                    action()
                    false
                } catch (_: ProcessDeath) {
                    true
                } finally {
                    stepsLeft = -1
                }
                session = newProcess()
                repeat(4) { advance(10); deliverAlarm() }
                assertFalse(rule.active, "refuses=$refuses, died before step $steps")
                steps++
            } while (died)
        }
    }
}
