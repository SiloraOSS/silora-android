package org.siloserver.silo.tv.startup

import android.app.Application
import android.app.KeyguardManager
import android.content.ComponentName
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Looper
import android.os.PowerManager
import android.os.UserManager
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import java.time.Duration
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSettings
import org.siloserver.silo.tv.data.preferences.LiveTvExperiment
import org.siloserver.silo.tv.data.preferences.TvStartupScreen
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class TvWakeTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val android = shadowOf(app)
    private val power = shadowOf(checkNotNull(app.getSystemService(PowerManager::class.java)))
    private val keyguard = shadowOf(checkNotNull(app.getSystemService(KeyguardManager::class.java)))
    private val user = shadowOf(checkNotNull(app.getSystemService(UserManager::class.java)))
    private val service = ComponentName(app, TvWakeService::class.java)
    private val boot = TvLaunchTrigger.Boot
    private val wake = TvLaunchTrigger.Wake
    private val startup = TvStartup()
    private var automation = TvAutoLaunch(app)

    @Before fun armWake() {
        Settings.Global.putInt(app.contentResolver, Settings.Global.BOOT_COUNT, 10)
        ShadowSettings.setCanDrawOverlays(true)
        power.turnScreenOn(true)
        user.setUserUnlocked(true)
        keyguard.setIsDeviceLocked(false)
        assertTrue(automation.setEnabled(wake, true))
        assertEquals(service, android.nextStartedService?.component)
        automation.onWakeListenerReady()
    }

    private fun receiverState() =
        app.packageManager.getComponentEnabledSetting(ComponentName(app, TvBootReceiver::class.java))

    private fun signal(interactive: Boolean) {
        power.turnScreenOn(interactive)
        automation.onPowerChanged(interactive)
    }

    private fun finishGracePeriod() {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
    }

    @Test fun eachStartupScreenSurvivesEveryBootAndWakeCombination() {
        val prefs = app.getSharedPreferences("startup_screens", 0)
        val live = LiveTvExperiment(prefs)
        live.setEnabled(true)
        var bootCount = 10
        for (screen in TvStartupScreen.entries) {
            live.setStartupScreen(screen)
            for (bootOn in listOf(false, true)) for (wakeOn in listOf(false, true)) {
                val case = "$screen boot=$bootOn wake=$wakeOn"
                assertTrue(automation.setEnabled(boot, bootOn), case)
                assertTrue(automation.setEnabled(wake, wakeOn), case)
                // Drain a service start caused by the switch itself before simulating a reboot.
                android.nextStartedService
                Settings.Global.putInt(app.contentResolver, Settings.Global.BOOT_COUNT, ++bootCount)
                automation = TvAutoLaunch(app) { 10_000L }
                repeat(2) { automation.onBootCompleted() }
                assertEquals(if (wakeOn) service else null, android.nextStartedService?.component, case)
                assertNull(android.nextStartedService, case)
                if (wakeOn) automation.onWakeListenerReady()

                fun checkEntry(trigger: TvLaunchTrigger, expected: Boolean) {
                    val intent = android.nextStartedActivity
                    assertEquals(expected, intent != null, case)
                    if (intent != null) {
                        startup.receive(intent, cold = trigger == boot, automation)
                        val request = assertNotNull(startup.pending, case)
                        assertEquals(trigger, request.trigger, case)
                        assertTrue(startup.consume(request, automation), case)
                        assertFalse(startup.consume(request, automation), case)
                    }
                    assertNull(android.nextStartedActivity, case)
                    assertEquals(screen, LiveTvExperiment(prefs).startupScreen.value, case)
                }

                checkEntry(boot, bootOn)
                signal(false)
                repeat(2) { signal(true) }
                finishGracePeriod()
                checkEntry(wake, wakeOn)
            }
        }
    }

    @Test fun anotherSleepDuringResumeGraceSuppressesTheFirstWake() {
        signal(false)
        signal(true)
        signal(false)
        finishGracePeriod()
        assertNull(android.nextStartedActivity)
        signal(true)
        finishGracePeriod()
        startup.receive(assertNotNull(android.nextStartedActivity), false, automation)
        assertEquals(wake, startup.pending?.trigger)
        assertNull(android.nextStartedActivity)
    }

    @Test fun wakeAloneRearmsAtBootWithoutOpeningEvenAfterBootIsToggled() {
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_ENABLED, receiverState())
        assertTrue(automation.setEnabled(boot, true))
        assertTrue(automation.setEnabled(boot, false))
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_ENABLED, receiverState())
        assertNull(android.nextStoppedService)
        assertNull(android.nextStartedService)

        Settings.Global.putInt(app.contentResolver, Settings.Global.BOOT_COUNT, 11)
        automation = TvAutoLaunch(app) { 10_000L }
        automation.onBootCompleted()
        automation.onBootCompleted()
        assertEquals(service, android.nextStartedService?.component)
        assertNull(android.nextStartedService)
        signal(true)
        finishGracePeriod()
        assertNull(android.nextStartedActivity)
        assertTrue(automation.setEnabled(wake, false))
        assertEquals(service, android.nextStoppedService?.component)
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, receiverState())
    }

    @Test fun staleSignalsAndOrdinaryResumeDoNotInventSleepOrWake() {
        automation.onPowerChanged(false) // Stale screen-off while still interactive.
        assertFalse(automation.awaitingWakeDestination)
        signal(true)
        automation.onResume(startup)
        automation.onPause(startup)
        automation.onResume(startup)
        assertNull(startup.pending)
        signal(false)
        automation.onPowerChanged(true) // Stale screen-on while asleep.
        finishGracePeriod()
        assertTrue(automation.awaitingWakeDestination)
        assertNull(startup.pending)
        assertNull(android.nextStartedActivity)
    }

    @Test fun resumedActivityOwnsWakeBeforeTheBackgroundLaunchAndOnlyOnce() {
        automation.onResume(startup)
        automation.onPause(startup)
        signal(false)
        signal(true)
        assertNull(startup.pending)
        assertNull(android.nextStartedActivity)
        automation.onResume(startup)
        val request = assertNotNull(startup.pending)
        assertEquals(wake, request.trigger)
        assertTrue(automation.awaitingWakeDestination)
        signal(true)
        finishGracePeriod()
        assertSame(request, startup.pending)
        assertTrue(startup.consume(request, automation))
        assertFalse(automation.awaitingWakeDestination)
        assertNull(android.nextStartedActivity)
    }

    @Test fun backgroundWakeWaitsForUnlockAndIssuesOneTicketPerSleep() {
        signal(false)
        user.setUserUnlocked(false)
        signal(true)
        finishGracePeriod()
        assertNull(android.nextStartedActivity)
        user.setUserUnlocked(true)
        keyguard.setIsDeviceLocked(true)
        signal(true)
        finishGracePeriod()
        assertNull(android.nextStartedActivity)
        keyguard.setIsDeviceLocked(false)
        signal(true)
        signal(true)
        finishGracePeriod()
        val ticket = assertNotNull(android.nextStartedActivity)
        assertEquals(wake, automation.receive(ticket))
        assertNull(automation.receive(ticket))
        signal(true)
        finishGracePeriod()
        assertNull(android.nextStartedActivity)

        signal(false)
        signal(true)
        finishGracePeriod()
        val next = assertNotNull(android.nextStartedActivity)
        power.turnScreenOn(false)
        assertNull(automation.receive(next))
    }

    @Test fun userInputCancelsBothDelayedWakeAndAnIntentAlreadyInFlight() {
        signal(false)
        signal(true)
        automation.cancelTicket()
        automation.onResume(startup)
        finishGracePeriod()
        assertNull(startup.pending)
        assertNull(android.nextStartedActivity)

        automation.onPause(startup)
        signal(false)
        signal(true)
        finishGracePeriod()
        val ticket = assertNotNull(android.nextStartedActivity)
        automation.cancelTicket()
        startup.receive(ticket, false, automation)
        assertNull(startup.pending)
    }

    @Test fun accessLostDuringGraceStopsTheServiceAndDisarmsBothOptions() {
        assertTrue(automation.setEnabled(boot, true))
        signal(false)
        signal(true)
        ShadowSettings.setCanDrawOverlays(false)
        finishGracePeriod()
        assertNull(android.nextStartedActivity)
        assertEquals(service, android.nextStoppedService?.component)
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, receiverState())
        assertEquals(LaunchStatus.AccessLost, automation.status(wake))
        assertEquals(LaunchStatus.AccessLost, automation.status(boot))
        ShadowSettings.setCanDrawOverlays(true)
        automation.onResume(startup)
        assertNull(android.nextStartedService)
        assertNull(startup.pending)
    }

    @Test fun failedRearmAtBootStillAllowsBootLaunchAndRequiresExplicitWakeRetry() {
        assertTrue(automation.setEnabled(boot, true))
        Settings.Global.putInt(app.contentResolver, Settings.Global.BOOT_COUNT, 11)
        val restricted = object : ContextWrapper(app) {
            override fun startForegroundService(service: Intent): ComponentName? =
                throw IllegalStateException("Foreground service start blocked")
        }
        automation = TvAutoLaunch(restricted) { 10_000L }
        automation.onBootCompleted()
        assertEquals(LaunchStatus.ServiceUnavailable, automation.status(wake))
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_ENABLED, receiverState())
        assertEquals(boot, automation.receive(assertNotNull(android.nextStartedActivity)))
        automation = TvAutoLaunch(app)
        automation.onResume(startup)
        assertNull(android.nextStartedService)
        assertTrue(automation.setEnabled(wake, true))
        assertEquals(service, android.nextStartedService?.component)
        assertEquals(LaunchStatus.On, automation.status(wake))
    }

    @Test fun listenerDeathAndProcessRecreationForgetSleepAndRearmOnceOnResume() {
        signal(false)
        signal(true)
        automation.onWakeListenerStopped()
        finishGracePeriod()
        assertNull(android.nextStartedActivity)
        automation = TvAutoLaunch(app)
        automation.onResume(startup)
        automation.onPause(startup)
        automation.onResume(startup)
        assertEquals(service, android.nextStartedService?.component)
        assertNull(android.nextStartedService)
        signal(true)
        assertNull(startup.pending)
        signal(false)
        signal(true)
        assertEquals(wake, startup.pending?.trigger)
        assertNull(android.nextStartedActivity)
    }
}
