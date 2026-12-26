package org.siloserver.silo.tv.dvr

import android.content.Context
import android.content.SharedPreferences
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import org.koin.core.Koin
import org.siloserver.silo.common.livetv.LiveTvStore
import org.siloserver.silo.common.profiles.ProfileAwayTracker
import org.siloserver.silo.model.server.AccountEntry
import org.siloserver.silo.network.IdentityTransitionBarrier
import org.siloserver.silo.network.ServerRegistry
import org.siloserver.silo.network.TokenManager
import org.siloserver.silo.tv.data.preferences.LiveTvExperiment

internal class DvrSessions(
    private val koin: Koin,
    private val context: Context,
    private val repository: DvrRepository,
) {
    val registry: ServerRegistry by lazy { koin.get() }
    private val tokens: TokenManager by lazy { koin.get() }
    private val barrier: IdentityTransitionBarrier by lazy { koin.get() }
    private val live: LiveTvExperiment by lazy { koin.get() }
    val rewindFolder get() = live.guide.value.rewindFolder
    val enabled get() = live.enabled.value
    val selectionRequired by lazy { koin.get<ProfileAwayTracker>().selectionRequired }

    private class Grant(val owner: DvrOwner, val generation: Long)
    private class Match(val entry: AccountEntry, val requested: DvrOwner, val stored: DvrOwner, val hasNoPin: Boolean)
    private val unlocked = AtomicReference<Grant?>()
    @Volatile private var match: Match? = null

    private fun account(): AccountEntry? {
        if (!enabled || registry.stateLoadFailed) return null
        val active = registry.activeAccount.value ?: return null
        if (active.needsSignIn || active.serverId != registry.activeServerId.value ||
            active.localAccountId != registry.activeAccountId.value || active.profileId.isNullOrBlank()) return null
        // AndroidServerRegistry publishes accounts before activeAccount. A
        // /me backfill can be visible here one emission earlier, without a
        // profile change or a new login.
        val saved = registry.accounts.value.singleOrNull {
            it.localAccountId == active.localAccountId && it.serverId == active.serverId &&
                it.profileId == active.profileId && !it.needsSignIn
        } ?: return null
        if (!active.serverUserId.isNullOrBlank() && active.serverUserId != saved.serverUserId) return null
        if (saved.cachedProfiles.isNotEmpty() && saved.cachedProfiles.none { it.id == saved.profileId }) return null
        return saved
    }

    // An inactive profile has no credentials here. Don't spend a limited
    // idle wake on it ahead of a timer the selected profile can record.
    // Keep alarms through transient registry gaps and PIN prompts. This
    // selects candidates only. open() still checks the proof and tokens.
    fun forDispatch(owners: List<DvrOwner>): List<DvrOwner> {
        val active = account() ?: return owners
        val profile = active.profileId ?: return owners
        return owners.filter { it.matches(active, profile) && it.sameLogin(active) }
    }

    // A watch action may be queued behind a long guide update. Only revoke
    // the grant we just checked, never a newer foreground visit.
    private fun currentGrant(): Grant? {
        val grant = unlocked.get() ?: return null
        if (enabled && !selectionRequired.value && grant.generation == barrier.generation.value) return grant
        unlocked.compareAndSet(grant, null)
        return null
    }

    // Read the login after acquiring the repository lock. A stale refresh
    // queued behind a checkpoint cannot rebind a newer login's schedule.
    // This lookup is on IO and never grants access to a protected profile.
    fun resolve(store: LiveTvStore): DvrOwner? = synchronized(repository) {
        val active = account() ?: return null
        val profile = active.profileId ?: return null
        if (!store.identityCurrent ||
            !store.matchesOwner(active.serverId, active.localAccountId, profile)) return null
        repository.resolve(active, profile)
    }

    // Called on IO only by a foreground screen that already obtained this
    // generation's LiveTvStore. A profile picker never counts as a PIN proof.
    fun attach(store: LiveTvStore): DvrOwner? {
        currentGrant()
        val generation = barrier.generation.value
        if (selectionRequired.value) return null
        val owner = resolve(store) ?: return null
        val latest = account() ?: return null
        if (selectionRequired.value || !store.identityCurrent || generation != barrier.generation.value ||
            !owner.sameLogin(latest) || !owner.matches(latest, latest.profileId ?: return null)) return null
        unlocked.set(Grant(owner, generation))
        return owner
    }

    // Called by UI and recorder admission on Main. Identity comparisons are
    // cached by immutable registry snapshot; grant checks are always live.
    fun current(owner: DvrOwner): Boolean {
        val grant = currentGrant()
        val active = account() ?: return false
        val stored = repository.identity(owner)
        val cached = match
        val checked = if (cached != null && cached.entry === active && cached.requested === owner &&
            cached.stored === stored) cached else {
            val profile = active.profileId ?: return false
            if (stored != owner || !owner.sameLogin(active) || !stored.sameLogin(active) ||
                !stored.matches(active, profile)) return false
            Match(active, owner, stored, active.cachedProfiles.singleOrNull { it.id == profile }?.hasPin == false)
                .also { match = it }
        }
        return checked.hasNoPin || grant != null && grant.owner == owner &&
            grant.generation == barrier.generation.value && !selectionRequired.value
    }

    // A cold start needs an affirmative unprotected profile in the offline
    // cache. LiveTvStore.open verifies persistent credentials under the barrier.
    suspend fun open(owner: DvrOwner): LiveTvStore? {
        val generation = barrier.generation.value
        if (!current(owner)) return null
        val active = account() ?: return null
        val profile = active.profileId ?: return null
        val store = LiveTvStore.open(koin.get<SharedPreferences>(), context.filesDir, active, tokens, barrier,
            generation, live.legacyLiveHls, live.legacyGenreColors) ?: return null
        return store.takeIf {
            it.identityCurrent && current(owner) && it.matchesOwner(active.serverId, active.localAccountId, profile)
        }
    }

    suspend fun watch(action: suspend () -> Unit) {
        // Check the live grant independently of potentially slow database
        // cleanup. The action always reads the latest registry snapshot.
        combine(registry.accounts, registry.activeAccount, barrier.generation, live.enabled, selectionRequired) {
                _, _, _, _, _ ->
            currentGrant()
            Unit
        }.conflate().collect { action() }
    }
}
