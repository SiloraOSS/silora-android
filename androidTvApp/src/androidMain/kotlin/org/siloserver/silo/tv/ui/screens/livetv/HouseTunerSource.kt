package org.siloserver.silo.tv.ui.screens.livetv

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl

/**
 * A House Tuner lineup as Silora shows it. The account's main Favourites list is the source's
 * Favorites; its other lists, then each provider's categories, are the source's groups, in the
 * order House Tuner's own app shows them.
 */
internal class HouseTunerLineup(
    val version: Long,
    val channels: List<LiveChannel>,
    val favorites: List<Long>,
    val groups: List<Pair<LiveGroup, List<Long>>>,
) {
    val byId: Map<Long, LiveChannel> = channels.associateBy { it.id }

    fun channels(ids: List<Long>) = ids.mapNotNull(byId::get)
}

/** Reads `GET /api/v1/lineup`. Lists only name channels the lineup includes. */
internal fun houseTunerLineup(json: JsonObject): HouseTunerLineup {
    val channels = json.objects("channels").map { channel ->
        LiveChannel(
            id = channel.number("id")!!,
            name = channel.text("name").orEmpty(),
            logo = channel.text("logo")?.takeIf { it.isNotBlank() }?.let { ChannelLogo(it) },
        )
    }
    val included = channels.mapTo(HashSet()) { it.id }
    fun JsonObject.ids() = (get("channel_ids") as? JsonArray).orEmpty()
        .mapNotNull { (it as? JsonPrimitive)?.longOrNull }.filter { it in included }
    val lists = json.objects("favourites")
    // A folder holds lists, not channels. Its lists show under its name.
    val folders = lists.filter { it.flag("folder") }.associateBy { it.number("id") }
    var favorites: List<Long>? = null
    val groups = buildList {
        for (list in lists) {
            if (list.flag("folder")) continue
            if (favorites == null && list.text("builtin") != null) {
                favorites = list.ids()
                continue
            }
            val label = list.text("label") ?: list.text("name").orEmpty()
            val folder = list.number("parent_id")?.let(folders::get)?.text("name")
            add(LiveGroup("fav:${list.number("id")!!}", if (folder == null) label else "$folder · $label") to list.ids())
        }
        val providers = json.objects("providers")
        for (provider in providers) {
            for (category in provider.objects("categories")) {
                val name = category.text("name").orEmpty()
                // With one provider its name adds nothing.
                val label = if (providers.size > 1) "${provider.text("name").orEmpty()} · $name" else name
                add(LiveGroup("cat:${category.number("id")!!}", label) to category.ids())
            }
        }
    }
    return HouseTunerLineup(json.number("version") ?: 0L, channels, favorites.orEmpty(), groups)
}

