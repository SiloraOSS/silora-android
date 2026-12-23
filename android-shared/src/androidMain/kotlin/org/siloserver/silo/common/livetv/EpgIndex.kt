package org.siloserver.silo.common.livetv

import java.io.Closeable
import java.io.IOException
import kotlin.math.abs

/** Each reader belongs to one playlist. The provider's row API occupies
 * the same priority as its XML, even if that XML is temporarily absent. */
class EpgIndex(
    val order: List<String>,
    val readers: Map<String, XmlGuideIndex>,
) : Closeable {
    val ids get() = readers.values.firstOrNull()?.ids.orEmpty()
    val providerOnly = order == listOf(EpgSource.PROVIDER.id)

    fun recentIds() = readers.values.flatMapTo(linkedSetOf()) { it.recentIds() }
    fun hasHistory(id: String) = readers.values.any { it.hasHistory(id) }
    fun cachedRow(id: String): EpgRow? {
        val rows = readers.mapValues { (_, reader) -> reader.cachedRow(id) ?: return null }
        return EpgRow(order, rows)
    }

    fun row(id: String) = row(id, order) {}

    internal fun row(id: String, enabled: List<String>, onReadFailure: () -> Unit) = EpgRow(enabled, buildMap {
        for (source in enabled) {
            val reader = readers[source] ?: continue
            val row = try {
                reader.row(id)
            } catch (_: IOException) {
                // Loss of a single file must not hide working sources.
                onReadFailure()
                XmlGuideRow(emptyList())
            }
            put(source, row)
        }
    })

    // Keep the compact title scan for the normal single provider. For a
    // multi-source query only decode rows with a potential title hit, once
    // per guide ID. An obscured title must not bypass priority in Search.
    suspend fun searchTitles(query: LiveSearchQuery, now: Long, hit: (String, Long, Long, String) -> Unit) {
        if (providerOnly) {
            readers.values.firstOrNull()?.searchTitles(query, hit)
            return
        }
        val seen = hashSetOf<String>()
        var incomplete = false
        for (reader in readers.values) {
            try {
                reader.searchTitles(query) { id, start, end, title ->
                    // Provider history lives only in its title scan. It can
                    // suggest a channel to verify, never a playable result.
                    if (end <= now) {
                        hit(id, start, end, title)
                    } else if (seen.add(id)) {
                        for (program in row(id).listings(emptyList())) {
                            if (program.end > now && query.matches(program.title)) hit(id, program.start, program.end, program.title)
                        }
                    }
                }
            } catch (_: IOException) {
                incomplete = true
            }
        }
        if (incomplete) throw IOException("Incomplete guide search")
    }

    override fun close() = readers.values.forEach { it.close() }
}

class EpgRow(
    private val order: List<String>,
    private val rows: Map<String, XmlGuideRow>,
) {
    // Read the original stop time before normalization clips overlapping
    // listings. Never use a lower-priority provider to extend another source.
    internal fun primaryProviderProgram(start: Long): GuideProgram? {
        val provider = EpgSource.PROVIDER.id
        if (order.firstOrNull() != provider) return null
        return rows[provider]?.programs?.singleOrNull { it.start == start }
    }

    fun covers(time: Long) = rows.values.any { row -> row.programs.any { time in it.start until it.end } }

    internal fun hasEndedListing(gridStart: Long, now: Long): Boolean {
        fun ended(program: GuideProgram) = program.end <= now && program.overlapsGuide(gridStart)
        return rows.values.any { it.recent.any(::ended) || it.programs.any(::ended) }
    }

    internal fun coversElapsed(gridStart: Long, now: Long): Boolean {
        val until = minOf(now, gridStart + TV_GUIDE_SPAN)
        if (gridStart >= until) return true
        // Only sort the few overlapping shows. A second source may bridge a
        // gap in the first, and providers can use inclusive stop seconds.
        val elapsed = ArrayList<GuideProgram>()
        for (row in rows.values) {
            for (p in row.programs) {
                if (p.start <= gridStart && p.end >= until) return true
                if (p.start < until && p.end > gridStart) elapsed.add(p)
            }
            row.recent.filterTo(elapsed) { it.start < until && it.end > gridStart }
        }
        elapsed.sortBy { it.start }
        var end = gridStart
        for (program in elapsed) {
            if (program.start > end + 1) return false
            end = maxOf(end, program.end)
        }
        return end + 1 >= until
    }

    fun listings(
        api: List<GuideProgram>,
        archive: List<GuideProgram> = api,
        startup: Boolean = false,
        forGrid: Boolean = false,
    ): List<GuideProgram> {
        fun provider(row: XmlGuideRow?): List<GuideProgram> {
            val programs = row?.mergeSchedule(api, startup) ?: api
            val detailed = if (archive === api) programs else withChannelArchive(programs, archive)
            return row?.withGridTitles(detailed, forGrid, startup && api.isNotEmpty()) ?: detailed
        }
        if (order == listOf(EpgSource.PROVIDER.id)) return provider(rows[EpgSource.PROVIDER.id])
        val byStart = archive.associateBy { it.start }
        var result = emptyList<GuideProgram>()
        for (id in order) {
            val row = rows[id]
            val layer = if (id == EpgSource.PROVIDER.id) {
                provider(row)
            } else {
                val matched = normalizedPrograms(row?.programs.orEmpty()).map { program ->
                    // A different duration could request the wrong recording.
                    // Accept the provider's inclusive end-second convention.
                    val native = byStart[program.start]?.takeIf { abs(it.end - program.end) <= 1 }
                    program.copy(archiveStart = native?.archiveStart, hasArchive = native?.hasArchive == true)
                }
                row?.withGridTitles(matched, forGrid) ?: matched
            }
            result = fillGuideGaps(result, layer)
        }
        return result
    }
}
