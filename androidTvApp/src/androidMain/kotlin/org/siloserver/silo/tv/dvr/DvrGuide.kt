package org.siloserver.silo.tv.dvr

import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.siloserver.silo.common.livetv.ChannelKey
import org.siloserver.silo.common.livetv.EpgRow
import org.siloserver.silo.common.livetv.GuideProgram
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.livetv.LiveNames
import org.siloserver.silo.common.livetv.LivePlaylist
import org.siloserver.silo.common.livetv.LiveSearchQuery
import org.siloserver.silo.common.livetv.LiveTransport
import org.siloserver.silo.common.livetv.LiveTvStore
import org.siloserver.silo.common.livetv.PlaylistGuide
import org.siloserver.silo.common.livetv.PlaylistRefreshes
import org.siloserver.silo.common.livetv.PlaylistUpdate
import org.siloserver.silo.common.livetv.PlaylistUpdatePolicy
import org.siloserver.silo.common.livetv.PlaylistUpdateStatus
import org.siloserver.silo.common.livetv.ProviderLogin
import org.siloserver.silo.common.livetv.SearchPlaylist
import org.siloserver.silo.common.livetv.SearchSection
import org.siloserver.silo.common.livetv.XtreamProvider
import org.siloserver.silo.common.livetv.programs
import org.siloserver.silo.tv.ui.screens.livetv.provider

private const val MAX_RESULTS = 200
private const val RETRY_SECONDS = 15 * 60L
private const val FETCH_TIMEOUT_MS = 90_000L

/** Reads only the owner's guide. No preview, archive lookup or stream request.
 * One XMLTV refresh per playlist serves all of its active series. */
