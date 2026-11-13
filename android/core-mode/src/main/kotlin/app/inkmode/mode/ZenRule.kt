package app.inkmode.mode

import android.app.AutomaticZenRule
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import android.service.notification.Condition
import android.service.notification.ZenPolicy
import androidx.core.content.edit

/**
 * The app's single "Reading" [AutomaticZenRule]. Silence is our rule's state and nothing else:
 * `setInterruptionFilter` is never called, so the user's own DND, if on, stays on after we leave.
 *
 * The app has no ConditionProviderService, so the rule has no owner and a configuration activity
 * instead; the system requires one of the two. On Android 15+ the rule shows up in Settings as a
 * mode with our name, icon and trigger description, and that activity is linked from its page.
 * The user can switch it off from the shade there; we never switch it back on behind their back.
 *
 * Every failure (no permission, access revoked mid-session, the system refusing) reads as
 * "silence is off": reading goes on with notifications. [off] is idempotent, so the session calls
 * it on every release path without asking whether silence is on.
 *
 * One gap the app cannot close: revoking access while the rule is active leaves it active (seen on
 * Android 16) and every call to it refused. The user can still switch the mode off in the shade,
 * and the first launch after access is back releases it.
 */
internal class ZenRule(
    private val context: Context,
    private val prefs: SharedPreferences,
    /** Null for callers that only turn silence off, such as the alarm receiver. */
    private val configurationActivity: ComponentName?,
) : Silence {

    private val nm = context.getSystemService(NotificationManager::class.java)

    private val conditionId: Uri = Condition.newId(context).appendPath("reading").build()

    val hasPermission: Boolean get() = nm.isNotificationPolicyAccessGranted

    /**
     * On Android 15+ a true condition does not make the rule active while the user has the mode
     * disabled in Settings, or before the system catches up. The condition then goes back to false
     * before reporting failure: left true, it would silence the phone as soon as the mode is
     * enabled again, with no book open.
     */
    override fun on(): Boolean {
        val activity = checkNotNull(configurationActivity) { "Turning silence on needs the configuration activity" }
        val active = guarded {
            val id = ensureRule(activity) ?: return@guarded false
            markMaybeActive(true)
            // Before Android 15, turning DND off in the shade snoozes an active rule until its
            // condition goes false, ignoring every "true" meanwhile. A false first clears that, so
            // the user's tap to read wins, as SOURCE_USER_ACTION makes it win on 15+.
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                nm.setAutomaticZenRuleState(id, condition(Condition.STATE_FALSE, byUser = true))
            }
            nm.setAutomaticZenRuleState(id, condition(Condition.STATE_TRUE, byUser = true))
            isOn() != false
        } ?: false
        if (!active) off(byUser = false)
        return active
    }

    override fun off(byUser: Boolean) {
        guarded {
            val id = ruleId()
            if (id != null) nm.setAutomaticZenRuleState(id, condition(Condition.STATE_FALSE, byUser))
            // Released, or there is no rule to release. Without access nothing gets here.
            markMaybeActive(false)
        }
    }

    /**
     * Our rule may still be active, and without access the app cannot switch it off: access was
     * revoked while silence was on. Only the user can, in the shade or Settings.
     */
    val mayBeStuckOn: Boolean get() = !hasPermission && prefs.getBoolean(MAYBE_ACTIVE, false)

    /** Remembers whether the rule's condition may be true; written only on a change. */
    private fun markMaybeActive(value: Boolean) {
        if (prefs.getBoolean(MAYBE_ACTIVE, false) == value) return
        prefs.edit(commit = true) { putBoolean(MAYBE_ACTIVE, value) }
    }

    override fun isOn(): Boolean? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) return null
        return guarded {
            val id = ruleId() ?: return@guarded false
            nm.getAutomaticZenRuleState(id) == Condition.STATE_TRUE
        } ?: false
    }

    /**
     * Our rule in the system, if any. When the saved id is lost (app data cleared) or stale, the
     * rule is found by its condition id, so a rule left active can still be released.
     */
    private fun ruleId(): String? =
        prefs.getString(RULE_ID, null)?.takeIf { nm.getAutomaticZenRule(it) != null }
            ?: nm.automaticZenRules.entries.firstOrNull { it.value.conditionId == conditionId }?.key

    /**
     * The id of our rule, created or brought up to date as needed. It may be gone: on Android 15+
     * the user can delete the mode in Settings, and older versions may drop an app's rules along
     * with its access.
     * An existing rule is only rewritten when its definition changed, because before Android 15
     * an update deactivates the rule, and on 15+ it would be pointless churn.
     */
    private fun ensureRule(activity: ComponentName): String? {
        val rule = buildRule(activity)
        val fingerprint = "$RULE_VERSION|${rule.name}|${context.getString(R.string.reading_mode_trigger)}|${activity.flattenToString()}"

        // A rule found by its condition is adopted instead of adding a twin.
        val id = ruleId()
        if (id != null) {
            if (prefs.getString(RULE_FINGERPRINT, null) != fingerprint) nm.updateAutomaticZenRule(id, rule)
            remember(id, fingerprint)
            return id
        }
        return nm.addAutomaticZenRule(rule)?.also { remember(it, fingerprint) }
    }

    /**
     * Skipped when nothing changed, so entering is not a disk write on the main thread every time.
     * A change is rare (the first entry, a new rule definition), so it may as well be a commit.
     */
    private fun remember(id: String, fingerprint: String) {
        if (prefs.getString(RULE_ID, null) == id && prefs.getString(RULE_FINGERPRINT, null) == fingerprint) return
        prefs.edit(commit = true) { putString(RULE_ID, id); putString(RULE_FINGERPRINT, fingerprint) }
    }

    private fun buildRule(activity: ComponentName): AutomaticZenRule {
        val name = context.getString(R.string.reading_mode_name)
        val filter = NotificationManager.INTERRUPTION_FILTER_PRIORITY
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            return AutomaticZenRule(name, null, activity, conditionId, policy(), filter, true)
        }
        return AutomaticZenRule.Builder(name, conditionId)
            .setConfigurationActivity(activity)
            .setZenPolicy(policy())
            .setInterruptionFilter(filter)
            // "Triggered by entering an immersive activity": exactly a full-screen page.
            .setType(AutomaticZenRule.TYPE_IMMERSIVE)
            .setTriggerDescription(context.getString(R.string.reading_mode_trigger))
            .setIconResId(R.drawable.ic_reading_mode)
            // Switching it on from Settings would silence the phone with no book open and no way
            // for the app to notice; the mode belongs to the reading screen.
            .setManualInvocationAllowed(false)
            .build()
    }

    /**
     * Calls from anyone and repeat callers get through, and alarms must never be silenced. Media
     * stays allowed: the reader makes no sound itself, so the only media playing is music the user
     * started on purpose, which is not a notification. Priority channels (Android 15+) stay
     * allowed too: an app the user let through DND, such as a glucose monitor, must not go quiet
     * because a book is open. Every visual effect of a silenced notification is hidden; calls and
     * alarms are not silenced, so their full-screen screens still appear.
     */
    private fun policy(): ZenPolicy = ZenPolicy.Builder()
        .allowCalls(ZenPolicy.PEOPLE_TYPE_ANYONE)
        .allowRepeatCallers(true)
        .allowAlarms(true)
        .allowMedia(true)
        .allowMessages(ZenPolicy.PEOPLE_TYPE_NONE)
        .allowEvents(false)
        .allowReminders(false)
        .allowSystem(false)
        .hideAllVisualEffects()
        .apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) allowConversations(ZenPolicy.CONVERSATION_SENDERS_NONE)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) allowPriorityChannels(true)
        }
        .build()

    /**
     * On Android 15+ the source matters: a state coming from a user action overrides the user's
     * earlier toggle in the shade, anything else is ignored while that toggle stands. Entering and
     * exiting are taps; the timeout and cleanups are not, so they never undo the user's choice.
     */
    private fun condition(state: Int, byUser: Boolean): Condition {
        val summary = context.getString(R.string.reading_mode_name)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) return Condition(conditionId, summary, state)
        return Condition(conditionId, summary, state, if (byUser) Condition.SOURCE_USER_ACTION else Condition.SOURCE_CONTEXT)
    }

    /** Access can be revoked at any moment, which turns every call into a SecurityException. */
    private inline fun <T> guarded(block: () -> T): T? =
        if (hasPermission) runCatching(block).getOrNull() else null

    private companion object {
        const val RULE_ID = "rule.id"
        const val RULE_FINGERPRINT = "rule.fingerprint"
        const val MAYBE_ACTIVE = "rule.maybe_active"

        /** Bump when [buildRule] or [policy] change, so existing installs get the new definition. */
        const val RULE_VERSION = 1
    }
}
