package org.siloserver.silo.updates

import androidx.media3.common.Player
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.util.TimeZone
import java.util.concurrent.TimeUnit

class UpdatePolicyTest {
    private val pacific = TimeZone.getTimeZone("America/Los_Angeles")

    @Test
    fun newSettingsDefaultToTwelveHoursAndSavedIntervalsKeepTheirMeaning() {
        assertEquals(UpdateCheckInterval.EVERY_12_HOURS, UpdateSettings().interval)
        assertEquals(UpdateCheckInterval.EVERY_24_HOURS, UpdateCheckInterval.fromSavedHours(24))
        assertEquals(UpdateCheckInterval.OFF, UpdateCheckInterval.fromSavedHours(0))
    }

    @Test
    fun offAndLaunchOnlyKeepDistinctCheckPoliciesWithoutEnablingBackgroundWork() {
        val now = TimeUnit.HOURS.toMillis(24)
        val off = UpdateCheckInterval.fromSavedHours(0)
        val launchOnly = UpdateCheckInterval.fromSavedHours(0, checkOnLaunch = true)

        assertEquals(UpdateCheckInterval.OFF, off)
        assertEquals(UpdateCheckInterval.ON_LAUNCH, launchOnly)
        assertFalse(off.enabled)
        assertFalse(off.shouldCheckOnLaunch(lastCheck = 0, lastAttempt = 0, now = now))
        assertFalse(launchOnly.enabled)
        assertTrue(launchOnly.shouldCheckOnLaunch(lastCheck = 0, lastAttempt = 0, now = now))
        assertFalse(UpdateSettings(interval = launchOnly, automatic = true).normalized().automatic)
        assertEquals(UpdateCheckInterval.EVERY_12_HOURS, UpdateCheckInterval.fromSavedHours(12, checkOnLaunch = true))
        val scheduled = UpdateCheckInterval.EVERY_12_HOURS
        val lastCheck = now - TimeUnit.HOURS.toMillis(12)
        val lastAttempt = now - TimeUnit.MINUTES.toMillis(10)
        assertFalse(scheduled.shouldCheckOnLaunch(lastCheck + 1, lastAttempt, now))
        assertTrue(scheduled.shouldCheckOnLaunch(lastCheck, lastAttempt, now))
    }

    @Test
    fun offKeepsCachedAndManuallyCheckedUpdatesInSettingsWithoutPrompting() {
        val cached = SiloraRelease("cached", "2", 5L, "unused", 1L, "unused")
        val off = UpdateSettings(interval = UpdateCheckInterval.fromSavedHours(0))
        val restored = UpdateState(settings = off, currentVersion = "1", release = cached)
        assertEquals(cached, restored.release)
        assertNull(restored.releaseForPrompt)

        val newer = cached.copy(tag = "newer", versionName = "3", versionCode = 7L)
        for (result in listOf(cached, newer)) {
            val checked = restored.copy(release = result, status = UpdateStatus.AVAILABLE)
            assertEquals(result, checked.release)
            assertNull(checked.releaseForPrompt)
        }
    }

    @Test
    fun switchingOffHidesAnOfferAndReenablingChecksRestoresIt() {
        val release = SiloraRelease("fixture", "2", 5L, "unused", 1L, "unused")
        val available = UpdateState(UpdateSettings(), "1", release, status = UpdateStatus.AVAILABLE)
        assertEquals(release, available.releaseForPrompt)
        val off = available.copy(settings = available.settings.copy(interval = UpdateCheckInterval.OFF))
        assertNull(off.releaseForPrompt)

        for (interval in UpdateCheckInterval.entries - UpdateCheckInterval.OFF) {
            val enabled = off.copy(settings = off.settings.copy(interval = interval))
            assertEquals(release, enabled.releaseForPrompt)
            assertNull(enabled.copy(status = UpdateStatus.NEEDS_STORAGE).releaseForPrompt)
        }
    }

    @Test
    fun failedCheckSuppressesLaunchOnlyModeForOneHour() {
        val now = TimeUnit.HOURS.toMillis(24)
        val hourAgo = now - TimeUnit.HOURS.toMillis(1)
        val launchOnly = UpdateCheckInterval.ON_LAUNCH
        assertFalse(launchOnly.shouldCheckOnLaunch(lastCheck = 0, lastAttempt = hourAgo + 1, now = now))
        assertTrue(launchOnly.shouldCheckOnLaunch(lastCheck = 0, lastAttempt = hourAgo, now = now))
        assertTrue(launchOnly.shouldCheckOnLaunch(lastCheck = 0, lastAttempt = now + 1, now = now))
    }

    @Test
    fun automaticInstallNotificationsDefaultOffAndKeepTheirOptInWhenTheScheduleIsDisabled() {
        assertFalse(UpdateSettings().notifyOnAutomaticInstall)
        val settings = UpdateSettings(
            interval = UpdateCheckInterval.OFF,
            automatic = true,
            notifyOnAutomaticInstall = true,
        )
        assertTrue(settings.normalized().notifyOnAutomaticInstall)
    }

