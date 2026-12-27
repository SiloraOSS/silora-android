package org.siloserver.silo.common.livetv

import androidx.compose.runtime.derivedStateOf

class MultiviewLineup(
    val group: List<LiveChannel>,
    val favorites: List<LiveChannel>,
    val recent: List<LiveChannel>,
    val loading: Boolean = false,
    val allChannels: Boolean = false,
)

/** Keep channel ids, saved names and artwork local to each playlist. Only connection budgets are shared. */
class MultiviewSources(
    private val sources: Map<String, PlaylistGuide>,
    private val save: suspend (String, Int?) -> Unit,
    private val group: List<LiveChannel>,
    private val favorites: Map<ChannelKey, String>,
    private val history: List<LiveChannel>,
    private val allChannelsLimit: Int = Int.MAX_VALUE,
    // The phone reader qualifies names and IDs off the UI thread. Its lazy
    // list resolves the guide artwork only when a row becomes visible.
    private val qualifiedRows: Boolean = false,
    val hiddenChannels: Set<ChannelKey> = emptySet(),
    private val request: (String?) -> Unit = {},
) {
    // Extra tiles only support MPEG-TS. Keep all sources for player labels and
    // shared subscription limits, including HLS aliases of an MPEG-TS playlist.
    val keys = sources.keys.filter { provider(it) != null }

    // Keep HLS matches visible with an explanation. The channel picker
    // and the actual player still accept only live MPEG-TS subscriptions.
    val sportsSources = sources.filterValues { it.playlist.enabled }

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

    fun account(key: String): MultiviewAccount? {
        val provider = provider(key) ?: return null
        return MultiviewAccount(subscription(key), verified(key), cap(key)) { provider.multiviewConnections(verified(key)) }
    }

    fun guide(key: String) = sources.getValue(key)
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
        save(key, limit)
        source.verifiedConnections = limit
    }

    fun load(key: String?) = request(key)

    // No combined index and no catalog copies while browsing the guide. Build
    // only the selected playlist's picker rows and react to delayed cache fills.
    private val lineups = sources.mapValues { (key, source) ->
        derivedStateOf {
            fun display(row: LiveChannel): LiveChannel {
                if (qualifiedRows && row.playlist == key) return row
                val channel = source.playlist.channel(row)
                if (qualifiedRows) return channel
                val logo = source.logo(channel)
                return if (channel.logo == logo) channel else channel.copy(logo = logo)
            }
            fun rows(channels: List<LiveChannel>) = channels.mapNotNull {
                if (it.playlist == key && it.key !in hiddenChannels) display(it) else null
            }
            val current = if (qualifiedRows && sources.size == 1 && hiddenChannels.isEmpty()) group else rows(group)
            val all = current.isEmpty()
            val channels = when {
                !all -> current
                qualifiedRows && allChannelsLimit == Int.MAX_VALUE && hiddenChannels.isEmpty() -> source.catalog.orEmpty()
                else -> source.catalog.orEmpty().asSequence()
                    .filterNot { hiddenChannels.isNotEmpty() && ChannelKey(key, it.id) in hiddenChannels }
                    .take(allChannelsLimit).map(::display).toList()
            }
            val saved = favorites.mapNotNull { (id, name) ->
                if (id.playlist != key || id in hiddenChannels) return@mapNotNull null
                display(LiveChannel(id.id, name))
            }
            MultiviewLineup(channels, saved, rows(history),
                loading = all && source.catalog == null && source.catalogProblem == null, allChannels = all)
        }
    }

    fun lineup(key: String): MultiviewLineup = lineups.getValue(key).value
}
