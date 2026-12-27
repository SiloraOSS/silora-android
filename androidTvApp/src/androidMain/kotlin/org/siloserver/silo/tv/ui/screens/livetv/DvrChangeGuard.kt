package org.siloserver.silo.tv.ui.screens.livetv

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.siloserver.silo.common.livetv.LivePlaylist
import org.siloserver.silo.common.livetv.LiveTvStore
import org.siloserver.silo.model.server.AccountEntry
import org.siloserver.silo.tv.R
import org.siloserver.silo.tv.dvr.DvrImpact
import org.siloserver.silo.tv.dvr.DvrIssue
import org.siloserver.silo.tv.dvr.DvrOwner
import org.siloserver.silo.tv.dvr.DvrRuntime
import org.siloserver.silo.tv.dvr.impact
import org.siloserver.silo.tv.dvr.reschedule
import org.siloserver.silo.tv.dvr.suspendOwner

/** Include counts before enabling any destructive action. Never expose a different profile's titles. */
@Composable
internal fun DvrRemovalCheck(
    account: AccountEntry? = null,
    server: String? = null,
    profile: String? = null,
    content: @Composable (String?) -> Unit,
) {
    val runtime = enabledDvrRuntime()
    if (runtime == null) {
        content(null)
        return
    }
    val active by runtime.sessions.registry.activeAccount.collectAsStateWithLifecycle()
    val target = account ?: active
    val result by produceState<DvrImpact?>(null, target?.localAccountId, server, profile) {
        value = withContext(Dispatchers.IO) {
            try {
                val key = server?.let(DvrOwner::serverKey)
                runtime.impact({ owner ->
                    when {
                        key != null -> key == owner.server
                        target == null -> false
                        profile != null -> owner.matches(target, profile)
                        else -> owner.belongsTo(target)
                    }
                })
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                // A damaged index must not trap the device in the current login.
                DvrImpact(-1, 0, 0)
            }
        }
    }
    val impact = result ?: return
    content(when {
        impact.pending < 0 -> stringResource(R.string.dvr_impact_unknown)
        impact.any -> stringResource(R.string.dvr_impact_remove, impact.pending, impact.active, impact.rules)
        else -> null
    })
}

/** The same account can have schedules from several profiles. Pause *only* its matching
 * source and keep saved files. A password change uses the same lineup key. */
internal class DvrChangeGuard {
    class Prompt(val impact: DvrImpact, val answer: CompletableDeferred<Boolean>)
    var prompt by mutableStateOf<Prompt?>(null)
        private set

    suspend fun approve(store: LiveTvStore? = null, playlist: LivePlaylist? = null): Boolean {
        val runtime = DvrRuntime.current ?: return true
        val account = runtime.sessions.registry.activeAccount.value
        val profile = account?.profileId
        fun valid() = store == null || (store.identityCurrent && account != null && profile != null &&
            store.matchesOwner(account.serverId, account.localAccountId, profile))
        if (!valid() || prompt != null) return false
        val wasEnabled = runtime.recordingsEnabled.value
        val match: (DvrOwner) -> Boolean = { store == null || account != null && it.belongsTo(account) }
        val key = playlist?.key
        try {
            val initial = runtime.serialize { impact(match, key) }
            // With recording off there is no work to interrupt or announce. Still
            // revoke removed sources so their timers cannot run on re-enable.
            if (wasEnabled && initial.any) {
                val decision = Prompt(initial, CompletableDeferred())
                prompt = decision
                try {
                    if (!decision.answer.await()) return false
                } finally {
                    prompt = null
                }
            }
            val cleared = runtime.serialize {
                if (!valid() || recordingsEnabled.value != wasEnabled) return@serialize false
                val latest = impact(match, key)
                // Do not stop a recording that wasn't included in the confirmation.
                if (latest.active > initial.active || latest.pending > initial.pending || latest.rules > initial.rules) {
                    return@serialize false
                }
                if (latest.any) {
                    val issue = if (key == null) DvrIssue.Authorization else DvrIssue.Source
                    repository.owners().filter(match).forEach { suspendOwner(it, issue, key) }
                    if (wasEnabled) reschedule()
                }
                true
            }
            if (!cleared) throw IOException()
            if (wasEnabled && initial.active > 0) {
                val finalized = withTimeoutOrNull(10_000L) {
                    while (runtime.serialize { impact(match, key).active > 0 }) delay(100)
                    true
                }
                if (finalized != true) throw IOException()
            }
            return valid()
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            throw IOException(error)
        }
    }
}

@Composable
internal fun rememberDvrChangeGuard(): DvrChangeGuard {
    val guard = remember { DvrChangeGuard() }
    guard.prompt?.let { prompt ->
        if (enabledDvrRuntime() == null) {
            SideEffect { prompt.answer.complete(false) }
            return@let
        }
        val impact = prompt.impact
        DvrConfirm(
            stringResource(if (impact.active > 0) R.string.dvr_stop_and_pause else R.string.dvr_pause_timers),
            stringResource(R.string.dvr_impact_source, impact.pending, impact.active, impact.rules),
            { prompt.answer.complete(false) },
            { prompt.answer.complete(true) },
        )
    }
    return guard
}
