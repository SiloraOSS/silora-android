package org.siloserver.silo.tv.startup

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSettings
import org.siloserver.silo.tv.MainTvActivity
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class TvStartupTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private var time = 1L
    private val automation = TvAutoLaunch(app) { time }
    private val startup = TvStartup()
    private val boot = TvLaunchTrigger.Boot
    private val wake = TvLaunchTrigger.Wake
    private val manual = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)

    @Before fun booted() {
        Settings.Global.putInt(app.contentResolver, Settings.Global.BOOT_COUNT, 10)
    }

    @Test fun bootOptInArmsOnlyFutureBootsAndDuplicateDeliveryCannotRetune() {
        ShadowSettings.setCanDrawOverlays(true)
        val component = ComponentName(app, TvBootReceiver::class.java)
        fun componentState() = app.packageManager.getComponentEnabledSetting(component)
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, componentState())
        automation.onBootCompleted()
        assertTrue(automation.setEnabled(boot, true))
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_ENABLED, componentState())
        automation.onBootCompleted()
        assertNull(shadowOf(app).nextStartedActivity)

        Settings.Global.putInt(app.contentResolver, Settings.Global.BOOT_COUNT, 11)
        automation.onBootCompleted()
        val intent = assertNotNull(shadowOf(app).nextStartedActivity)
        startup.receive(intent, true, automation)
        assertTrue(startup.consume(assertNotNull(startup.pending), automation))
        automation.onBootCompleted()
        TvAutoLaunch(app) { 30_000L }.onBootCompleted()
        assertNull(shadowOf(app).nextStartedActivity)
        assertTrue(automation.setEnabled(boot, false))
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, componentState())
        Settings.Global.putInt(app.contentResolver, Settings.Global.BOOT_COUNT, 12)
        automation.onBootCompleted()
        assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test fun manualEntryLateDeliveryAndLostAccessNeverStealFocus() {
        ShadowSettings.setCanDrawOverlays(true)
        assertTrue(automation.setEnabled(boot, true))
        Settings.Global.putInt(app.contentResolver, Settings.Global.BOOT_COUNT, 11)
        automation.onActivityCreated()
        automation.onBootCompleted()
        Settings.Global.putInt(app.contentResolver, Settings.Global.BOOT_COUNT, 12)
        time = 121_000L
        automation.onBootCompleted()
        Settings.Global.putInt(app.contentResolver, Settings.Global.BOOT_COUNT, 13)
        time = 35_000L
        ShadowSettings.setCanDrawOverlays(false)
        automation.onBootCompleted()
        assertEquals(LaunchStatus.AccessLost, automation.status(boot))
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
            app.packageManager.getComponentEnabledSetting(ComponentName(app, TvBootReceiver::class.java)))
        assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test fun bootReceiverIgnoresOtherSignalsAndMissingBootCountFailsClosed() {
        val receiver = TvBootReceiver()
        for (action in listOf(Intent.ACTION_LOCKED_BOOT_COMPLETED, Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_SCREEN_ON, Intent.ACTION_MY_PACKAGE_REPLACED, Intent.ACTION_USER_PRESENT)) {
            receiver.onReceive(app, Intent(action))
        }
        ShadowSettings.setCanDrawOverlays(true)
        Settings.Global.putInt(app.contentResolver, Settings.Global.BOOT_COUNT, -1)
        assertFalse(automation.setEnabled(boot, true))
        assertFalse(automation.enabled(boot))
        assertNull(shadowOf(app).nextStartedActivity)
    }

    private fun issue(trigger: TvLaunchTrigger): Intent {
        automation.request(trigger)
        return assertNotNull(shadowOf(app).nextStartedActivity)
    }

    @Test fun manualStartIsOnceAndWarmLauncherAndRecentsDoNotReplayIt() {
        startup.receive(manual, true, automation)
        val request = assertNotNull(startup.pending)
        assertNull(request.trigger)
        startup.receive(manual, false, automation)
        assertSame(request, startup.pending)
        assertTrue(startup.consume(request, automation))
        assertFalse(startup.consume(request, automation))
        startup.receive(manual, false, automation)
        startup.receive(Intent(manual).addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY), true, automation)
        assertNull(startup.pending)
    }

    @Test fun explicitDestinationsAndDismissalWinOverLatePlaylistReads() {
        for (url in listOf("silo://item/movie", "silo://device", "content://example/restore.silora")) {
            startup.receive(manual, true, automation)
            val pending = assertNotNull(startup.pending)
            startup.receive(Intent(Intent.ACTION_VIEW, Uri.parse(url)), false, automation)
            assertFalse(startup.consume(pending, automation))
            startup.receive(Intent(Intent.ACTION_VIEW, Uri.parse(url)), true, automation)
            assertNull(startup.pending)
        }
        startup.receive(manual, true, automation)
        val pending = assertNotNull(startup.pending)
        startup.cancel()
        assertFalse(startup.consume(pending, automation))
    }

    @Test fun linksSupersedeBothTypesOfAutomaticEntryWhileWaitingForProfileSelection() {
        ShadowSettings.setCanDrawOverlays(true)
        for (trigger in TvLaunchTrigger.entries) {
            assertTrue(automation.setEnabled(trigger, true))
            val intent = issue(trigger)
            startup.receive(intent, true, automation)
            val pending = assertNotNull(startup.pending)
            assertEquals(trigger, pending.trigger)
            startup.receive(Intent(Intent.ACTION_VIEW, Uri.parse("silo://item/movie")), false, automation)
            assertFalse(startup.consume(pending, automation))
            startup.receive(intent, false, automation)
            assertNull(startup.pending)
        }
    }

    @Test fun optInsAreIndependentAndAccessByItselfNeverLaunches() {
        ShadowSettings.setCanDrawOverlays(true)
        for (trigger in TvLaunchTrigger.entries) {
            assertEquals(LaunchStatus.Off, automation.status(trigger))
            automation.request(trigger)
        }
        assertNull(shadowOf(app).nextStartedActivity)
        automation.setEnabled(boot, true)
        assertTrue(TvAutoLaunch(app).enabled(boot))
        assertFalse(TvAutoLaunch(app).enabled(wake))
        automation.setEnabled(wake, true)
        automation.setEnabled(boot, false)
        assertFalse(automation.enabled(boot))
        assertTrue(automation.enabled(wake))
        automation.setEnabled(wake, false)
        automation.request(wake)
        assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test fun acceptsOnlyLocalOneShotTicketsOnColdOrWarmEntry() {
        ShadowSettings.setCanDrawOverlays(true)
        for (trigger in TvLaunchTrigger.entries) {
            automation.setEnabled(trigger, true)
            val intent = issue(trigger)
            automation.request(trigger)
            assertNull(shadowOf(app).nextStartedActivity)
            assertEquals(MainTvActivity::class.java.name, intent.component?.className)
            assertEquals(LaunchStatus.Unconfirmed, automation.status(trigger))
            startup.receive(Intent(intent).putExtra("ticket", "external"), false, automation)
            assertNull(startup.pending)
            startup.receive(intent, trigger == boot, automation)
            assertEquals(LaunchStatus.On, automation.status(trigger))
            val request = assertNotNull(startup.pending)
            assertEquals(trigger, request.trigger)
            assertTrue(startup.consume(request, automation))
            startup.receive(intent, false, automation)
            assertNull(startup.pending)
        }
    }

    @Test fun staleTicketsReplacedRequestsAndOptOutCannotResumePlayback() {
        ShadowSettings.setCanDrawOverlays(true)
        automation.setEnabled(wake, true)
        val early = issue(wake)
        time += 20_000
        startup.receive(early, false, automation)
        assertNull(startup.pending)
        val late = issue(wake)
        automation.cancelTicket()
        startup.receive(late, false, automation)
        assertNull(startup.pending)
        startup.receive(manual, true, automation)
        val old = assertNotNull(startup.pending)
        startup.receive(issue(wake), false, automation)
        assertFalse(startup.consume(old, automation))
        val current = assertNotNull(startup.pending)
        automation.setEnabled(wake, false)
        assertFalse(startup.consume(current, automation))
    }

    @Test fun revokedAccessBlocksBothDeliveryAndDelayedConsumptionWithoutPrompting() {
        assertEquals(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, automation.permissionIntent().action)
        assertNull(automation.permissionIntent().data)
        ShadowSettings.setCanDrawOverlays(false)
        assertFalse(automation.setEnabled(boot, true))
        ShadowSettings.setCanDrawOverlays(true)
        automation.setEnabled(boot, true)
        automation.setEnabled(wake, true)
        val first = issue(boot)
        ShadowSettings.setCanDrawOverlays(false)
        startup.receive(first, true, automation)
        assertNull(startup.pending)
        assertEquals(LaunchStatus.AccessLost, automation.status(boot))
        ShadowSettings.setCanDrawOverlays(true)
        automation.setEnabled(boot, true)
        assertFalse(automation.enabled(wake))
        startup.receive(issue(boot), false, automation)
        val request = assertNotNull(startup.pending)
        ShadowSettings.setCanDrawOverlays(false)
        assertFalse(startup.consume(request, automation))
        assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test @Config(sdk = [28]) fun earlierAndroidNeedsNoSpecialAccess() {
        ShadowSettings.setCanDrawOverlays(false)
        assertTrue(automation.setEnabled(boot, true))
        startup.receive(issue(boot), true, automation)
        assertEquals(boot, startup.pending?.trigger)
    }
}
