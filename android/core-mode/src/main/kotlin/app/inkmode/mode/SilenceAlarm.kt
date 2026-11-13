package app.inkmode.mode

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * The session's timer, on AlarmManager rather than WorkManager: no extra dependency, and an alarm
 * wakes the device while a job waits for a Doze maintenance window. Silence goes off as soon as the
 * page leaves the screen; the alarm is the heartbeat of a visible page and the retry after a death,
 * releasing silence a process could not.
 *
 * Inexact `setAndAllowWhileIdle` needs no exact-alarm permission. The price is accuracy: the system
 * may deliver it up to ~75% of the delay late, and in Doze such alarms are rate-limited to about one
 * per 9 minutes per app. For a retry that is plenty. One PendingIntent serves both uses, so arming
 * always replaces the previous alarm.
 *
 * On the elapsed-realtime clock, as the session's times are: a wall clock moved back (by the
 * network or the user) would otherwise hold silence that much longer.
 */
internal class SilenceAlarm(private val context: Context) : Alarm {

    private val alarms = context.getSystemService(AlarmManager::class.java)

    override fun at(elapsedMillis: Long) =
        alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, elapsedMillis, pendingIntent())

    override fun cancel() = alarms.cancel(pendingIntent())

    private fun pendingIntent() = PendingIntent.getBroadcast(
        context,
        0,
        Intent(context, SilenceAlarmReceiver::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
}

/**
 * Wakes the session when the timer fires, even in a freshly started process. Boot and app update
 * come here too: they drop pending alarms, while the rule stays active in the system. After a
 * reboot the grace period counts as over, so boot releases silence.
 */
class SilenceAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            null, Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> readingSession(context, null).onAlarm()
        }
    }
}
