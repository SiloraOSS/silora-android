package org.siloserver.silo.common.livetv

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect

/** Local hints for the picker. Do not poll an account while browsing.
 * LiveMultiview rechecks readiness, resources and live usage at selection. */
fun MultiviewSources.sportsProblem(
    channel: LiveChannel,
    playing: List<LiveChannel>,
    replacing: ChannelKey? = null,
): MultiviewProblem? {
    val key = channel.playlist
    if (key !in sportsSources || provider(key) == null) return MultiviewProblem.OtherPlaylist
    if (replacing != null && playing.none { it.key == replacing }) return MultiviewProblem.NotReady
    val account = subscription(key)
    val same = playing.filter { it.playlist in sportsSources && subscription(it.playlist) == account }
    if (same.any { it.id == channel.id }) return MultiviewProblem.Duplicate
    val limit = cap(key) ?: return null
    val remaining = same.count { it.key != replacing }
    return XtreamConnections(limit, remaining).blocked(verified = null, local = remaining)
}

// Sports Guide re-matched the feed just before handing it to the picker.
// Hold that playlist's immutable inputs only through admission. The final
// check is constant-time, including for large catalogs and guide indexes.
fun MultiviewSources.sportsCheck(channel: LiveChannel, latest: () -> MultiviewSources): () -> Boolean {
    val key = channel.playlist
    val guide = sportsSources[key] ?: return { false }
    val catalog = guide.catalog ?: return { false }
    val schedules = guide.schedules
    val index = schedules.index
    val ids = schedules.lineupIds
    val titles = schedules.titles
    val enabled = schedules.enabledIds
    val assignments = schedules.currentAssignments
    val range = schedules.range
    return {
        latest().sportsSources[key] === guide && guide.catalog === catalog &&
            schedules.index === index && schedules.lineupIds === ids && schedules.titles === titles &&
            schedules.enabledIds === enabled && schedules.currentAssignments === assignments && schedules.range == range
    }
}

/** Keep the conditional preference read inside this composition group.
 * Short-circuiting a composable in front of the player can recreate its
 * view and reopen the stream. Hide outcomes until the profile is loaded. */
@Composable
fun MultiviewSources.hideSportsScores(active: Boolean = true, delayed: Boolean = false): Boolean {
    if (!active) return false
    if (delayed) return true
    val profile = sportsSources.values.firstOrNull()?.store?.sports
    LaunchedEffect(profile) { profile?.load() }
    return profile?.value?.hideScores != false
}

fun String.sportsDisplayText(hideScores: Boolean, fallback: String = ""): String =
    if (hideScores) sportsChannelLabel(fallback) else this

fun LiveChannel.sportsDisplayName(
    hideScores: Boolean,
    fallback: String,
    names: Map<String?, LiveNameOverrides> = emptyMap(),
): String = (names[playlist]?.channels?.get(id) ?: name).sportsDisplayText(hideScores, fallback)
