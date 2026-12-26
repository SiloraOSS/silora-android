package org.siloserver.silo.common.livetv

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import org.siloserver.silo.common.R

@Serializable
enum class LocalAffiliates(val label: Int) {
    Collapsed(R.string.sports_affiliates_collapsed),
    ShowAtEnd(R.string.sports_affiliates_show),
    Hide(R.string.sports_affiliates_hide),
}

@Serializable
enum class SportsChannelSort(val label: Int) {
    Default(R.string.sports_sort_default),
    ByPlaylist(R.string.sports_sort_playlist),
}

@Serializable
enum class SportsMatching(val label: Int, val description: Int) {
    Strict(R.string.sports_matching_strict, R.string.sports_matching_strict_description),
    Flexible(R.string.sports_matching_flexible, R.string.sports_matching_flexible_description),
    Relaxed(R.string.sports_matching_relaxed, R.string.sports_matching_relaxed_description),
    Aggressive(R.string.sports_matching_aggressive, R.string.sports_matching_aggressive_description),
}

@Serializable
data class SportsFavorite(val key: String, val name: String, val category: String, val fighter: Boolean)

@Serializable
internal data class SportsPreferences(
    val hideScores: Boolean = false,
    val channelsOnly: Boolean = true,
    val favorites: List<SportsFavorite> = emptyList(),
    val localAffiliates: LocalAffiliates = LocalAffiliates.Collapsed,
    val channelSort: SportsChannelSort = SportsChannelSort.Default,
    val showGameClock: Boolean = false,
    val channelMatching: SportsMatching = SportsMatching.Strict,
    val includeHiddenChannels: Boolean = false,
) {
    fun excludes(key: ChannelKey, hidden: Set<ChannelKey>) = !includeHiddenChannels && key in hidden

    fun toggle(person: SportsFavorite): SportsPreferences {
        val others = favorites.filterNot { it.key == person.key }
        return copy(favorites = if (others.size != favorites.size) others else favorites + person)
    }
}

// One holder per signed-in LiveTvStore. The player and both Multiview pickers
// see changes immediately. Only a pending local preference write survives Back.
internal class SportsProfile(private val store: LiveTvStore) {
    private val writes = Mutex()
    var value by mutableStateOf<SportsPreferences?>(null)
        private set
    var failed by mutableStateOf(false)
        private set

    suspend fun load() = writes.withLock {
        if (value == null) {
            try {
                val saved = store.readSports()
                value = saved.copy(favorites = saved.favorites.map {
                    if (it.fighter) it.copy(name = it.name.fighterDisplayName()) else it
                })
                failed = false
            } catch (_: IOException) {
                failed = true
            }
        }
    }

    fun change(scope: CoroutineScope, update: (SportsPreferences) -> SportsPreferences) {
        val next = update(value ?: return)
        value = next
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            // Serialize rapid changes. LiveTvStore checks the identity generation
            // again under the sign-out barrier so an old profile cannot write later.
            withContext(NonCancellable) {
                writes.withLock {
                    try {
                        store.saveSports(next)
                        failed = false
                    } catch (_: IOException) {
                        failed = true
                    }
                }
            }
        }
    }
}

// A team playing in its domestic league and the Champions League has one ID.
// Other scopes deliberately distinguish sports, college programs and genders.
private val soccer = setOf("EPL", "LALIGA", "BUNDESLIGA", "SERIEA", "LIGUE1", "MLS", "LIGAMX", "UCL")

internal fun SportsEvent.favoriteOptions(): List<SportsFavorite> {
    if (local) return emptyList()
    val group = when {
        isFight -> "fighter"
        league in soccer -> "soccer"
        else -> league
    }
    val category = sportsLeagues[league]?.name ?: league
    val people = if (isFight) {
        // Some feeds list winners first, including in a completed card's fighter picker.
        bouts.filter { it.onCard }.flatMap { listOf(it.first, it.second) }.sortedBy { it.name.fighterDisplayName() }
    } else listOfNotNull(home, away)
    return people.mapNotNull {
        val id = it.id?.trim()?.takeIf { id -> id.length in 1..128 && id != "0" } ?: return@mapNotNull null
        val name = if (isFight) it.name.fighterDisplayName() else it.name
        if (name.isBlank() || name.length > 160 || sportsOutcome(name)) return@mapNotNull null
        SportsFavorite("$group:$id", name, category, isFight)
    }.distinctBy { it.key }
}
