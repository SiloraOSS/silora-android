package org.siloserver.silo.common.livetv

const val REFRESH_SECONDS = 15 * 60L
fun clockSeconds() = System.currentTimeMillis() / 1000

/** One provider schedule in memory or restored from the per-playlist cache. */
data class ScheduleEntry(
    val programs: List<GuideProgram>,
    val refreshed: Long,
    val failed: Boolean = false,
    val partial: Boolean = false,
) {
    val lifetime get() = if (failed) 60L else REFRESH_SECONDS
    fun fresh(now: Long) = !partial && now - refreshed in 0 until lifetime
}