private fun JsonObject.objects(key: String) = (get(key) as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull
private fun JsonObject.number(key: String) = (get(key) as? JsonPrimitive)?.longOrNull
private fun JsonObject.flag(key: String) = (get(key) as? JsonPrimitive)?.booleanOrNull == true

// Long enough for the rows composed in one frame to join a batch.
private const val BATCH_WAIT_MS = 60L
// House Tuner returns at most 26 hours at a time. Start a few hours back for browsing history.
private const val GUIDE_PAST_SECONDS = 3 * 3600L
private const val GUIDE_WINDOW_SECONDS = 26 * 3600L

internal fun HouseTunerProblem.providerProblem() = when (this) {
    HouseTunerProblem.UNPAIRED, HouseTunerProblem.REVOKED, HouseTunerProblem.CLAIM_MISMATCH ->
        ProviderProblem.HOUSE_TUNER_UNPAIRED
    HouseTunerProblem.CERTIFICATE_CHANGED -> ProviderProblem.HOUSE_TUNER_CERTIFICATE
    HouseTunerProblem.UNREACHABLE -> ProviderProblem.HOUSE_TUNER_UNREACHABLE
    HouseTunerProblem.NOT_HOUSE_TUNER, HouseTunerProblem.SERVER -> ProviderProblem.PROVIDER
}

/**
 * A House Tuner server as this profile sees it, through the profile's own pairing ([pairing] is
 * null when the profile hasn't paired). The whole lineup comes in one request and is kept until
 * [changed] reports a new version.
 *
 * Playback arrives in milestone 5 (Silora-House-Tuner-Plan.md).
 */
internal class HouseTunerSource(
    login: HouseTunerLogin,
    private val pairing: HouseTunerPairing?,
    private val client: HouseTunerClient = HouseTunerClient(login),
) : LiveSource {
    private val lock = Mutex()
    private var current: HouseTunerLineup? = null
    private val batchLock = Mutex()
    private val pending = mutableMapOf<Long, CompletableDeferred<List<GuideProgram>>>()
    // Batches outlive the row that started them, so a scrolled-away row can't strand the others.
    private val batches = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override val playable get() = false

    suspend fun lineup(): HouseTunerLineup = lock.withLock {
        current ?: server { client.lineup(it) }.also { current = it }
    }

    /** Whether the server's lineup moved on since it was loaded. The next read loads the new one. */
    suspend fun changed(): Boolean {
        val seen = lock.withLock { current }?.version ?: return false
        if (server { client.lineupVersion(it) } == seen) return false
        lock.withLock { if (current?.version == seen) current = null }
        return true
    }

    /** The account's main Favourites list, in its own order. */
    suspend fun favorites(): List<LiveChannel> = lineup().let { it.channels(it.favorites) }

    override suspend fun groups() = lineup().groups.map { it.first }

    override suspend fun channels(group: LiveGroup): List<LiveChannel> {
        val lineup = lineup()
        return lineup.channels(lineup.groups.firstOrNull { it.first.id == group.id }?.second.orEmpty())
    }

    /**
     * One channel's listings, from a few hours ago to a day ahead. Rows that ask at about the same
     * time share one guide request, as the guide asks for each visible row on its own.
     */
    override suspend fun schedule(channel: LiveChannel): List<GuideProgram> {
        val request = batchLock.withLock {
            pending.getOrPut(channel.id) {
                CompletableDeferred<List<GuideProgram>>().also { if (pending.isEmpty()) batches.launch { sendBatch() } }
            }
        }
        return request.await()
    }

    private suspend fun sendBatch() {
        delay(BATCH_WAIT_MS)
        val batch = batchLock.withLock { pending.toMap().also { pending.clear() } }
        val now = clockSeconds()
        val start = now - now % 1800 - GUIDE_PAST_SECONDS
        val end = start + GUIDE_WINDOW_SECONDS
        for (chunk in batch.keys.chunked(GRID_CHANNELS)) {
            try {
                val rows = server { client.grid(it, chunk, start, end) }
                for (id in chunk) batch.getValue(id).complete(rows[id].orEmpty())
            } catch (failure: ProviderFailure) {
                for (id in chunk) batch.getValue(id).completeExceptionally(failure)
            }
        }
    }

    override suspend fun searchPrograms(text: String): List<Pair<Long, GuideProgram>> {
        val query = text.trim()
        if (query.length < 2) return emptyList()
        // Search reruns a query as listings arrive. Ask the server once a minute at most.
        lastSearch?.let { (saved, at, results) -> if (saved == query && clockSeconds() - at in 0 until 60) return results }
        val included = lineup().byId
        return server { client.search(it, query) }.filter { it.first in included }
            .also { lastSearch = Triple(query, clockSeconds(), it) }
    }

    @Volatile
    private var lastSearch: Triple<String, Long, List<Pair<Long, GuideProgram>>>? = null

    override suspend fun guideLineup(): GuideLineup {
        val channels = lineup().channels
        return GuideLineup(emptyMap(), channels.mapNotNull { channel -> channel.logo?.let { channel.id to it } }.toMap(), channels)
    }

    // House Tuner has no XMLTV feed for clients: listings come from [schedule], so the index stays empty.
    override suspend fun loadXmlGuide(index: XmlGuideIndex, now: Long): ByteArray =
        withContext(Dispatchers.IO) { index.build("<tv></tv>".byteInputStream(), now) }

    override fun streamUrl(channel: LiveChannel, hls: Boolean): HttpUrl = throw ProviderFailure(ProviderProblem.PROVIDER)

    override fun replayUrl(channel: LiveChannel, program: GuideProgram): HttpUrl =
        throw ProviderFailure(ProviderProblem.PROVIDER)

    private suspend fun <T> server(request: suspend (HouseTunerPairing) -> T): T {
        val saved = pairing ?: throw ProviderFailure(ProviderProblem.HOUSE_TUNER_UNPAIRED)
        return try {
            request(saved)
        } catch (failure: HouseTunerFailure) {
            throw ProviderFailure(failure.problem.providerProblem())
        }
    }
}
