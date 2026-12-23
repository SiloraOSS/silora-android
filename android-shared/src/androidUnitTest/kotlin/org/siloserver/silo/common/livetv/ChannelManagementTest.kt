package org.siloserver.silo.common.livetv

import kotlin.test.Test
import kotlin.test.assertEquals

class ChannelManagementTest {
    @Test fun orderKeepsOverlappingIdsDistinctAndAppliesFreshMetadata() {
        val one = LiveChannel(1, "East", playlist = "a", originalName = "US East")
        val two = LiveChannel(1, "East", playlist = "b", originalName = "UK East")
        val extra = LiveChannel(2, "West", playlist = "a")
        val channels = listOf(one, extra, two)
        val saved = listOf(two.key, ChannelKey("a", 555), one.key, two.key)
        assertEquals(listOf(two, one, extra), channels.inGuideOrder(saved))
        assertEquals(listOf(one, extra, two), channels)
    }

    @Test fun guideAssignmentMatchesOriginalOrDisplayedNamesAndProviderGuideIds() {
        val target = LiveChannel(1, "East", originalName = "US East 4K")
        val hd = LiveChannel(2, "East", originalName = "US East HD")
        val regional = LiveChannel(3, "East Region", originalName = "US East Region")
        val lineup = listOf(target, regional, hd)
        val ids = mapOf(1L to "east.4k", 2L to "east.us")
        assertEquals(listOf(hd, regional), epgMatches(1, "East", lineup, ids))
        assertEquals(listOf(hd), epgMatches(1, "us east hd", lineup, ids))
        assertEquals(listOf(hd), epgMatches(1, "HD east.us", lineup, ids))
        val custom = mapOf(1L to "Home", 2L to "My Station")
        assertEquals(listOf(hd), epgMatches(1, "my station", lineup, ids, custom))
        assertEquals(listOf(hd), epgMatches(1, "us east hd", lineup, ids, custom))
        assertEquals(emptyList(), epgMatches(1, "Home", lineup, ids, custom))
        assertEquals(emptyList(), epgMatches(1, "east.4k", lineup, ids))
        assertEquals(listOf(regional, hd), epgMatches(1, "", lineup, ids))
    }
}
