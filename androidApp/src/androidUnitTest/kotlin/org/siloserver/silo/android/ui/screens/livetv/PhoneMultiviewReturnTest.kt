package org.siloserver.silo.android.ui.screens.livetv

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.siloserver.silo.common.livetv.ChannelGroupLayout
import org.siloserver.silo.common.livetv.GuideBrowsePosition
import org.siloserver.silo.common.livetv.GuideBrowseState
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.livetv.LiveGroup
import org.siloserver.silo.common.livetv.LivePlaylist
import org.siloserver.silo.common.livetv.ProviderLogin

class PhoneMultiviewReturnTest {
    private val first = LiveChannel(1, "A", playlist = "a")
    private val sameId = LiveChannel(1, "B", playlist = "b")
    private val last = LiveChannel(10, "C", playlist = "a")

    @Test
    fun aSportsSelectionKeepsItsOriginOnlyUntilTheNextOrdinaryTune() {
        val browse = PhoneBrowse(GuideBrowseState())
        val sport = sameId.copy(name = "North vs South 3-1")
        browse.watch(sport, fromSports = true)
        assertEquals(true, browse.selection?.fromSports)
        assertEquals(sport, browse.selection?.channel)
        browse.promote(first)
        assertEquals(false, browse.selection?.fromSports)
        browse.promote(sport, fromSports = true)
        assertEquals(true, browse.selection?.fromSports)
        assertEquals(sport, browse.selection?.channel)
        browse.back()
        browse.watch(sport)
        assertEquals(false, browse.selection?.fromSports)
    }

    @Test
    fun combinedGroupRetainsCustomOrderAndMarksThePromotedChannelByPlaylistAndId() {
        val browse = PhoneBrowse(GuideBrowseState())
        val rows = listOf(last, sameId, first)
        browse.open(FavoriteChannels)
        browse.watch(first, group = rows)
        browse.promote(sameId)
        assertEquals(rows, browse.selection?.group)
        assertEquals(sameId, browse.selection?.channel)
        browse.back()
        assertTrue(browse.browsing)
        assertNull(browse.playlist)
        assertEquals(FavoriteChannels, browse.position.group)
        assertEquals(1, browse.position.channelIndex)
        assertEquals(sameId.key, browse.returnTo)
        browse.returned()
        assertNull(browse.returnTo)
    }

    @Test
    fun aDifferentPlaylistFallsBackToItsOwnAllChannelsAndLeavesTheOldBookmarkAlone() {
        val before = GuideBrowsePosition("a:news", channelIndex = 7, channelOffset = 12)
        val browse = PhoneBrowse(GuideBrowseState(selected = "a").at(before))
        browse.open("a:news")
        browse.watch(first, group = listOf(last, first))
        browse.promote(sameId)
        browse.back()
        assertEquals("b", browse.playlist)
        assertEquals(AllChannels, browse.position.group)
        assertEquals(0, browse.position.channelOffset)
        assertEquals(before, browse.state.positions["a"])
        assertEquals(sameId.key, browse.returnTo)
    }

    @Test
    fun promotionSkipsHiddenAllChannelsAndNeverOpensAHiddenProviderGroup() {
        val playlist = LivePlaylist(ProviderLogin("https://example.invalid", "viewer", "test"), "West")
        val west = first.copy(playlist = playlist.key, groupId = "7")
        val row = PhonePlaylistGroup(playlist, LiveGroup("7", "News"), listOf(west))
        fun promote(vararg hidden: String): PhoneBrowse {
            val groups = PhoneChannelGroups(mapOf(playlist.key to listOf(row)),
                mapOf(playlist.key to ChannelGroupLayout(hidden.toSet())))
            val browse = PhoneBrowse(GuideBrowseState())
            browse.watch(first)
            browse.promote(west, fallbackGroup = groups.returnGroup(west))
            assertEquals(west, browse.selection?.channel)
            browse.back()
            return browse
        }
        val visible = promote(AllChannels)
        assertEquals(row.browseKey, visible.position.group)
        assertEquals(west.key, visible.returnTo)
        val hidden = promote(AllChannels, "group-7")
        assertFalse(hidden.browsing)
        assertNull(hidden.returnTo)
    }

    @Test
    fun hidingAGroupClearsOnlyItsBookmarksInThePlaylistAndCombinedView() {
        val position = GuideBrowsePosition("a:7", homeIndex = 4, channelIndex = 9, channelOffset = 20)
        val other = position.copy(group = "b:7")
        val before = GuideBrowseState(positions = mapOf("" to position, "a" to position, "b" to other))
        val after = before.withoutHiddenGroups(mapOf("a" to ChannelGroupLayout(setOf("group-7"))))
        assertEquals(GuideBrowsePosition(homeIndex = 4), after.position)
        assertEquals(after.position, after.positions["a"])
        assertEquals(other, after.positions["b"])
        val combined = before.at(position.copy(group = AllChannels))
        assertEquals(combined, combined.withoutHiddenGroups(mapOf("a" to ChannelGroupLayout(setOf(AllChannels)))))
        assertNull(combined.withoutHiddenGroups(mapOf(null to ChannelGroupLayout(setOf(AllChannels)))).position.group)
    }

    @Test
    fun searchFilterCanDifferFromTheUnderlyingPlaylistEvenWithTheSameStreamIds() {
        val browse = PhoneBrowse(GuideBrowseState(selected = "a"))
        browse.open(AllChannels)
        browse.search()
        browse.searchState!!.filter("b")
        val other = last.copy(playlist = "b")
        browse.watch(sameId, group = listOf(sameId, other))
        browse.promote(other)
        browse.back()
        assertNull(browse.searchState)
        assertEquals("b", browse.playlist)
        assertEquals(AllChannels, browse.position.group)
        assertEquals(other.key, browse.returnTo)
    }

    @Test
    fun promotionOutOfSearchClearsTheQueryAndTracksOnlyTheLastSurvivor() {
        val browse = PhoneBrowse(GuideBrowseState())
        browse.search()
        browse.watch(first, group = listOf(first, sameId))
        browse.promote(sameId)
        browse.promote(last)
        assertNull(browse.searchState)
        assertEquals(last, browse.selection?.channel)
        assertNull(browse.selection?.recording)
        assertEquals(last.key, browse.returnTo)
        browse.back()
        assertTrue(browse.browsing)
        assertEquals("a", browse.playlist)
        assertEquals(AllChannels, browse.position.group)
    }
}