    @Test
    fun turningOffBackgroundChecksClearsAutomaticInstallation() {
        val enabled = UpdateSettings(
            interval = UpdateCheckInterval.CUSTOM,
            automatic = true,
            method = InstallMethod.SHIZUKU,
            checkHour = 7,
        )
        assertEquals(enabled, enabled.normalized())

        val disabled = enabled.copy(interval = UpdateCheckInterval.OFF).normalized()
        assertEquals(enabled.copy(interval = UpdateCheckInterval.OFF, automatic = false), disabled)
        assertEquals(enabled.copy(automatic = false), disabled.copy(interval = enabled.interval).normalized())
    }

    @Test
    fun dailyCheckReturnsToTheChosenLocalHourAfterALateRun() {
        val beforeCheck = Instant.parse("2026-01-10T10:30:00Z").toEpochMilli()
        val lateCheck = Instant.parse("2026-01-10T13:45:00Z").toEpochMilli()

        assertEquals(Instant.parse("2026-01-10T11:00:00Z").toEpochMilli(), nextDailyCheck(3, beforeCheck, pacific))
        assertEquals(Instant.parse("2026-01-11T11:00:00Z").toEpochMilli(), nextDailyCheck(3, lateCheck, pacific))
    }

    @Test
    fun dailyCheckKeepsTheChosenHourAcrossDaylightSavingChanges() {
        val beforeMissingHour = Instant.parse("2026-03-08T09:00:00Z").toEpochMilli()
        val afterMissingHour = Instant.parse("2026-03-08T10:30:00Z").toEpochMilli()
        val afterFirstOccurrence = Instant.parse("2026-11-01T08:30:00Z").toEpochMilli()

        assertEquals(Instant.parse("2026-03-08T10:00:00Z").toEpochMilli(), nextDailyCheck(2, beforeMissingHour, pacific))
        assertEquals(Instant.parse("2026-03-09T09:00:00Z").toEpochMilli(), nextDailyCheck(2, afterMissingHour, pacific))
        assertEquals(Instant.parse("2026-11-01T09:00:00Z").toEpochMilli(), nextDailyCheck(1, afterFirstOccurrence, pacific))
    }

    @Test
    fun dismissingAnOfferHidesOnlyThatBuildUntilIntervalOrLaunch() {
        val policy = UpdateOfferPolicy()
        val now = 100L
        val snooze = TimeUnit.HOURS.toMillis(3)
        policy.dismiss(5L, now)

        assertFalse(policy.visible(5L, 3, now + snooze - 1))
        assertTrue(policy.visible(7L, 3, now))
        assertTrue(policy.visible(5L, 3, now + snooze))
        assertFalse(policy.visible(5L, 0, now + snooze))

        policy.launch()
        assertTrue(policy.visible(5L, 0, now))
    }

    @Test
    fun playbackGuardIncludesBufferingAndIgnoresAPausedQueueWithoutAnOwner() {
        assertEquals(SiloraPlaybackStatus.PLAYING, SiloraMediaSession.status(Player.STATE_READY, true))
        assertEquals(SiloraPlaybackStatus.PLAYING, SiloraMediaSession.status(Player.STATE_BUFFERING, true))
        assertEquals(SiloraPlaybackStatus.IDLE, SiloraMediaSession.status(Player.STATE_READY, false))
        assertEquals(SiloraPlaybackStatus.IDLE, SiloraMediaSession.status(Player.STATE_ENDED, false))
    }

    @Test
    fun pendingUpdateFollowsPlaybackAcrossAnAutomaticEpisodeHandoff() = runBlocking<Unit> {
        val offer = UpdatePrompt.UPDATE_AVAILABLE
        val settings = UpdateSettings(automatic = true)
        var shown: UpdatePrompt? = null
        var ownerState = Player.STATE_IDLE
        suspend fun checkPlayback(state: Int, playWhenReady: Boolean, expectOffer: Boolean) {
            ownerState = state
            val playback = SiloraMediaSession.status(state, playWhenReady)
            shown = offer.forPlayback(shown, playback)
            assertEquals(if (expectOffer) offer else null, shown)
            for (method in InstallMethod.entries) {
                val block = SiloraPlaybackReader { playback }.automaticInstallBlock(
                    method, { settings.copy(method = method) }, { true }, { false },
                )
                assertEquals(if (expectOffer) null else UpdateStatus.WAITING_FOR_PLAYBACK, block)
            }
        }

        var countdown = true
        var changingEpisode = false
        checkPlayback(Player.STATE_IDLE, false, true)
        UpdatePlayback.track {
            changingEpisode || ownerState == Player.STATE_READY || ownerState == Player.STATE_BUFFERING ||
                (ownerState == Player.STATE_ENDED && countdown)
        }.use {
            checkPlayback(Player.STATE_READY, true, false)
            checkPlayback(Player.STATE_READY, false, false) // Deliberate pause during the credits.
            checkPlayback(Player.STATE_READY, true, false)
            checkPlayback(Player.STATE_ENDED, false, false) // Up Next counts down.
            countdown = false
            changingEpisode = true
            checkPlayback(Player.STATE_IDLE, false, false) // Waiting for the new item.
            changingEpisode = false
            checkPlayback(Player.STATE_BUFFERING, true, false)
            checkPlayback(Player.STATE_READY, true, false)
            checkPlayback(Player.STATE_READY, false, false)
            checkPlayback(Player.STATE_ENDED, false, true) // No automatic successor.
            changingEpisode = true
        }
        checkPlayback(Player.STATE_IDLE, false, true) // Leaving the player releases its handoff.
    }

