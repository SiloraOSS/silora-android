package org.siloserver.silo.tv.ui.screens.livetv

import java.io.Closeable
import java.io.IOException
import kotlin.math.abs

/** Each reader belongs to one playlist. The provider's row API occupies
 * the same priority as its XML, even if that XML is temporarily absent. */
internal class EpgIndex(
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

    fun row(id: String) = EpgRow(order, readers.mapValues { (_, reader) ->
        try {
            reader.row(id)
        } catch (_: IOException) {
            // Loss of a single file must not hide working sources.
            XmlGuideRow(emptyList())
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

internal class EpgRow(
    private val order: List<String>,
    private val rows: Map<String, XmlGuideRow>,
) {
    fun covers(time: Long) = rows.values.any { row -> row.programs.any { time in it.start until it.end } }

    fun listings(api: List<GuideProgram>, archive: List<GuideProgram> = api, startup: Boolean = false): List<GuideProgram> {
        if (order == listOf(EpgSource.PROVIDER.id)) {
            val programs = rows[EpgSource.PROVIDER.id]?.mergeSchedule(api, startup) ?: api
            return if (archive === api) programs else withChannelArchive(programs, archive)
        }
        val byStart = archive.associateBy { it.start }
        var result = emptyList<GuideProgram>()
        for (id in order) {
            val row = rows[id]
            val layer = if (id == EpgSource.PROVIDER.id) {
                val programs = row?.mergeSchedule(api, startup) ?: api
                if (archive === api) programs else withChannelArchive(programs, archive)
            } else {
                normalizedPrograms(row?.programs.orEmpty()).map { program ->
                    // A different duration could request the wrong recording.
                    // Accept the provider's inclusive end-second convention.
                    val native = byStart[program.start]?.takeIf { abs(it.end - program.end) <= 1 }
                    program.copy(archiveStart = native?.archiveStart, hasArchive = native?.hasArchive == true)
                }
            }
            result = fillGuideGaps(result, layer)
        }
        return result
    }
}

// Both input rows are ordered and internally non-overlapping. Keep every
// preferred interval whole, clipping fallback fragments to uncovered time.
// A synthetic boundary can never be used as an archive request.
internal fun fillGuideGaps(preferred: List<GuideProgram>, fallback: List<GuideProgram>): List<GuideProgram> {
    if (preferred.isEmpty()) return fallback
    if (fallback.isEmpty()) return preferred
    val result = ArrayList<GuideProgram>(preferred.size)
    var next = 0
    for (program in fallback) {
        var start = program.start
        fun appendUntil(end: Long) {
            if (start == program.start && end == program.end) {
                result.add(program)
            } else if (end - start > 1) {
                // Some providers use inclusive stop seconds. Do not create
                // a one-second duplicate between otherwise adjacent shows.
                result.add(program.copy(start = start, end = end, archiveStart = null, hasArchive = false))
            }
        }
        while (next < preferred.size && preferred[next].start < program.end) {
            val higher = preferred[next]
            appendUntil(higher.start)
            start = maxOf(start, higher.end)
            if (higher.end > program.end) break
            result.add(higher)
            next++
        }
        appendUntil(program.end)
    }
    while (next < preferred.size) result.add(preferred[next++])
    return result
}
