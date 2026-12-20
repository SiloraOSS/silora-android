package org.siloserver.silo.android.ui.screens.livetv

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.siloserver.silo.common.livetv.GuideBrowsePosition
import org.siloserver.silo.common.livetv.GuideBrowseState
import org.siloserver.silo.common.livetv.LiveChannel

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
