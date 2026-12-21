package org.siloserver.silo.common.livetv

// A grid following Now can stay on its original two-hour page until the cursor
// leaves that page. Keep enough local titles for any position of the Now line.
const val TV_GUIDE_SPAN = 2 * 3600L

fun GuideProgram.overlapsGuide(startTime: Long) = end > startTime && start < startTime + TV_GUIDE_SPAN

fun normalizedPrograms(programs: List<GuideProgram>): List<GuideProgram> {
    val sorted = programs.distinctBy { it.start }.sortedBy { it.start }
    return sorted.mapIndexed { index, program ->
        val next = sorted.getOrNull(index + 1)
        if (next != null && program.end > next.start) program.copy(end = next.start) else program
    }
}

fun combinedPrograms(xml: List<GuideProgram>, api: List<GuideProgram>): List<GuideProgram> {
    if (xml.isEmpty()) return api
    return normalizedPrograms(withChannelArchive(xml, api, sameSource = true) + api)
}

// A different stream may have a longer archive, a different clock or no
// archive at all. Only matching starts on the tuned channel authorize catch-up.
fun withChannelArchive(
    listings: List<GuideProgram>,
    channel: List<GuideProgram>,
    sameSource: Boolean = false,
): List<GuideProgram> {
    val byStart = channel.associateBy { it.start }
    return listings.map { program ->
        val row = byStart[program.start]
        // An assigned EPG must not inherit the original channel's genre.
        program.copy(archiveStart = row?.archiveStart, hasArchive = row?.hasArchive == true,
            genre = if (sameSource) program.genre ?: row?.genre else program.genre)
    }
}

// Both input rows are ordered and internally non-overlapping. Keep every
// preferred interval whole, clipping fallback fragments to uncovered time.
// A synthetic boundary can never be used as an archive request.
fun fillGuideGaps(preferred: List<GuideProgram>, fallback: List<GuideProgram>): List<GuideProgram> {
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
