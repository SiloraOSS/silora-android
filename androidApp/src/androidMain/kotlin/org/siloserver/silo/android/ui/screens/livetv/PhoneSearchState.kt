package org.siloserver.silo.android.ui.screens.livetv

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.siloserver.silo.common.livetv.ChannelKey
import org.siloserver.silo.common.livetv.GuideProgram
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.livetv.LiveSearchQuery
import org.siloserver.silo.common.livetv.SearchPage
import org.siloserver.silo.common.livetv.SearchPlaylist
import org.siloserver.silo.common.livetv.SearchPrograms
import org.siloserver.silo.common.livetv.SearchSection
import org.siloserver.silo.common.livetv.channels
import org.siloserver.silo.common.livetv.programs
import org.siloserver.silo.common.livetv.searchHistory

/** Lives with the browser while a search result is playing. Never persist a query or change the home filter. */
internal class PhoneSearchState(initialPlaylist: String?) {
    var playlist by mutableStateOf(initialPlaylist)
        private set
    var text by mutableStateOf("")
        private set
    var results by mutableStateOf(PhoneSearchResults(""))
        private set
    var focusOnEntry = true

    fun edit(value: String) {
        text = value
        if (value.trim() != results.query.term) results = PhoneSearchResults(value)
    }

    fun filter(value: String?) {
        if (playlist == value) return
        playlist = value
        results = PhoneSearchResults(text)
    }
}

internal class PhoneSearchResults(term: String) {
    val query = LiveSearchQuery(term)
    val positions = mutableMapOf<SearchSection, Pair<Int, Int>>()
    var selected by mutableStateOf<SearchSection?>(null)
    var limit by mutableIntStateOf(100)
    var requestedChecks by mutableIntStateOf(0)
    var scanning by mutableStateOf(true)
        private set
    var checking by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set
    private var channels by mutableStateOf(SearchPage(emptyList()))
    var programs by mutableStateOf(SearchPrograms())
        private set
    var numbers by mutableStateOf(emptyMap<ChannelKey, Int>())
        private set
    private val verified = mutableMapOf<ChannelKey, List<GuideProgram>>()
    private var previousSources = emptyList<SearchPlaylist>()
    private var previousRevision = -1

    fun page(section: SearchSection) = if (section == SearchSection.Channels) channels
        else programs.pages[section] ?: SearchPage(emptyList())

    fun checkMore() { requestedChecks = verified.size + 10 }

    suspend fun scan(
        sources: List<SearchPlaylist>,
        rows: List<LiveChannel>,
        revision: Int,
        showNumbers: Boolean,
        now: Long,
    ) {
        scanning = true
        checking = false
        // An assignment, refreshed index or replaced playlist invalidates replay confirmations.
        if (previousSources != sources || previousRevision != revision) {
            previousSources = sources
            previousRevision = revision
            verified.clear()
            requestedChecks = 0
            failed = false
            programs = SearchPrograms()
            channels = SearchPage(emptyList())
        }
        delay(250)
        val (inputs, labels) = withContext(Dispatchers.Default) {
            val grouped = rows.groupBy { it.playlist }
            val scoped = sources.mapNotNull { source ->
                grouped[source.source.key]?.let { source.copy(catalog = it) }
            }
            val labels = if (showNumbers) rows.withIndex().associate { it.value.key to it.index + 1 } else emptyMap()
            scoped to labels
        }
        numbers = labels
        channels = SearchPage(query.channels(inputs))
        programs = query.programs(inputs, now, limit, verified.toMap())
        scanning = false

        // Verify only likely XMLTV matches after typing stops. Additional, sequential
        // schedule lookups require an explicit request from the Catch-up tab.
        val count = if (requestedChecks == 0) minOf(6, programs.suggested) else requestedChecks
        val targets = programs.pending.take((count - verified.size).coerceAtLeast(0))
        if (targets.isEmpty()) return
        checking = true
        delay(400)
        for (channel in targets) {
            val schedules = inputs.first { it.source.key == channel.playlist }.source.schedules
            val history = try {
                schedules.searchHistory(channel)
            } catch (_: IOException) {
                currentCoroutineContext().ensureActive()
                null
            }
            if (history == null) failed = true
            verified[channel.key] = history.orEmpty().filter { it.end <= now && query.matches(it.title) }
        }
        programs = query.programs(inputs, now, limit, verified.toMap())
        checking = false
    }
}
