package org.siloserver.silo.common.livetv

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlaylistUpdatePolicyTest {
    @Test fun savedTvSettingsKeepTheirDefaultsAndIndependentIntervals() {
        val defaults = PlaylistUpdatePolicy(24, 24, channelsOnStart = false, guideOnStart = false)
        assertEquals(defaults, PlaylistUpdatePolicy.decode("""{"guide":24,"channels":24}"""))
        assertEquals(defaults, PlaylistUpdatePolicy.decode("""{"channels":-1,"guide":48,"guideDays":-1,"pastDays":-1}"""))
        val policy = PlaylistUpdatePolicy(48, 0, guideOnStart = true, guideDays = 3, pastDays = 7)
        assertEquals(policy, PlaylistUpdatePolicy.decode(policy.encode()))
        assertFalse(policy.due(PlaylistUpdate.Guide, 0, 86_400_000, startup = false))
        assertTrue(policy.due(PlaylistUpdate.Guide, 0, 86_400_000, startup = true))
        assertFalse(policy.due(PlaylistUpdate.Channels, 0, 86_400_000, startup = true))
    }

    @Test fun historyUsesWholeShowsAndKeepsAiringProgramsRegardlessOfTheirStart() {
        val now = 1_800_000_000L
        val cutoff = now - 86_400L
        val programs = listOf(
            GuideProgram(cutoff - 60, cutoff, "Expired", ""),
            GuideProgram(cutoff, cutoff + 60, "Boundary", ""),
            GuideProgram(cutoff - 60, now + 60, "Still airing", ""),
            GuideProgram(now + 200_000, now + 201_000, "Later", ""),
        )
        assertEquals(programs, PlaylistUpdatePolicy().range.window(now).filter(programs))
        val policy = PlaylistUpdatePolicy(pastDays = 1)
        assertEquals(programs.drop(1), policy.range.window(now).filter(programs))
        assertEquals(programs.subList(1, 3), policy.copy(guideDays = 1).range.window(now).filter(programs))
    }

    @Test fun bothTimersOfferSixteenHoursAndRecoverFromAClockChange() {
        val policy = PlaylistUpdatePolicy(16, 16)
        val last = 1_800_000_000_000L
        for (kind in PlaylistUpdate.entries) {
            assertFalse(policy.due(kind, last, last + 16 * 3_600_000L - 1, false))
            assertTrue(policy.due(kind, last, last + 16 * 3_600_000L, false))
            assertTrue(policy.due(kind, last, last - 1, false))
        }
    }
}