internal class DvrGuide(
    private val store: LiveTvStore,
    private val directory: File,
    private val refreshes: PlaylistRefreshes = PlaylistRefreshes(),
    private val openProvider: (ProviderLogin) -> XtreamProvider = ProviderLogin::provider,
) {
    private fun LivePlaylist.channelLabel(channel: LiveChannel, names: LiveNames): DvrChannel {
        val label = names.byPlaylist[key]?.channels[channel.id] ?: this.channel(channel).name
        return DvrChannel(key, channel.id, label, name, transport == LiveTransport.Hls)
    }

    private suspend fun browse(
        playlists: List<LivePlaylist>,
        read: suspend (LivePlaylist, List<LiveChannel>, LiveNames, Set<Long>, Map<Long, String>?) -> Unit,
    ) {
        val keys = playlists.mapTo(mutableSetOf()) { it.key }
        val names = LiveNames(store).apply { load(keys) }
        val layouts = if (store.searchIncludesHiddenChannels()) emptyMap() else store.groupLayouts(keys)
        val labels = mutableSetOf<String>()
        for (playlist in playlists) {
            val lineup = store.cachedCatalog(playlist)?.lineup
            val channels = lineup?.channels ?: store.cachedChannels(playlist.login).orEmpty()
            // Match Multiview's label disambiguation without changing the
            // subscription or treating two identically named sources as one.
            var label = playlist.name
            var suffix = 2
            while (!labels.add(label.lowercase())) label = "${playlist.name} (${suffix++})"
            val display = if (label == playlist.name) playlist else playlist.copy(name = label)
            read(display, channels, names, layouts[playlist.key]?.hiddenChannels.orEmpty(), lineup?.guideIds)
        }
    }

    suspend fun channels(): List<DvrChannel> = withContext(Dispatchers.IO) {
        val result = mutableListOf<DvrChannel>()
        browse(store.playlists().filter { it.enabled }) { playlist, catalog, names, hidden, _ ->
            for (channel in catalog) {
                ensureActive()
                if (channel.id !in hidden) result.add(playlist.channelLabel(channel, names))
            }
        }
        result
    }

    suspend fun search(query: String, now: Long): List<DvrProgram> = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext emptyList()
        val result = mutableListOf<DvrProgram>()
        val term = LiveSearchQuery(query)
        browse(store.playlists().filter { it.enabled }) { playlist, catalog, names, hidden, ids ->
            val source = PlaylistGuide(playlist, openProvider(playlist.login), store)
            source.schedules.loadAssignments(playlist.key)
            try {
                source.schedules.restoreIndex(playlist)
                source.schedules.lineupIds = ids
                val lookup = SearchPlaylist(
                    source, catalog, source.schedules.index, failed = false,
                    excludedChannels = hidden.mapTo(hashSetOf()) { ChannelKey(playlist.key, it) },
                )
                // Use the same bounded title scan, priority and channel corrections as Live TV Search.
                val pages = term.programs(listOf(lookup), now, MAX_RESULTS, emptyMap()).pages
                for (section in listOf(SearchSection.Upcoming, SearchSection.Now)) {
                    for (hit in pages[section]?.hits.orEmpty()) {
                        val channel = playlist.channelLabel(hit.channel, names)
                        hit.program?.let { result.add(it.asProgram(channel)) }
                    }
                }
            } finally {
                source.schedules.closeIndex()
            }
        }
        result.sortedWith(compareBy<DvrProgram> { it.start <= now }.thenBy { it.start }).take(MAX_RESULTS)
    }

    suspend fun programs(channel: DvrChannel, now: Long): List<DvrProgram> = withContext(Dispatchers.IO) {
        val playlist = store.playlists().firstOrNull { it.enabled && it.key == channel.playlist }
            ?: return@withContext emptyList()
        readRows(playlist, listOf(channel), now, failed = false).single().programs
    }

    suspend fun update(playlist: String): DvrIssue {
        val source = store.playlists().find { it.enabled && it.key == playlist } ?: return DvrIssue.Source
        return if (refresh(source, manual = true)) DvrIssue.None else DvrIssue.GuideStale
    }

    private suspend fun refresh(playlist: LivePlaylist, manual: Boolean): Boolean = try {
        withTimeoutOrNull(FETCH_TIMEOUT_MS) {
            val provider = openProvider(playlist.login)
            if (manual) refreshes.refresh(store, playlist, directory, PlaylistUpdate.Guide, provider)
            else refreshes.refreshDueGuide(store, playlist, directory, provider)
            refreshes.status(store, playlist, PlaylistUpdate.Guide) != PlaylistUpdateStatus.Failed
        } == true
    } catch (_: IOException) {
        false
    } catch (_: CancellationException) {
        // A source edit can supersede this download without cancelling the worker.
        currentCoroutineContext().ensureActive()
        false
    }

    suspend fun load(
        library: DvrLibrary,
        now: Long,
        refresh: Boolean = false,
    ): DvrGuideSnapshot = withContext(Dispatchers.IO) {
        val started = System.nanoTime()
        val series = library.rules.filter { it.series && !it.suspended }.map { it.program.channel }
        val pending = library.airings.filter { it.pending && !it.fixed && !it.immediate && it.program.guide }
        val targets = (series + pending.map { it.program.channel }).distinctBy { it.playlist to it.id }.groupBy { it.playlist }
        if (targets.isEmpty()) return@withContext DvrGuideSnapshot(emptyList(), null)
        val rows = mutableListOf<DvrGuideRow>()
        var next: Long? = null
        for (playlist in store.accountPlaylists()) {
            if (!playlist.enabled) continue
            val channels = targets[playlist.key] ?: continue
            val check = series.any { it.playlist == playlist.key }
            val hours = store.updatePolicy(playlist).guideHours
            val automatic = check && hours > 0
            val failed = if (automatic && refresh) !refresh(playlist, manual = false)
                else refreshes.status(store, playlist, PlaylistUpdate.Guide) == PlaylistUpdateStatus.Failed
            val times = store.guideTimes(playlist, forUpdate = automatic)
            if (automatic && times.isNotEmpty()) {
                // A large guide may finish several minutes after this snapshot began.
                val finished = now + (System.nanoTime() - started) / 1_000_000_000L
                val due = times.values.minOf { last ->
                    // The policy compares milliseconds. Round up so arriving
                    // just before the deadline cannot trigger a full retry delay.
                    if (last == null || last / 1000 > finished + 1) finished else (last + 999L) / 1000 + hours * 3600L
                }
                // A foreground observer also runs after a failed worker
                // download. Do not let that callback replace the backoff with
                // another immediate attempt.
                val retry = if ((refresh || failed) && due <= finished) finished + RETRY_SECONDS else due
                next = minOf(next ?: Long.MAX_VALUE, retry)
            }
            rows += readRows(playlist, channels, now, failed)
        }
        DvrGuideSnapshot(rows, next)
    }

    private suspend fun readRows(
        playlist: LivePlaylist,
        channels: List<DvrChannel>,
        now: Long,
        failed: Boolean,
    ): List<DvrGuideRow> {
        val schedules = PlaylistGuide(playlist, openProvider(playlist.login), store).schedules
        schedules.loadAssignments(playlist.key)
        val end = PlaylistUpdatePolicy.guideEnd(now, store.updatePolicy(playlist).guideDays)
        val lineup = store.cachedCatalog(playlist)?.lineup
        val providerTime = store.guideTimes(playlist).entries.firstOrNull { it.key.isProvider }?.value
        try {
            val damaged = schedules.restoreIndex(playlist)
            if (schedules.index == null) schedules.restoreTitles(playlist.key)
            schedules.lineupIds = lineup?.guideIds
            return channels.map { channel ->
                currentCoroutineContext().ensureActive()
                val target = LiveChannel(channel.id, channel.name, playlist = channel.playlist)
                val listing = schedules.listingChannel(target)
                val id = schedules.assignment(target)?.guideId ?: schedules.guideIds[listing.id]
                val xml = id?.let { schedules.index?.row(it) } ?: EpgRow(schedules.enabledIds, emptyMap())
                val saved = if (schedules.providerEnabled) store.cachedSchedule(listing.key) else null
                // Never let an older native row override a correction in newer XMLTV.
                val native = if (saved != null && providerTime != null && saved.refreshed * 1000L < providerTime) {
                    // A later start in a corrected file would otherwise leave
                    // a short duplicate from the previous native schedule.
                    val corrected = xml.listings(emptyList())
                    saved.programs.filterNot { old -> corrected.any { old.start < it.end && old.end > it.start } }
                } else saved?.programs.orEmpty()
                val listings = xml.listings(native).ifEmpty {
                    schedules.titles?.programs(listing.id, id, now).orEmpty()
                }.filter { it.end > now && it.start < end && it.end > it.start && it.title.isNotBlank() }
                DvrGuideRow(channel, listings.map { it.asProgram(channel) }, failed || damaged.isNotEmpty())
            }
        } finally {
            schedules.closeIndex()
        }
    }

    private fun GuideProgram.asProgram(channel: DvrChannel) = DvrProgram(channel, start, end, title, description)
}
