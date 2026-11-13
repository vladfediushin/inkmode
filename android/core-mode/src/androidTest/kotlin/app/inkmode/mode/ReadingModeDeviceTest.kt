package app.inkmode.mode

import android.app.Activity
import android.app.NotificationManager
import android.app.NotificationManager.Policy
import android.content.ComponentName
import android.os.Build
import android.os.ParcelFileDescriptor
import android.service.notification.Condition
import android.service.notification.ZenPolicy
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Before
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ConfigurationActivity : Activity()

/**
 * The real DND rule on a device. Grants this test package DND access through the shell, so it needs
 * no manual setup; leaves the device's DND off.
 */
class ReadingModeDeviceTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val nm = context.getSystemService(NotificationManager::class.java)
    private val mode = ReadingMode(context, ComponentName(context, ConfigurationActivity::class.java))

    private fun shell(command: String) {
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use { it.readBytes() }
    }

    private fun ourRules() = nm.automaticZenRules.filterValues { it.configurationActivity?.packageName == context.packageName }

    private fun ourRuleId() = ourRules().keys.single()

    private val dndOn get() = nm.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL

    @Before
    fun setUp() {
        shell("cmd notification allow_dnd ${context.packageName}")
        shell("cmd notification set_dnd off")
        mode.exit()
    }

    @After
    fun tearDown() {
        shell("cmd notification allow_dnd ${context.packageName}")
        mode.exit()
        shell("cmd notification set_dnd off")
    }

    @Test
    fun enterSilencesWithCallsAndAlarmsAllowed_exitRestores() {
        assertTrue(mode.hasSilencePermission)
        assertTrue(mode.enter().silenceOn)
        assertTrue(mode.isSilenceOn)
        assertTrue(dndOn)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            assertEquals(Condition.STATE_TRUE, nm.getAutomaticZenRuleState(ourRuleId()))
        }

        val policy = nm.consolidatedNotificationPolicy
        assertTrue(policy.priorityCategories and Policy.PRIORITY_CATEGORY_CALLS != 0)
        assertEquals(Policy.PRIORITY_SENDERS_ANY, policy.priorityCallSenders)
        assertTrue(policy.priorityCategories and Policy.PRIORITY_CATEGORY_REPEAT_CALLERS != 0)
        assertTrue(policy.priorityCategories and Policy.PRIORITY_CATEGORY_ALARMS != 0)
        assertEquals(0, policy.priorityCategories and Policy.PRIORITY_CATEGORY_MESSAGES)
        assertEquals(0, policy.priorityCategories and Policy.PRIORITY_CATEGORY_CONVERSATIONS)
        assertEquals(0, policy.priorityCategories and Policy.PRIORITY_CATEGORY_EVENTS)
        assertEquals(0, policy.priorityCategories and Policy.PRIORITY_CATEGORY_REMINDERS)
        assertTrue(policy.suppressedVisualEffects and Policy.SUPPRESSED_EFFECT_PEEK != 0)
        assertTrue(policy.suppressedVisualEffects and Policy.SUPPRESSED_EFFECT_NOTIFICATION_LIST != 0)
        assertEquals(ZenPolicy.PEOPLE_TYPE_ANYONE, ourRules().values.single().zenPolicy?.priorityCallSenders)

        val result = mode.exit()
        assertTrue(result.silenceWasOn)
        assertFalse(dndOn)
        assertFalse(mode.isReading)
    }

    @Test
    fun usersOwnDndSurvivesExit() {
        shell("cmd notification set_dnd priority")
        assertTrue(dndOn)
        assertTrue(mode.enter().silenceOn)
        mode.exit()
        assertTrue(dndOn, "the user's DND was on before reading and stays on")
    }

    @Test
    fun ruleIsCreatedOnceAndRecreatedWhenLost() {
        mode.enter()
        mode.exit()
        mode.enter()
        mode.exit()
        val first = ourRuleId()

        nm.removeAutomaticZenRule(first)
        assertTrue(mode.enter().silenceOn)
        assertNotEquals(first, ourRuleId())
        assertTrue(dndOn)
    }

    @Test
    fun leavingThePageReleasesSilenceAtOnceAndAQuickReturnRestoresIt() {
        assertTrue(mode.enter().silenceOn)
        assertTrue(dndOn)
        mode.onBackground()
        assertFalse(dndOn)
        assertEquals(ForegroundResult.Resumed(silenceOn = true), mode.onForeground())
        assertTrue(dndOn)
        assertTrue(mode.exit().silenceWasOn)
        assertFalse(dndOn)
    }

    @Test
    fun withoutPermissionReadingGoesOnWithNotifications() {
        shell("cmd notification disallow_dnd ${context.packageName}")
        assertFalse(mode.hasSilencePermission)
        assertFalse(mode.enter().silenceOn)
        assertFalse(mode.isSilenceOn)
        assertFalse(dndOn)
        assertFalse(mode.exit().silenceWasOn)
    }

    @Test
    fun permissionRevokedMidSessionDegradesSilently() {
        assertTrue(mode.enter().silenceOn)
        shell("cmd notification disallow_dnd ${context.packageName}")
        mode.onBackground()
        assertEquals(ForegroundResult.Resumed(silenceOn = false), mode.onForeground())
        assertFalse(mode.exit().silenceWasOn)

        // Android 16 keeps the active rule active after revocation and locks the app out of it.
        // With access back, the first launch releases it.
        shell("cmd notification allow_dnd ${context.packageName}")
        assertFalse(mode.recoverOnLaunch())
        assertFalse(dndOn)
    }

    @Test
    fun launchOutsideASessionReleasesALeftoverRule() {
        mode.enter()
        mode.exit()
        val id = ourRuleId()
        nm.setAutomaticZenRuleState(id, Condition(nm.getAutomaticZenRule(id).conditionId, "", Condition.STATE_TRUE))
        assertTrue(dndOn)

        assertFalse(mode.recoverOnLaunch())
        assertFalse(dndOn)
    }

    @Test
    fun permissionIntentOpensThisAppsPageWhereAvailable() {
        val intent = mode.permissionIntent()
        assertNotNull(intent.resolveActivity(context.packageManager))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            assertEquals("package:${context.packageName}", intent.dataString)
        }
    }
}
