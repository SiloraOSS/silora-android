package org.siloserver.silo.common.livetv

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/** All provider-native IDs, artwork and schedule caches stay inside their owning playlist. */
class PlaylistGuide(
    val playlist: LivePlaylist,
    val provider: XtreamProvider,
    internal val store: LiveTvStore,
    val initialGroups: List<LiveGroup>? = null,
) {
    val key = playlist.key
    var verifiedConnections by mutableStateOf(playlist.verifiedConnections)
    val login = playlist.login
    val schedules = GuideSchedules(provider, store)
    var groups by mutableStateOf(initialGroups)
    var groupsProblem by mutableStateOf<ProviderProblem?>(null)
    var catalog by mutableStateOf<List<LiveChannel>?>(null)
    var catalogProblem by mutableStateOf<ProviderProblem?>(null)
    var catalogAttempt by mutableIntStateOf(0)
    private val sportsChecks = Channel<Unit>(Channel.CONFLATED)
    private var logos by mutableStateOf(emptyMap<Long, ChannelLogo>())
    private var days by mutableStateOf(emptyMap<Long, Int>())

    fun logo(channel: LiveChannel) = channel.logo ?: logos[channel.id]
    fun days(channel: LiveChannel) = days[channel.id] ?: 0

    internal fun requestSportsCheck() {
        sportsChecks.trySend(Unit)
    }

    // The resumed Live TV reader owns this work. Opening a game or tuning
    // can dismiss Sports Guide without cancelling a slow XMLTV download.
    // A later visit may need new names while an earlier visit is still
    // waiting on XMLTV. PlaylistRefreshes shares downloads of the same kind.
    suspend fun observeSportsChecks(refreshes: PlaylistRefreshes, directory: File) = coroutineScope {
        for (request in sportsChecks) launch {
            try {
                refreshes.check(store, playlist, directory, provider, startup = false, sports = true)
            } catch (_: LiveTvStorageFailure) {
                // Keep the last usable catalog and listings available.
            }
        }
    }

    fun loadLogos(cached: Map<Long, ChannelLogo>) {
        logos = cached + logos
    }

    fun catalogLoaded(lineup: GuideLineup) {
        catalog = lineup.channels
        schedules.lineupIds = lineup.guideIds
        logos = lineup.logos
        days = lineup.channels.filter { it.archiveDays > 0 }.associate { it.id to it.archiveDays }
    }

    fun groupLoaded(channels: List<LiveChannel>) {
        days = days.toMutableMap().apply {
            for (channel in channels) {
                if (channel.archiveDays > 0) put(channel.id, channel.archiveDays) else remove(channel.id)
            }
        }
        logos = logos.toMutableMap().apply {
            for (channel in channels) {
                val logo = channel.logo
                if (logo == null) remove(channel.id) else put(channel.id, logo)
            }
        }
    }
}
