package org.siloserver.silo.common.livetv

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlaylistUpdatePolicyTest {
    @Test fun savedTvSettingsKeepTheirDefaultsAndIndependentIntervals() {
        val defaults = PlaylistUpdatePolicy(24, 24, channelsOnStart = false, guideOnStart = false)
        assertEquals(defaults, PlaylistUpdatePolicy.decode("""{"guide":24,"channels":24}"""))
        assertEquals(defaults, PlaylistUpdatePolicy.decode("""{"channels":-1,"guide":48,"guideDays":-1}"""))
        val policy = PlaylistUpdatePolicy(48, 0, guideOnStart = true, guideDays = 3)
        assertEquals(policy, PlaylistUpdatePolicy.decode(policy.encode()))
        assertFalse(policy.due(PlaylistUpdate.Guide, 0, 86_400_000, startup = false))
        assertTrue(policy.due(PlaylistUpdate.Guide, 0, 86_400_000, startup = true))
        assertFalse(policy.due(PlaylistUpdate.Channels, 0, 86_400_000, startup = true))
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
