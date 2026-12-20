package org.siloserver.silo.common.livetv

import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Visit every enabled channel, even without listings. A missing catalog or failed read makes the scan partial. */
internal suspend fun scanSportsCatalog(
    playlists: List<SearchPlaylist>,
    now: Long,
    until: Long,
    plausibleTitle: (String) -> Boolean,
    visit: (LiveChannel, List<GuideProgram>) -> Unit,
): Boolean = withContext(Dispatchers.IO) {
    var complete = true
    for ((source, catalog, index, failed, guideIds) in playlists) {
        ensureActive()
        if (!source.playlist.enabled) continue
        if (catalog == null || failed) complete = false
        if (catalog.isNullOrEmpty()) continue

        val schedules = source.schedules
        val limit = minOf(until, PlaylistUpdatePolicy.guideEnd(now, schedules.range.ahead))
        // Source settings can change before the old reader is replaced.
        val enabled = schedules.enabledIds
        val order = if (index == null) enabled else enabled.filter { it in index.order }
        if (index != null && enabled.any { it !in order || it !in index.readers }) complete = false
        val provider = EpgSource.PROVIDER.id
        val cached = if (provider in order) schedules.searchSnapshot() else emptyMap()
        val startup = schedules.titles?.takeIf { index == null && order.firstOrNull() == provider }
        val ids = if (startup != null && schedules.lineupIds == null && guideIds.isEmpty()) startup.streams else guideIds
        val candidates = hashSetOf<String>()
        // A compact title hit only selects a row to read. Even an unrelated
        // higher-priority listing can displace the apparent game.
        for (id in order) {
            val reader = index?.readers?.get(id) ?: continue
            try {
                reader.scanTitles(from = now, until = limit) { guideId, _, _, title ->
                    if (guideId !in candidates && plausibleTitle(title)) candidates.add(guideId)
                }
            } catch (_: IOException) {
                ensureActive()
                complete = false
            }
        }

        val empty = EpgRow(order, emptyMap())
        for (row in catalog) {
            ensureActive()
            val channel = source.playlist.channel(row)
            val assignment = schedules.assignment(channel)
            val stream = assignment?.streamId ?: channel.id
            val guideId = assignment?.guideId ?: ids[stream]
            val api = cached[stream]?.programs.orEmpty()
            val xml = when {
                startup != null && guideId != null -> {
                    val titles = startup.programs(stream, guideId, now)
                    EpgRow(order, mapOf(provider to XmlGuideRow(titles)))
                }
                index != null && order.isNotEmpty() && guideId != null &&
                    (guideId in candidates || api.isNotEmpty() || plausibleTitle(channel.providerName)) ->
                    index.row(guideId, order) { complete = false }
                api.isNotEmpty() -> empty
                else -> {
                    visit(channel, emptyList())
                    continue
                }
            }
            val native = if (assignment == null) api else cached[channel.id]?.programs.orEmpty()
            val listings = xml.listings(api, native, startup = startup != null)
            visit(channel, listings.filter { it.end > now && it.start < limit })
        }
    }
    complete
}
