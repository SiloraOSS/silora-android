package org.siloserver.silo.tv.dvr

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import org.koin.core.Koin
import org.siloserver.silo.common.livetv.LiveTvStore
import org.siloserver.silo.common.profiles.ProfileAwayTracker
import org.siloserver.silo.common.profiles.ProfileLaunchPreferences
import org.siloserver.silo.model.server.AccountEntry
import org.siloserver.silo.model.server.CachedProfile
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
    val generation get() = barrier.generation.value
    private val live: LiveTvExperiment by lazy { koin.get() }
    val rewindFolder get() = live.guide.value.rewindFolder
    val enabled get() = live.enabled.value
    val selectionRequired by lazy { koin.get<ProfileAwayTracker>().selectionRequired }
    private val launch by lazy { koin.get<ProfileLaunchPreferences>() }

    private data class Grant(val owner: DvrOwner, val generation: Long, val pinVerified: Boolean)
    private class Match(val entry: AccountEntry, val requested: DvrOwner, val stored: DvrOwner, val hasNoPin: Boolean)
    private val unlocked = MutableStateFlow<Grant?>(null)
    @Volatile private var match: Match? = null

    private fun account(requireSelection: Boolean = true): AccountEntry? {
        if (!enabled || registry.stateLoadFailed) return null
        val active = registry.activeAccount.value ?: return null
        if (active.needsSignIn || active.serverId != registry.activeServerId.value ||
            active.localAccountId != registry.activeAccountId.value || requireSelection && active.profileId.isNullOrBlank()) return null
        // AndroidServerRegistry publishes accounts before activeAccount. A
        // /me backfill can be visible here one emission earlier, without a
        // profile change or a new login.
        val saved = registry.accounts.value.singleOrNull {
            it.localAccountId == active.localAccountId && it.serverId == active.serverId &&
                (!requireSelection || it.profileId == active.profileId) && !it.needsSignIn
        } ?: return null
        if (!active.serverUserId.isNullOrBlank() && active.serverUserId != saved.serverUserId) return null
        if (requireSelection && saved.cachedProfiles.isNotEmpty() && saved.cachedProfiles.none { it.id == saved.profileId }) return null
        return saved
    }

    private fun profile(entry: AccountEntry, owner: DvrOwner): CachedProfile? {
        val stored = repository.identity(owner)
        if (stored != owner || !owner.sameLogin(entry) || !stored.sameLogin(entry) || !stored.belongsTo(entry)) return null
        return entry.cachedProfiles.singleOrNull { it.id.isNotBlank() && stored.matches(entry, it.id) }
    }

    fun pinProtected(owner: DvrOwner): Boolean {
        val active = account() ?: return false
        val selected = profile(active, owner) ?: return false
        return selected.id == active.profileId && selected.hasPin
    }

    fun unlockedPin(owner: DvrOwner) = pinProtected(owner) &&
        currentGrant()?.let { it.owner == owner && it.pinVerified } == true

    // Only a verified foreground selection can create the persistent recording
    // permission. No PIN, profile token or playlist credentials go into the DVR.
    suspend fun canEnableLockedRecording(owner: DvrOwner) =
        hasPinToken(owner, generation) && unlockedPin(owner)

    private suspend fun hasPinToken(owner: DvrOwner, generation: Long): Boolean {
        return barrier.withCurrentGeneration(generation) {
            val entry = account() ?: return@withCurrentGeneration false
            val scope = tokens.snapshotCurrentScope() ?: return@withCurrentGeneration false
            scope.serverId == entry.serverId && scope.accountId == entry.localAccountId &&
                scope.profileId == entry.profileId && !scope.profileToken.isNullOrBlank() &&
                scope.credentialGenerationId == null && !tokens.getAccessToken().isNullOrBlank() && pinProtected(owner)
        } == true
    }

    // Recorder access never authorizes browsing, playback or editing. The
    // profile picker clears the selected id temporarily within the same login.
    fun canRecord(owner: DvrOwner): Boolean {
        if (current(owner)) return true
        val entry = account(requireSelection = false) ?: return false
        val saved = profile(entry, owner) ?: return false
        return !saved.hasPin || repository.permitsLockedRecording(owner)
    }

    // A timed picker can lock while the TV sleeps. Do not schedule an
    // earlier, unusable alarm ahead of another profile's eligible timer.
    fun canWakeAt(owner: DvrOwner, start: Long): Boolean =
        !launch.state.value.requiresSelectionAfterBackground(start * 1000) ||
            !pinProtected(owner) || repository.permitsLockedRecording(owner)

    // IO only. Load the preference for PIN owners before admission can be
    // checked on the main thread. A selected but locked profile must not
    // consume a limited idle wake ahead of another owner's eligible timer.
    fun forDispatch(owners: List<DvrOwner>): List<DvrOwner> {
        val entry = account(requireSelection = false) ?: return emptyList()
        return owners.filter { owner ->
            val saved = profile(entry, owner)
            when {
                saved == null -> current(owner)
                !saved.hasPin -> true
                else -> repository.read(owner).settings.recordWhileLocked || unlockedPin(owner)
            }
        }
    }

    // A watch action may be queued behind a long guide update. Only revoke
    // the grant we just checked, never a newer foreground visit.
    private fun currentGrant(): Grant? {
        val grant = unlocked.value ?: return null
        if (enabled && !selectionRequired.value && grant.generation == barrier.generation.value &&
            !launch.requiresSelectionAfterBackground()) return grant
        unlocked.compareAndSet(grant, null)
        return null
    }

    // Called only after foreground navigation accepted an unlocked profile.
    // Re-arm its timers from Home without opening Live TV or creating a DB.
    suspend fun selected(generation: Long) {
        val entry = account() ?: return
        val id = entry.profileId ?: return
        if (entry.cachedProfiles.singleOrNull { it.id == id }?.hasPin != true) return
        val owner = repository.owners().singleOrNull { it.sameLogin(entry) && it.matches(entry, id) } ?: return
        if (hasPinToken(owner, generation) && generation == this.generation && !selectionRequired.value &&
            !launch.requiresSelectionAfterBackground() && pinProtected(owner)) {
            unlocked.value = Grant(owner, generation, true)
        }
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
    suspend fun attach(store: LiveTvStore): DvrOwner? {
        currentGrant()
        val generation = barrier.generation.value
        if (selectionRequired.value) return null
        val owner = resolve(store) ?: return null
        val pin = pinProtected(owner)
        if (pin && !hasPinToken(owner, generation)) return null
        val latest = account() ?: return null
        if (selectionRequired.value || !store.identityCurrent || generation != barrier.generation.value ||
            !owner.sameLogin(latest) || !owner.matches(latest, latest.profileId ?: return null)) return null
        if (pinProtected(owner) != pin || launch.requiresSelectionAfterBackground()) return null
        unlocked.value = Grant(owner, generation, pin)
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
            grant.generation == barrier.generation.value && !selectionRequired.value &&
            (grant.pinVerified || active.cachedProfiles.isEmpty())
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

    // IPTV playlists and guide caches belong to the signed-in account.
    // An unlocked PIN owner without background permission must still
    // match the exact foreground scope. Otherwise use the account alone.
    // A store with no viewer id cannot attach a DVR UI for either profile.
    suspend fun openForRecording(owner: DvrOwner): LiveTvStore? {
        val active = account(requireSelection = false) ?: return null
        if (profile(active, owner)?.hasPin == true) repository.read(owner)
        val generation = barrier.generation.value
        if (unlockedPin(owner) && !repository.permitsLockedRecording(owner)) {
            val selected = open(owner)
            if (generation != this.generation) throw CancellationException("Recording account changed")
            return selected
        }
        val result = barrier.withCurrentGeneration(generation) {
            val entry = account(requireSelection = false)
            val scope = tokens.snapshotCurrentScope()
            val store = if (entry != null && scope != null && canRecord(owner) &&
                scope.serverId == entry.serverId && scope.accountId == entry.localAccountId &&
                scope.credentialGenerationId == null && !tokens.getAccessToken().isNullOrBlank()
            ) LiveTvStore(koin.get<SharedPreferences>(), context.filesDir, entry.serverId, entry.localAccountId,
                profileId = "", barrier, generation, live.legacyLiveHls, live.legacyGenreColors)
            else null
            Result.success(store)
        } ?: throw CancellationException("Recording account changed")
        if (generation != barrier.generation.value) throw CancellationException("Recording account changed")
        return result.getOrThrow()?.takeIf { canRecord(owner) }
    }

    suspend fun watch(action: suspend () -> Unit) {
        // Check the live grant independently of potentially slow database
        // cleanup. The action always reads the latest registry snapshot.
        val access = combine(selectionRequired, launch.state, unlocked) { _, _, _ -> Unit }
        combine(registry.accounts, registry.activeAccount, barrier.generation, live.enabled, access) {
                _, _, _, _, _ ->
            currentGrant()
            Unit
        }.conflate().collect { action() }
    }
}
