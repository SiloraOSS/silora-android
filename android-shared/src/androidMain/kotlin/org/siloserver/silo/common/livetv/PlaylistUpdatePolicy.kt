package org.siloserver.silo.common.livetv

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

enum class PlaylistUpdate(val intervals: List<Int>) {
    Channels(listOf(0, 1, 3, 6, 12, 16, 24, 48)),
    Guide(listOf(0, 1, 3, 6, 12, 16, 24)),
}

data class PlaylistUpdatePolicy(
    val channelsHours: Int = 24,
    val guideHours: Int = 24,
    val channelsOnStart: Boolean = false,
    val guideOnStart: Boolean = false,
    val guideDays: Int = 0,
    val pastDays: Int = 0,
) {
    init {
        require(guideDays in guideDayOptions)
        require(pastDays in pastDayOptions)
        require(channelsHours in PlaylistUpdate.Channels.intervals && guideHours in PlaylistUpdate.Guide.intervals)
    }

    fun hours(kind: PlaylistUpdate) = if (kind == PlaylistUpdate.Channels) channelsHours else guideHours
    fun onStart(kind: PlaylistUpdate) = if (kind == PlaylistUpdate.Channels) channelsOnStart else guideOnStart

    fun due(kind: PlaylistUpdate, last: Long?, now: Long, startup: Boolean): Boolean {
        if (last == null || startup && onStart(kind)) return true
        val hours = hours(kind)
        return hours != 0 && (now < last || now - last >= hours * 3_600_000L)
    }

    internal val range = GuideRange(guideDays, pastDays)

    fun encode() = Json.encodeToString(mapOf(
        "guideDays" to guideDays,
        "pastDays" to pastDays,
        "channels" to channelsHours, "guide" to guideHours,
        "channelsOnStart" to if (channelsOnStart) 1 else 0,
        "guideOnStart" to if (guideOnStart) 1 else 0,
    ))

    companion object {
        val guideDayOptions = listOf(0, 1, 3, 7, 14)
        val pastDayOptions = listOf(0, 1, 3, 7, 14)

        // Zero keeps the entire feed. This boundary only applies to future starts.
        fun guideEnd(now: Long, days: Int) = if (days == 0) Long.MAX_VALUE else now + days * 86_400L

        fun decode(raw: String): PlaylistUpdatePolicy {
            val fields = try {
                Json.decodeFromString<Map<String, Int>>(raw)
            } catch (_: IllegalArgumentException) {
                return PlaylistUpdatePolicy()
            }
            return PlaylistUpdatePolicy(
                fields["channels"]?.takeIf { it in PlaylistUpdate.Channels.intervals } ?: 24,
                fields["guide"]?.takeIf { it in PlaylistUpdate.Guide.intervals } ?: 24,
                fields["channelsOnStart"] == 1, fields["guideOnStart"] == 1,
                fields["guideDays"]?.takeIf { it in guideDayOptions } ?: 0,
                fields["pastDays"]?.takeIf { it in pastDayOptions } ?: 0,
            )
        }
    }
}

// Automatic history keeps the native schedule as supplied. XMLTV previously
// used the longest archive in the lineup, which can also be zero days.
internal data class GuideRange(val ahead: Int = 0, val past: Int = 0) {
    fun window(now: Long, automaticPast: Int? = null) = GuideWindow(now, ahead, past.takeIf { it > 0 } ?: automaticPast)
}

internal class GuideWindow(private val now: Long, ahead: Int, past: Int?) {
    private val earliest = past?.let { now - it * 86_400L } ?: Long.MIN_VALUE
    private val limit = PlaylistUpdatePolicy.guideEnd(now, ahead)

    // Preserve a currently airing program even if its start precedes the cutoff.
    fun includes(start: Long, end: Long) = start < limit && (end > now || start >= earliest)

    fun filter(programs: List<GuideProgram>) =
        if (earliest == Long.MIN_VALUE && limit == Long.MAX_VALUE) programs
        else programs.filter { includes(it.start, it.end) }
}
