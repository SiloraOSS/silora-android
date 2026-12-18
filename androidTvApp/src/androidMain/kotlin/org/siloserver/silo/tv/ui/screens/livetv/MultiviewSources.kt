package org.siloserver.silo.tv.ui.screens.livetv

import androidx.compose.runtime.derivedStateOf
import org.siloserver.silo.common.livetv.ChannelKey
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.livetv.LiveTransport
import org.siloserver.silo.common.livetv.LiveTvStore
import org.siloserver.silo.common.livetv.PlaylistGuide
import org.siloserver.silo.common.livetv.XtreamProvider

internal class MultiviewLineup(
    val group: List<LiveChannel>,
    val favorites: List<LiveChannel>,
    val recent: List<LiveChannel>,
    val loading: Boolean = false,
    val allChannels: Boolean = false,
)

/** Keep channel ids, saved names and artwork local to each playlist. Only connection budgets are shared. */
internal class MultiviewSources(
    private val sources: Map<String, PlaylistGuide>,
    private val store: LiveTvStore,
    private val group: List<LiveChannel>,
    private val favorites: Map<ChannelKey, String>,
    private val history: List<LiveChannel>,
    private val request: (String?) -> Unit,
) {
    // Extra tiles only support MPEG-TS. Keep all sources for player labels and
    // shared subscription limits, including HLS aliases of an MPEG-TS playlist.
    val keys = sources.keys.filter { provider(it) != null }

    private val names = buildMap {
        val used = mutableSetOf<String>()
        for ((key, source) in sources) {
            val name = source.playlist.name
            var label = name
            var suffix = 2
            while (!used.add(label.lowercase())) label = "$name (${suffix++})"
            put(key, label)
        }
    }

    fun name(key: String): String = names.getValue(key)
    fun provider(key: String): XtreamProvider? =
        sources[key]?.takeIf { it.playlist.transport == LiveTransport.MpegTs }?.provider

    // The first opaque playlist key identifies a connected set of aliases. A
    // mirror can match a third login without matching the first one directly.
    private val subscriptions by lazy {
        val result = mutableMapOf<String, String>()
        for (key in sources.keys) {
            if (key in result) continue
            val pending = ArrayDeque<String>()
            pending.add(key)
            result[key] = key
            while (pending.isNotEmpty()) {
                val current = sources.getValue(pending.removeFirst()).provider
                for ((other, guide) in sources) {
                    if (other !in result && current.sharesSubscription(guide.provider)) {
                        result[other] = key
                        pending.add(other)
                    }
                }
            }
        }
        result
    }

    fun subscription(key: String): String = subscriptions.getValue(key)

    private fun aliases(key: String) = sources.values.asSequence().filter { subscription(it.key) == subscription(key) }

    fun verified(key: String): Int? = aliases(key).mapNotNull { it.verifiedConnections }.minOrNull()

    fun cap(key: String): Int? = aliases(key).flatMap {
        listOfNotNull(it.verifiedConnections, it.provider.knownLimit)
    }.minOrNull()

    suspend fun saveLimit(key: String, limit: Int?) {
        val source = sources.getValue(key)
        store.saveConnectionLimit(key, limit)
        source.verifiedConnections = limit
    }

    fun load(key: String?) = request(key)

    // No combined index and no catalog copies while browsing the guide. Build
    // only the selected playlist's picker rows and react to delayed cache fills.
    private val lineups = sources.mapValues { (key, source) ->
        derivedStateOf {
            fun rows(channels: List<LiveChannel>) = channels.mapNotNull {
                if (it.playlist == key) source.playlist.channel(it).copy(logo = source.logo(it)) else null
            }
            val current = rows(group)
            val all = current.isEmpty()
            val channels = if (all) source.catalog.orEmpty().asSequence().take(ALL_CHANNELS_LIMIT).map {
                source.playlist.channel(it).copy(logo = source.logo(it))
            }.toList() else current
            val saved = favorites.mapNotNull { (id, name) ->
                if (id.playlist != key) return@mapNotNull null
                val channel = source.playlist.channel(LiveChannel(id.id, name))
                channel.copy(logo = source.logo(channel))
            }
            MultiviewLineup(channels, saved, rows(history),
                loading = all && source.catalog == null && source.catalogProblem == null, allChannels = all)
        }
    }

    fun lineup(key: String): MultiviewLineup = lineups.getValue(key).value
}
