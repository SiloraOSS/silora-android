package org.siloserver.silo.common.livetv

const val REFRESH_SECONDS = 15 * 60L
internal const val GUIDE_PREVIEW_LIMIT = 48
private const val ARCHIVE_RECHECK_SECONDS = 60L
fun clockSeconds() = System.currentTimeMillis() / 1000

/** One provider schedule in memory or restored from the per-playlist cache. */
data class ScheduleEntry(
    val programs: List<GuideProgram>,
    val refreshed: Long,
    val failed: Boolean = false,
    val partial: Boolean = false,
    // Display only. Older titles never enter the player or grant archive access.
    internal val elapsedTitles: List<GuideProgram> = emptyList(),
) {
    val lifetime get() = if (failed) 60L else REFRESH_SECONDS
    fun fresh(now: Long, archiveAt: Long? = null) =
        !partial && now >= refreshed && now < refreshAt(now, archiveAt)

    // Some providers begin each response with the show airing at refresh.
    // Keep only the previous page's leading titles in memory, without replay
    // flags or descriptions. A correction in the new response always wins.
    internal fun keepElapsed(previous: ScheduleEntry?): ScheduleEntry {
        if (previous == null || programs.isEmpty()) return this
        val cutoff = refreshed - TV_GUIDE_SPAN
        val first = minOf(programs.first().start, refreshed)
        if (first <= cutoff) return this
        val titles = (previous.programs.asReversed().asSequence() + previous.elapsedTitles.asReversed())
            .filter { it.end > cutoff && it.end <= first }
            .take(GUIDE_PREVIEW_LIMIT)
            .map { GuideProgram(it.start, it.end, it.title.take(240), "", genre = it.genre) }
            .toList().asReversed()
        return if (titles.isEmpty()) this else copy(elapsedTitles = titles)
    }

    // A schedule fetched while a show was airing cannot rule out a recording
    // after it ends. Only recheck the requested broadcast, never the whole lineup.
    internal fun refreshAt(now: Long, archiveAt: Long?): Long {
        val normal = refreshed + lifetime
        if (archiveAt == null || failed) return normal
        val show = programs.firstOrNull { archiveAt in it.start until it.end } ?: return normal
        if (show.hasArchive && show.archiveStart != null) return normal
        if (show.end > now) return minOf(normal, show.end)
        if (now - show.end >= REFRESH_SECONDS) return normal
        return if (refreshed < show.end) show.end else refreshed + ARCHIVE_RECHECK_SECONDS
    }
}