    @Test
    fun automaticInstallsWaitByDefaultAndKeepTheOptOutWhenAutomaticInstallsAreDisabled() {
        assertTrue(UpdateSettings().waitUntilPlaybackStops)
        val optedOut = UpdateSettings(automatic = true, waitUntilPlaybackStops = false)

        assertFalse(optedOut.copy(automatic = false).waitUntilPlaybackStops)
        assertFalse(optedOut.copy(interval = UpdateCheckInterval.OFF).normalized().waitUntilPlaybackStops)
    }

    @Test
    fun bothAutomaticInstallersHonorPlaybackProtection() = runBlocking<Unit> {
        for (method in InstallMethod.entries) {
            val settings = UpdateSettings(automatic = true, method = method)
            for (status in SiloraPlaybackStatus.entries) {
                val playback = SiloraPlaybackReader { status }
                val expected = if (status == SiloraPlaybackStatus.IDLE) null else UpdateStatus.WAITING_FOR_PLAYBACK
                assertEquals(expected, playback.automaticInstallBlock(method, { settings }, { true }, isSnoozed = { false }))
            }

            val optedOut = settings.copy(waitUntilPlaybackStops = false)
            val playback = SiloraPlaybackReader { error("Playback should not be read after opting out") }
            assertNull(playback.automaticInstallBlock(method, { optedOut }, { true }, isSnoozed = { false }))
        }
    }

    @Test
    fun playbackOptOutStillRequiresAutomaticInstallationAndStandardPermission() = runBlocking<Unit> {
        val settings = UpdateSettings(automatic = true, waitUntilPlaybackStops = false)
        val playback = SiloraPlaybackReader { error("Playback should not be read after opting out") }

        assertEquals(
            UpdateStatus.NEEDS_INSTALL_PERMISSION,
            playback.automaticInstallBlock(InstallMethod.STANDARD, { settings }, { false }, isSnoozed = { false }),
        )
        assertEquals(
            UpdateStatus.AVAILABLE,
            playback.automaticInstallBlock(InstallMethod.STANDARD, { settings.copy(automatic = false) }, { true }, isSnoozed = { false }),
        )
        assertEquals(
            UpdateStatus.AVAILABLE,
            playback.automaticInstallBlock(InstallMethod.SHIZUKU, { settings }, { true }, isSnoozed = { false }),
        )
    }

    @Test
    fun turningOffPlaybackProtectionWhileCheckingTheSessionLiftsTheBlock() = runBlocking<Unit> {
        var settings = UpdateSettings(automatic = true)
        val playback = SiloraPlaybackReader {
            settings = settings.copy(waitUntilPlaybackStops = false)
            SiloraPlaybackStatus.PLAYING
        }

        assertNull(playback.automaticInstallBlock(InstallMethod.STANDARD, { settings }, { true }, isSnoozed = { false }))
    }

    @Test
    fun laterBlocksBothAutomaticInstallersEvenWhenChosenDuringPlaybackCheck() = runBlocking<Unit> {
        for (method in InstallMethod.entries) {
            var snoozed = false
            val settings = UpdateSettings(automatic = true, method = method)
            val playback = SiloraPlaybackReader {
                snoozed = true
                SiloraPlaybackStatus.IDLE
            }

            assertEquals(
                UpdateStatus.AVAILABLE,
                playback.automaticInstallBlock(method, { settings }, { true }, isSnoozed = { snoozed }),
            )
        }
    }

    @Test
    fun disablingPlaybackProtectionStillHonorsLater() = runBlocking<Unit> {
        val settings = UpdateSettings(automatic = true, waitUntilPlaybackStops = false)
        val playback = SiloraPlaybackReader { error("Playback should not be read after opting out") }

        assertEquals(
            UpdateStatus.AVAILABLE,
            playback.automaticInstallBlock(InstallMethod.STANDARD, { settings }, { true }, isSnoozed = { true }),
        )
    }

    @Test
    fun phoneAndTvUseDifferentVersionCodesForTheSameBuild() {
        assertEquals(400L, SiloraReleaseSource.versionFor(200, isTv = false))
        assertEquals(401L, SiloraReleaseSource.versionFor(200, isTv = true))
    }
}
