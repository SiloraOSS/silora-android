package org.siloserver.silo.common.livetv

import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

private val numberedNflSlot = Regex("""(?i)^(NFL \d{1,4})\s*:""")

/** Visit every enabled channel, even without listings. A missing catalog or failed read makes the scan partial. */
internal suspend fun scanSportsCatalog(
    playlists: List<SearchPlaylist>,
    now: Long,
    until: Long,
    plausibleTitle: (String) -> Boolean,
    rangeNow: Long = now,
    selectedOnly: Boolean = false,
    schedule: SportsMatcher? = null,
    includeGroup: (LiveChannel) -> Boolean = { false },
    visit: (LiveChannel, List<GuideProgram>) -> Unit,
): Boolean = withContext(Dispatchers.IO) {
    var complete = true
    for ((source, catalog, index, failed, guideIds) in playlists) {
        ensureActive()
        if (!source.playlist.enabled) continue
        if (catalog == null || failed) complete = false
        if (catalog.isNullOrEmpty()) continue

        val schedules = source.schedules
        val limit = minOf(until, PlaylistUpdatePolicy.guideEnd(rangeNow, schedules.range.ahead))
        if (limit <= now) {
            // Outside the retained guide window, event channels can still carry a date.
            for (row in catalog) {
                ensureActive()
                visit(source.playlist.channel(row), emptyList())
            }
            continue
        }
        val window = schedules.range.window(rangeNow)
        // Source settings can change before the old reader is replaced.
        val enabled = schedules.enabledIds
        val order = if (index == null) enabled else enabled.filter { it in index.order }
        if (index != null && enabled.any { it !in order || it !in index.readers }) complete = false
        val provider = EpgSource.PROVIDER.id
        val cached = if (provider in order) schedules.searchSnapshot() else emptyMap()
        val startup = schedules.titles?.takeIf { index == null && order.firstOrNull() == provider }
        val ids = if (startup != null && schedules.lineupIds == null && guideIds.isEmpty()) startup.streams else guideIds
        val candidates = hashSetOf<String>()
        // Preflight only rechecks one stream. Read the effective row directly
        // rather than scanning every XMLTV title during a channel change.
        for (id in order) {
            if (selectedOnly) break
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

        // The same guide ID can be assigned to many station variants.
        // Only share the resolved XML window inside this playlist and scan,
        // never a provider schedule or another channel's archive rights.
        val windows = hashMapOf<String, List<GuideProgram>>()
        val empty = EpgRow(order, emptyMap())
        for (row in catalog) {
            ensureActive()
            val channel = source.playlist.channel(row)
            val assignment = schedules.assignment(channel)
            val stream = assignment?.streamId ?: channel.id
            val guideId = assignment?.guideId ?: ids[stream]
            val api = cached[stream]?.programs.orEmpty()
            val native = if (assignment == null) api else cached[channel.id]?.programs.orEmpty()
            // A slot-specific exception must never leak to another channel
            // sharing its guide ID, including manually assigned channels.
            val slot = if (schedule != null && assignment == null && index != null &&
                channel.providerName.startsWith("NFL ", ignoreCase = true)) {
                numberedNflSlot.find(channel.providerName)?.groupValues?.get(1)
            } else null
            val shared = guideId?.takeIf { slot == null && index != null && api.isEmpty() && native.isEmpty() }
            var readFailed = false
            val xml = when {
                startup != null && guideId != null -> {
                    // This cache is shared with the EPG. Seeding it with tomorrow's
                    // midnight would discard today's programs for the regular guide.
                    val titles = startup.programs(stream, guideId, rangeNow)
                    EpgRow(order, mapOf(provider to XmlGuideRow(titles)))
                }
                index != null && order.isNotEmpty() && guideId != null &&
                    (selectedOnly || guideId in candidates || api.isNotEmpty() ||
                        plausibleTitle(channel.providerName) || includeGroup(channel)) -> {
                    val prior = shared?.let(windows::get)
                    if (prior != null) {
                        visit(channel, prior)
                        continue
                    }
                    index.row(guideId, order) {
                        readFailed = true
                        complete = false
                    }
                }
                api.isNotEmpty() -> empty
                else -> {
                    visit(channel, emptyList())
                    continue
                }
            }
            val listings = xml.listings(api, native, startup = startup != null)
                .filter { it.end > now && it.start < limit && window.includes(it.start, it.end) }
            if (!readFailed && shared != null && windows.size < 4_096) windows[shared] = listings
            val effective = if (schedule != null && slot != null && !readFailed) {
                schedule.retainOverlappingGame(channel, slot, xml, listings, rangeNow)
            } else listings
            visit(channel, effective)
        }
    }
    complete
}
