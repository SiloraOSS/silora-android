package org.siloserver.silo.tv.dvr

import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Test
import org.siloserver.silo.common.livetv.ChannelKey
import org.siloserver.silo.common.livetv.LivePlaylist
import org.siloserver.silo.common.livetv.LiveTransport
import org.siloserver.silo.common.livetv.ProviderLogin
import org.siloserver.silo.common.livetv.XtreamConnections
import org.siloserver.silo.common.livetv.XtreamProvider
import org.siloserver.silo.tv.dvr.DvrDecision.Acquired
import org.siloserver.silo.tv.dvr.DvrDecision.Declined
import org.siloserver.silo.tv.dvr.DvrDecision.Full
import org.siloserver.silo.tv.dvr.DvrDecision.Released
import org.siloserver.silo.tv.dvr.DvrDecision.Warn
import org.siloserver.silo.tv.dvr.DvrViewing.Kind

class DvrConnectionsTest {
    private val owner = DvrOwner("server", "account", "owner")
    private val guest = owner.copy(key = "guest")
    private var now = 1_800_000_000L
    private val connections = DvrConnections { now }
    private val login = ProviderLogin("https://fixture.example", "subscriber", "fixture")
    private val lineup = LivePlaylist(login, "Lineup")
    private val source = source(lineup)
    private val one = XtreamConnections(1, 1)
    private val two = XtreamConnections(2, 1)
    private val first = airing(1)
    private val second = airing(2)
    private var viewers = emptyList<DvrViewing>()
    private val released = mutableListOf<Pair<Kind, ChannelKey>>()
    private val handedOff = mutableListOf<DvrTicket?>()

    private fun source(playlist: LivePlaylist, all: List<LivePlaylist> = listOf(playlist), cap: Int? = null) =
        requireNotNull(DvrSource.resolve(all, DvrChannel(playlist.key, 1, "Station", playlist.name), cap))

    private fun accountSource(reply: (Interceptor.Chain) -> String): DvrSource {
        val http = OkHttpClient.Builder().readTimeout(5, TimeUnit.SECONDS).addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200)
                .message("Fixture").body(reply(chain).toResponseBody()).build()
        }.build()
        val provider = XtreamProvider(login.address, login.username, login.password, http)
        return DvrSource(lineup, provider, setOf(lineup.key), verified = null, known = null)
    }

    private fun airing(id: Long, from: DvrSource = source, start: Long = now): DvrAiring {
        val channel = DvrChannel(from.playlist.key, id, "Station", from.playlist.name)
        return DvrAiring(DvrProgram(channel, start, start + 600, "Show"), DvrDestination(), now)
    }

    private fun stream(
        id: Long,
        kind: Kind = Kind.Primary,
        from: DvrSource = source,
        cap: Int? = null,
        live: Boolean = true,
        pending: Boolean = false,
        viewer: DvrOwner? = owner,
    ): DvrViewing {
        val key = ChannelKey(from.playlist.key, id)
        return DvrViewing(viewer, key, from.provider, cap, kind, live, pending, "Station $id") {
            released.add(kind to key)
            handedOff.add(it)
        }
    }

    private fun watch(vararg streams: DvrViewing) = connections.track { viewers }.also { viewers = streams.toList() }
    private fun reserve(row: DvrAiring, counts: XtreamConnections = one, from: DvrSource = source,
        mayRelease: Boolean = true) = connections.reserve(owner, row, from, counts, mayRelease)
    private fun warn(row: DvrAiring = first, counts: XtreamConnections = one, from: DvrSource = source) =
        connections.warn(owner, row, from, counts, now)
    private fun notice() = assertNotNull(connections.warning.value)
    private fun DvrAiring.reconnecting() = copy(status = DvrStatus.Reconnecting, issue = DvrIssue.Network)

    @Test fun dvrChecksFreshUsageWithALongerReadTimeoutWithoutChangingOtherRequests() = runBlocking {
        val requests = mutableListOf<Pair<Int, Boolean>>()
        val account = accountSource { chain ->
            val cache = chain.request().cacheControl
            requests.add(chain.readTimeoutMillis() to (cache.noCache && cache.noStore))
            """{"user_info":{"auth":1,"max_connections":3,"active_cons":${requests.size}}}"""
        }
        assertEquals(XtreamConnections(3, 1), account.usage())
        assertEquals(XtreamConnections(3, 2), account.usage())
        assertEquals(XtreamConnections(3, 3), account.provider.connections())
        assertEquals(listOf(20_000 to true, 20_000 to true, 5_000 to true), requests)
    }

    @Test fun accountCheckFailuresStayDistinctFromAStalledMediaStream() = runBlocking {
        val rejected = accountSource { """{"user_info":{"auth":0}}""" }
        val unsupported = accountSource { """{"user_info":{"auth":1,"allowed_output_formats":["m3u8"]}}""" }
        val slow = accountSource { throw SocketTimeoutException() }
        assertEquals(DvrIssue.Login, assertFailsWith<DvrFailure> { rejected.usage() }.issue)
        assertEquals(DvrIssue.Unsupported, assertFailsWith<DvrFailure> { unsupported.usage() }.issue)
        assertEquals(DvrIssue.ProviderCheck, assertFailsWith<DvrFailure> { slow.usage() }.issue)
    }

    @Test fun emptyViewingLibraryStillGetsAGenericWarningAtSixtySeconds() = runBlocking {
        val channel = stream(1, viewer = guest)
        watch(channel)
        val row = airing(1, start = now + 60)
        val future = airing(2, start = now + 61)
        val mine = DvrLibrary(airings = listOf(future, row))
        val aliases = DvrSource.aliases(listOf(lineup))
        val foreground = Thread.currentThread()
        assertTrue(connections.warnUpcoming(aliases, {
            assertTrue(Thread.currentThread() !== foreground)
            mapOf(guest to DvrLibrary(), owner to mine)
        }) { profile, next ->
            assertEquals(owner, profile)
            assertEquals(row, next)
            source to one
        })
        val warning = notice()
        assertEquals(row.start, warning.until)
        assertEquals(row.ticket, warning.ticket)
        assertNull(warning.multiviewChannel)
        assertTrue(connections.presentedTo(warning, guest))
        assertFalse(connections.canManage(warning, guest))
        assertFalse(connections.presentedTo(warning, owner))
        assertFalse(connections.canManage(warning, owner))
        connections.answer(warning, owner)
        assertSame(warning, notice())
        connections.answer(warning, guest)
        assertNull(connections.warning.value)
        now = row.start
        assertEquals(Released, reserve(row))
        assertEquals(listOf(Kind.Primary to channel.channel), released)
        assertNull(handedOff.single())
    }

    @Test fun warningsAcrossOwnersUseOnePriorityOrderAndRetireWhenEligibilityChanges() = runBlocking {
        watch(stream(3, viewer = guest))
        val first = airing(1, start = now + 20)
        val second = airing(2, start = now + 30)
        val aliases = DvrSource.aliases(listOf(lineup))
        var libraries = mapOf(guest to DvrLibrary(airings = listOf(second)), owner to DvrLibrary(airings = listOf(first)))
        suspend fun poll() = connections.warnUpcoming(aliases, { libraries }) { _, _ -> source to one }
        assertTrue(poll())
        val initial = notice()
        assertEquals(first.ticket, initial.ticket)
        assertFalse(connections.canManage(initial, guest))
        libraries = libraries - owner
        assertTrue(poll())
        val current = notice()
        assertEquals(second.ticket, current.ticket)
        assertTrue(connections.canManage(current, guest))
        connections.answer(initial, guest)
        assertSame(current, notice())
        libraries = emptyMap()
        assertFalse(poll())
        assertNull(connections.warning.value)
    }

    @Test fun separateProfilesOnTheSameLiveChannelUseSeparateReadersWhenThereIsRoom() {
        val viewer = stream(1, viewer = guest)
        watch(viewer)
        warn(counts = two)
        assertNull(connections.warning.value)
        assertEquals(Acquired, reserve(first, two))
        assertTrue(connections.suspendForRetry(first.ticket))
        assertEquals(Full, reserve(first.reconnecting(), two.copy(active = 2), mayRelease = false))
        assertEquals(Acquired, reserve(first.reconnecting(), two, mayRelease = false))
        assertTrue(released.isEmpty())
        viewers = emptyList()
        assertTrue(connections.canTune(viewer.channel, source.provider, 2, counts = two, owner = guest))
        assertFalse(connections.canTune(viewer.channel, source.provider, 2, counts = two, owner = owner))
        assertFalse(connections.canTune(viewer.channel, source.provider, 1, counts = one, owner = guest))
    }

    @Test fun aLateGenericAcknowledgementCannotCutShortTheWaitOrSwitchAfterCapacityFrees() {
        watch(stream(1, viewer = guest))
        assertEquals(Warn, reserve(first))
        val initial = notice()
        connections.answer(initial, guest)
        now = initial.until - 1
        assertEquals(Warn, reserve(first))
        now++
        assertEquals(Acquired, reserve(first, two))
        assertTrue(released.isEmpty())
        assertNull(connections.warning.value)
    }

    @Test fun aProfileChangeInvalidatesTheDialogAndAnEarlierRecordNowSwitchApproval() {
        watch(stream(1))
        warn()
        val former = notice()
        assertTrue(connections.canManage(former, owner))
        viewers = listOf(stream(1, viewer = guest))
        assertFalse(connections.presentedTo(former, owner))
        assertFalse(connections.canManage(former, guest))
        connections.answer(former, owner)
        assertEquals(Warn, reserve(first))
        val fresh = notice()
        assertTrue(fresh.sequence > former.sequence)
        assertTrue(connections.presentedTo(fresh, guest))
        assertFalse(connections.canManage(fresh, guest))
        val manual = second.copy(immediate = true, allowSwitch = true)
        assertEquals(DvrAdmission(false, true), connections.admission(source, one, manual, owner))
        assertEquals(Declined, reserve(manual))
        assertTrue(released.isEmpty())
        now = fresh.until
        assertEquals(Released, reserve(first))
        assertNull(handedOff.single())
    }

    @Test fun pendingTileCreditAndRecordingNavigationBelongToTheViewingSession() {
        val counts = XtreamConnections(3, 2)
        assertEquals(Acquired, reserve(first, counts.copy(active = 0)))
        val pending = stream(3, Kind.Tile, pending = true, viewer = guest)
        watch(stream(2, viewer = guest), pending)
        fun admits(profile: DvrOwner?) = connections.canTune(pending.channel, source.provider, 3,
            addingTile = true, counts = counts, owner = profile)
        assertTrue(admits(guest))
        assertFalse(admits(owner))
        assertFalse(admits(null))
        connections.relinquish(first.ticket)
        viewers = listOf(stream(1))
        assertEquals(Released, reserve(first.copy(immediate = true)))
        assertEquals(first.ticket, handedOff.single())
    }

    @Test fun anUnattachedPlayerCannotLoseItsStreamBeforeTheViewerCanSeeAWarning() = runBlocking {
        watch(stream(1, viewer = null))
        assertFalse(connections.warnUpcoming(emptyMap(), { error("No attached viewer") }) { _, _ -> error("No probe") })
        warn()
        assertNull(connections.warning.value)
        assertEquals(Full, reserve(first))
        assertTrue(released.isEmpty())
        viewers = listOf(stream(1, Kind.Preview, viewer = guest))
        assertEquals(Warn, reserve(first))
        val preview = notice()
        assertTrue(connections.presentedTo(preview, guest))
        assertFalse(connections.canManage(preview, guest))
        viewers = listOf(stream(1, viewer = guest))
        now = preview.until
        assertEquals(Warn, reserve(first))
        assertTrue(notice().until > now)
        assertTrue(released.isEmpty())
    }

    @Test fun aReplacementLoginCannotActOnAnOldProfilesSameKeyOrReceiveItsFile() {
        val old = DvrOwner("server", "account", "owner", "old")
        val replacement = DvrOwner("server", "account", "owner", "new")
        watch(stream(1, viewer = old))
        connections.warn(old, first, source, one, now)
        val original = notice()
        assertTrue(connections.canManage(original, old))
        viewers = listOf(stream(1, viewer = replacement))
        assertFalse(connections.canManage(original, replacement))
        connections.answer(original, replacement)
        assertEquals(Full, connections.reserve(old, first, source, one, true))
        assertNull(connections.warning.value)
        now = original.until
        assertEquals(Full, connections.reserve(old, first, source, one, true))
        assertTrue(handedOff.isEmpty())
    }

    @Test fun aMultiviewWarningIdentifiesOnlyTheAffectedChannelForItsOwner() {
        val other = source(lineup.copy(login = login.copy(username = "separate")))
        watch(stream(2), stream(3, Kind.Tile))
        warn(counts = XtreamConnections(2, 2))
        assertEquals("Station 3", notice().multiviewChannel)
        viewers = listOf(stream(2), stream(3, Kind.Tile, other))
        warn()
        assertEquals("Station 2", notice().multiviewChannel)
        connections.warn(DvrOwner("server", "account", "guest"), first, source, one, now)
        assertNull(notice().multiviewChannel)
        viewers = listOf(stream(2))
        warn()
        assertNull(notice().multiviewChannel)
    }

    @Test fun anUnrelatedTimerAndAFailedCheckCannotMaskTheAdvanceWarning() = runBlocking {
        val other = lineup.copy(login = login.copy(username = "unrelated"))
        val alias = lineup.copy(login = login.copy(address = "https://mirror.example"))
        val playlists = listOf(lineup, other, alias)
        val groups = DvrSource.aliases(playlists)
        val related = source(alias, playlists)
        val unrelated = airing(3, source(other, playlists), now + 10)
        val offline = airing(4, source, now + 20)
        val conflicting = airing(5, related, now + 30)
        watch(stream(1))
        val checked = mutableListOf<String>()
        val state = DvrLibrary(airings = listOf(conflicting, unrelated, offline))
        assertTrue(connections.warnUpcoming(groups, { mapOf(owner to state) }) { profile, row ->
            assertEquals(owner, profile)
            checked.add(row.id)
            if (row == offline) null else related to one
        })
        assertEquals(listOf(offline.id, conflicting.id), checked)
        assertEquals(conflicting.ticket, notice().ticket)
        assertEquals(conflicting.start, notice().until)
        val changed = state.copy(airings = listOf(unrelated))
        assertFalse(connections.warnUpcoming(groups, { mapOf(owner to changed) }) { _, _ -> error("Unrelated provider") })
        assertNull(connections.warning.value)
    }

    @Test fun hlsInspectsOnlyAnImminentHandoffAndRechecksCapacityBeforeRelease() {
        val hls = first.copy(program = first.program.copy(channel = first.channel.copy(hls = true)))
        assertEquals(Full, reserve(hls))
        watch(stream(2))
        assertEquals(Warn, reserve(hls))
        assertEquals(Warn, reserve(hls))
        assertTrue(released.isEmpty())
        connections.answer(notice(), owner)
        assertEquals(DvrDecision.CheckHls, reserve(hls))
        assertTrue(released.isEmpty())
        assertEquals(Acquired, connections.reserve(owner, hls, source, two, mayRelease = true, hlsChecked = true))
        assertTrue(released.isEmpty())
        connections.relinquish(hls.ticket)
        viewers = listOf(stream(1, Kind.Preview))
        assertEquals(DvrDecision.CheckHls, reserve(hls))
        assertTrue(released.isEmpty())
        assertEquals(Released, connections.reserve(owner, hls, source, one, mayRelease = true, hlsChecked = true))
        assertEquals(Kind.Preview, released.single().first)
    }

    @Test fun onlyRelatedFinalReleasesShortenTheWaitAndNeverGrantCapacity() {
        val empty = one.copy(active = 0)
        val alias = source(lineup.copy(login = login.copy(address = "https://mirror.example")))
        val other = source(lineup.copy(login = login.copy(username = "other")))
        assertNull(connections.watchRelease(source))
        assertEquals(Acquired, reserve(first, empty))
        assertEquals(Full, reserve(second, one))
        val released = assertNotNull(connections.watchRelease(alias))
        assertNull(connections.watchRelease(other))
        val independent = airing(2, other)
        assertEquals(Acquired, reserve(independent, empty, other))
        connections.relinquish(independent.ticket)
        assertFalse(released())
        assertTrue(connections.suspendForRetry(first.ticket))
        assertEquals(Acquired, reserve(first.reconnecting(), empty, mayRelease = false))
        connections.relinquish(first.ticket.copy(revision = first.revision + 1))
        assertFalse(released())
        connections.relinquish(first.ticket)
        assertTrue(released())
        val mirror = source(alias.playlist, listOf(alias.playlist, lineup))
        assertTrue(connections.justReleased(mirror))
        assertEquals(Full, reserve(second, one))
        now += 2
        assertFalse(connections.justReleased(mirror))
        assertEquals(Full, reserve(second, one))
        assertEquals(Acquired, reserve(second, empty))
    }

    @Test fun networkBackoffProtectsTheLastLocalSlotUntilCompletionOrCancellation() {
        val empty = one.copy(active = 0)
        assertEquals(Acquired, reserve(first, empty))
        assertTrue(connections.suspendForRetry(first.ticket))
        val next = stream(3, kind = Kind.Tile, pending = true)
        assertTrue(connections.hasWriter(next.channel, source.provider))
        assertFalse(connections.canTune(next.channel, source.provider, 1, counts = empty))
        assertFalse(connections.canTune(next.channel, source.provider, 1, live = false, counts = empty))
        watch(next)
        assertFalse(connections.canTune(next.channel, source.provider, 1, addingTile = true, counts = empty))
        viewers = emptyList()
        warn(second, empty)
        assertNull(connections.warning.value)
        assertEquals(Full, reserve(second, empty))
        viewers = listOf(next)
        assertEquals(Acquired, reserve(first.reconnecting(), empty, mayRelease = false))
        assertFalse(connections.canTune(next.channel, source.provider, 1, addingTile = true, counts = empty))
        viewers = emptyList()
        assertEquals(Full, reserve(second, empty))
        assertTrue(connections.suspendForRetry(first.ticket))
        connections.relinquish(first.ticket)
        assertFalse(connections.hasWriter(next.channel, source.provider))
        assertEquals(Acquired, reserve(second, empty))
        assertTrue(released.isEmpty())
    }

    @Test fun freshRetryCountsReplaceDisplayFallbackButStillRespectVerifiedLimits() {
        val missing = XtreamConnections(null, null)
        val old = source(lineup, cap = 1)
        assertEquals(Acquired, reserve(first, missing, old))
        assertTrue(connections.suspendForRetry(first.ticket))
        assertEquals(Acquired, reserve(first.reconnecting(), two, old, mayRelease = false))
        connections.relinquish(first.ticket)
        val verified = source(lineup.copy(verifiedConnections = 1), cap = 2)
        assertEquals(Acquired, reserve(first, missing, verified))
        assertTrue(connections.suspendForRetry(first.ticket))
        assertEquals(Full, reserve(first.reconnecting(), two, verified, mayRelease = false))
        assertEquals(Acquired, reserve(first.reconnecting(), two.copy(active = 0), verified, mayRelease = false))
    }

    @Test fun retryNeverCountsAClosedSocketAsOpenOrInterruptsAReaderToResume() {
        assertEquals(Acquired, reserve(first, two.copy(active = 0)))
        assertTrue(connections.suspendForRetry(first.ticket))
        val retry = first.reconnecting()
        watch(stream(3))
        // The local viewer accounts for one reported socket. The other may
        // be an external device or the provider's lagging closure count.
        assertEquals(Full, reserve(retry, two.copy(active = 2), mayRelease = false))
        assertEquals(Full, reserve(retry, XtreamConnections(null, null), mayRelease = false))
        viewers = listOf(stream(1))
        assertEquals(Full, reserve(retry, two, mayRelease = false))
        viewers = listOf(stream(3))
        assertEquals(Acquired, reserve(retry, two, mayRelease = false))
        assertNull(connections.warning.value)
        assertTrue(released.isEmpty())
    }

    @Test fun retriesShareARealSpareSlotAcrossAliasesWithoutGivingUpTheirOwn() {
        val mirror = source(lineup.copy(login = login.copy(address = "https://mirror.example")))
        val other = source(lineup.copy(login = login.copy(username = "other")))
        val empty = two.copy(active = 0)
        val viewer = stream(3, from = mirror)
        assertEquals(Acquired, reserve(first, empty))
        assertTrue(connections.suspendForRetry(first.ticket))
        assertTrue(connections.hasWriter(viewer.channel, mirror.provider))
        assertFalse(connections.canTune(viewer.channel, mirror.provider, 2, counts = two))
        assertTrue(connections.canTune(viewer.channel, mirror.provider, 2, counts = empty))
        assertEquals(Acquired, reserve(airing(2, mirror), empty, mirror))
        assertEquals(Full, reserve(airing(3, mirror), two, mirror))
        assertFalse(connections.canTune(viewer.channel, mirror.provider, 2, counts = two))
        assertEquals(Acquired, reserve(airing(4, other), one.copy(active = 0), other))
        assertEquals(Acquired, reserve(first.reconnecting(), two, mayRelease = false))
    }

    @Test fun simultaneousDisconnectsUseTheFirstFreeSocketOnlyOnceWhenAnExternalViewerJoins() {
        assertEquals(Acquired, reserve(first, two.copy(active = 0)))
        assertEquals(Acquired, reserve(second, two))
        assertTrue(connections.suspendForRetry(first.ticket))
        assertTrue(connections.suspendForRetry(second.ticket))
        now += 30
        assertEquals(Acquired, reserve(first.reconnecting(), two, mayRelease = false))
        assertEquals(Full, reserve(second.reconnecting(), two, mayRelease = false))
        assertEquals(Full, reserve(second.reconnecting(), two.copy(active = 2), mayRelease = false))
        assertEquals(Full, reserve(airing(3), two))
        now += 30
        assertEquals(Acquired, reserve(second.reconnecting(), two, mayRelease = false))
    }

    @Test fun onlyTheExactSuspendedNetworkWriterCanReopenItsLease() {
        val empty = one.copy(active = 0)
        val retry = first.reconnecting()
        val revised = retry.copy(revision = retry.revision + 1)
        val other = source(lineup.copy(login = login.copy(username = "other")))
        assertEquals(Acquired, reserve(first, empty))
        assertFalse(connections.suspendForRetry(revised.ticket))
        assertTrue(connections.suspendForRetry(first.ticket))
        connections.relinquish(revised.ticket)
        assertEquals(Declined, reserve(retry, empty, mayRelease = true))
        assertEquals(Declined, connections.reserve(owner.copy(key = "other"), retry, source, empty, false))
        assertEquals(Declined, reserve(retry, empty, other, mayRelease = false))
        for (stale in listOf(first, revised, retry.copy(program = second.program),
            retry.copy(issue = DvrIssue.Source), retry.copy(status = DvrStatus.Finishing))) {
            assertEquals(Declined, reserve(stale, empty, mayRelease = false))
        }
        assertEquals(Full, reserve(second, empty))
        assertEquals(Full, reserve(retry, one, mayRelease = false))
        connections.relinquish(first.ticket)
        assertFalse(connections.suspendForRetry(first.ticket))
        assertEquals(Declined, reserve(retry, empty, mayRelease = false))
        assertEquals(Acquired, reserve(second, empty))
        assertTrue(released.isEmpty())
    }

    @Test fun staleCountDoesNotEraseTheOutsideViewerOnAConcurrentStart() {
        assertEquals(Acquired, reserve(first, two))
        assertTrue(connections.conflicts(source, two))
        assertEquals(Full, reserve(second, two))
        assertEquals(Full, reserve(second, two.copy(active = 0)))
        assertEquals(Full, reserve(second, two.copy(active = 2)))
        val key = stream(3).channel
        assertFalse(connections.canTune(key, source.provider, 2, counts = two))
        now += 30
        assertFalse(connections.canTune(key, source.provider, 2, counts = two.copy(active = 2)))
        // A contradictory total below even the local writer still cannot
        // prove that the outside device has disconnected.
        assertFalse(connections.canTune(key, source.provider, 2, counts = two.copy(active = 0)))
        assertTrue(connections.canTune(key, source.provider, 2, counts = two))
        assertEquals(Acquired, reserve(second, two))
        assertFalse(connections.canTune(key, source.provider, 2))
    }

    @Test fun localReservationsCountOnceAcrossZeroLaggedAndUpToDateTotals() {
        assertEquals(Acquired, reserve(first, two.copy(active = 0)))
        assertFalse(connections.conflicts(source, two))
        assertEquals(Acquired, reserve(second, two))
        assertEquals(Full, reserve(airing(3), two.copy(active = 0)))
        assertEquals(Full, reserve(airing(3), two.copy(active = 2)))
        connections.relinquish(first.ticket)
        assertEquals(Acquired, reserve(airing(3), two))
    }

    @Test fun missingCountsRequireVerificationAndTransientMissingCountsCanRecover() {
        val missing = XtreamConnections(null, null)
        assertEquals(Acquired, reserve(first, missing))
        assertEquals(Full, reserve(second, missing))
        assertEquals(Full, reserve(second, two.copy(active = null)))
        assertEquals(Acquired, reserve(second, two))
        connections.relinquish(first.ticket)
        connections.relinquish(second.ticket)
        val cached = source(lineup, cap = 3)
        assertEquals(Full, reserve(first, XtreamConnections(null, 1), cached))
        val verified = source(lineup.copy(verifiedConnections = 2))
        assertEquals(Acquired, reserve(first, missing, verified))
        assertEquals(Acquired, reserve(second, missing, verified))
        assertEquals(Full, reserve(airing(3), missing, verified))
    }

    @Test fun currentCapacitySupersedesHistoricalSubscriptionDetailsButKeepsVerifiedCaps() {
        val old = source(lineup, cap = 1)
        val busy = XtreamConnections(2, 2)
        watch(stream(3, from = old))
        connections.warn(owner, first, old, busy, now)
        notice()
        connections.warn(owner, first, old, two, now)
        assertNull(connections.warning.value)
        assertEquals(Acquired, reserve(first, two, old))
        assertTrue(released.isEmpty())
        connections.relinquish(first.ticket)
        val verified = source(lineup.copy(verifiedConnections = 1), cap = 2)
        assertEquals(Warn, reserve(first, two, verified))
        assertTrue(released.isEmpty())
        assertEquals(1, old.limit(XtreamConnections(null, 1)))
    }

    @Test fun aliasChainUsesLowestCapEvenWhenTheMirrorAndOriginalDoNotMatchDirectly() {
        val bridge = lineup.copy(login = login.copy(password = "rotated"))
        // Different hosts, same new login as the bridge. Password-only
        // rotations keep a lineup key, so use a second port for the bridge.
        val mirror = lineup.copy(login = bridge.login.copy(address = "https://mirror.example"), verifiedConnections = 2)
        val aliases = listOf(lineup.copy(verifiedConnections = 5),
            bridge.copy(login = bridge.login.copy(address = "http://fixture.example:8080")), mirror)
        val original = source(lineup, aliases)
        val mirrorOnly = source(mirror)
        val other = source(lineup.copy(login = login.copy(username = "another")))
        assertFalse(original.provider.sharesSubscription(mirrorOnly.provider))
        assertEquals(2, original.verified)
        val high = XtreamConnections(6, 0)
        assertEquals(Acquired, reserve(first, high, original))
        assertTrue(connections.hasWriter(stream(4, from = mirrorOnly).channel, mirrorOnly.provider))
        assertFalse(connections.hasWriter(stream(4, from = other).channel, other.provider))
        assertEquals(Acquired, reserve(airing(2, mirrorOnly), high, mirrorOnly))
        assertEquals(Full, reserve(airing(3, mirrorOnly), high, mirrorOnly))
        val backOnOriginal = stream(3).channel
        assertFalse(connections.canTune(backOnOriginal, original.provider, 6, counts = high))
        connections.relinquish(first.ticket)
        assertTrue(connections.hasWriter(backOnOriginal, original.provider))
        assertTrue(connections.canTune(backOnOriginal, original.provider, 6, counts = high))
        assertEquals(Acquired, reserve(airing(1, other), one.copy(active = 0), other))
        assertTrue(released.isEmpty())
    }

    @Test fun leasesAndWarningsAreScopedToTheExactTicket() {
        val changed = first.copy(revision = 2)
        val empty = one.copy(active = 0)
        assertEquals(Acquired, reserve(first, empty))
        assertEquals(Acquired, reserve(first, one))
        assertEquals(Declined, reserve(changed, one))
        assertEquals(Declined, connections.reserve(owner.copy(key = "other"), first, source, one, true))
        connections.relinquish(first.ticket)
        assertEquals(Acquired, reserve(changed, empty))
        connections.relinquish(first.ticket)
        assertEquals(Full, reserve(second, empty))
        connections.relinquish(changed.ticket)
        assertEquals(Acquired, reserve(second, empty))
    }

    @Test fun aPrecountedPendingTileGetsExactlyOneCreditAndPreloadingIsAdditional() {
        val cap = XtreamConnections(3, 0)
        assertEquals(Acquired, reserve(first, cap))
        val primary = stream(2)
        val next = stream(3, Kind.Tile, pending = true)
        watch(primary, next)
        assertTrue(connections.canTune(next.channel, source.provider, 3, addingTile = true, counts = cap.copy(active = 2),
            owner = owner))
        assertFalse(connections.canTune(primary.channel, source.provider, 3, addingTile = true))
        assertFalse(connections.canTune(primary.channel, source.provider, 3, live = false))
        viewers = listOf(primary, stream(3, Kind.Tile))
        assertFalse(connections.canTune(next.channel, source.provider, 3, addingTile = true))
        viewers = listOf(primary)
        assertTrue(connections.canTune(primary.channel, source.provider, 3, live = false))
        assertFalse(connections.canTune(primary.channel, source.provider, 2, live = false))
        assertFalse(connections.canTune(stream(1).channel, source.provider, 3))
        assertTrue(connections.canTune(stream(1).channel, source.provider, 3, live = false))
    }

    @Test fun pendingTileCannotHideAnExternalViewerOrDisplacePrimary() {
        val primary = stream(2)
        val pending = stream(3, Kind.Tile, pending = true)
        watch(primary, pending)
        val full = XtreamConnections(3, 2)
        assertEquals(Released, reserve(first, full))
        assertEquals(listOf(Kind.Tile to pending.channel), released)
        assertNull(connections.warning.value)
        viewers = listOf(primary)
        assertEquals(Acquired, reserve(first, full, mayRelease = false))
        assertFalse(connections.canTune(stream(4).channel, source.provider, 3))
    }

    @Test fun aLaggedCountAfterTileClosureDoesNotPoisonAnExistingWriter() {
        val tile = stream(3, Kind.Tile)
        watch(tile)
        assertEquals(Acquired, reserve(first, two))
        val full = two.copy(active = 2)
        warn(second, full)
        connections.answer(notice(), owner)
        assertEquals(Released, reserve(second, full))
        viewers = emptyList()
        assertEquals(Full, reserve(second, full, mayRelease = false))
        now++
        assertEquals(Acquired, reserve(second, two, mayRelease = false))
        assertEquals(listOf(Kind.Tile to tile.channel), released)
    }

    @Test fun warningAndReleaseAgreeOnExactLiveEvenWithAnIdleReaderAndSpareCapacity() {
        val row = airing(1, start = now + 60)
        val primary = stream(1)
        watch(stream(3, Kind.Preview), stream(4, Kind.Tile), primary)
        val spare = XtreamConnections(4, 3)
        warn(row, spare)
        val warning = notice()
        assertEquals(row.start, warning.until)
        now += 30
        warn(row, spare)
        assertSame(warning, notice())
        now = row.start
        assertEquals(Released, reserve(row, spare))
        assertEquals(listOf(Kind.Primary to primary.channel), released)
        assertNull(connections.warning.value)
        assertEquals(Full, reserve(row, spare, mayRelease = false))
        viewers = viewers - primary
        assertEquals(Acquired, reserve(row, spare.copy(active = 2), mayRelease = false))
    }

    @Test fun catchUpOrNumericIdOnAnotherPlaylistIsNotALiveHandoff() {
        val mirror = source(lineup.copy(login = login.copy(address = "https://mirror.example")))
        watch(stream(1, live = false), stream(1, from = mirror))
        val spare = XtreamConnections(3, 2)
        warn(first, spare)
        assertNull(connections.warning.value)
        assertEquals(Acquired, reserve(first, spare))
        assertTrue(released.isEmpty())
    }

    @Test fun answerIsForThePresentedTargetOnlyEvenAfterSwitchingBack() {
        val old = stream(2)
        val next = stream(3)
        watch(old)
        warn()
        val previous = notice()
        connections.answer(previous, owner)
        assertNull(connections.warning.value)
        warn()
        assertNull(connections.warning.value)
        viewers = listOf(next)
        assertEquals(Warn, reserve(first))
        val changed = notice()
        connections.answer(previous, owner)
        assertSame(changed, notice())
        viewers = listOf(old)
        assertEquals(Warn, reserve(first))
        val latest = notice()
        connections.answer(changed, owner)
        assertSame(latest, notice())
        connections.answer(latest, owner)
        assertEquals(Released, reserve(first))
        assertEquals(listOf(Kind.Primary to old.channel), released)
    }

    @Test fun lateRetuneGetsItsOwnActionableCountdownAndTimesOutOnce() {
        watch(stream(2))
        assertEquals(Warn, reserve(first))
        val old = notice()
        now = old.until
        val replacement = stream(3)
        viewers = listOf(replacement)
        assertEquals(Warn, reserve(first))
        val next = notice()
        assertTrue(next.until > now)
        now = next.until - 1
        assertEquals(Warn, reserve(first))
        now++
        assertEquals(Released, reserve(first))
        assertEquals(listOf(Kind.Primary to replacement.channel), released)
        // Stale provider usage after local closure cannot justify another release.
        viewers = emptyList()
        assertEquals(Full, reserve(first, one, mayRelease = false))
        assertEquals(Acquired, reserve(first, one.copy(active = 0), mayRelease = false))
    }

    @Test fun expiredPreviousAlertCannotBlockTheNextTimerOrAcceptItsAnswer() {
        watch(stream(4))
        warn()
        val old = notice()
        now = old.until
        assertEquals(Warn, reserve(second))
        val next = notice()
        connections.answer(old, owner)
        assertSame(next, notice())
        connections.clear(first.ticket)
        assertSame(next, notice())
        now = next.until
        assertEquals(Released, reserve(second))
    }

    @Test fun cancellingOrResolvingConflictRetiresTheNotice() {
        val registration = watch(stream(3))
        warn()
        val old = notice()
        connections.clear(first.ticket)
        assertNull(connections.warning.value)
        warn()
        connections.answer(old, owner)
        assertNotNull(connections.warning.value)
        warn(counts = two)
        assertNull(connections.warning.value)
        assertEquals(Acquired, reserve(first, two))
        assertTrue(released.isEmpty())
        connections.relinquish(first.ticket)
        warn()
        assertNotNull(connections.warning.value)
        registration.close()
        assertNull(connections.warning.value)
        assertFalse(connections.hasViewers())
    }

    @Test fun revisedTimeRetiresPreviousCountdownEvenIfTheNewSlotIsFree() {
        watch(stream(3))
        warn()
        val previous = notice()
        val edited = first.copy(revision = 2, start = first.start + 60)
        warn(edited, two)
        assertNull(connections.warning.value)
        warn(edited)
        val latest = notice()
        connections.answer(previous, owner)
        assertEquals(Declined, reserve(first))
        assertSame(latest, notice())
        assertEquals(Declined, reserve(edited.copy(status = DvrStatus.Skipped)))
        assertNull(connections.warning.value)
        assertTrue(released.isEmpty())
    }

    @Test fun idlePreviewAndPreloadGoBeforeSecondaryTilesAndPrimary() {
        val primary = stream(2)
        val preview = stream(3, Kind.Preview)
        val preload = stream(4, Kind.Preload)
        val tile = stream(5, Kind.Tile)
        watch(primary, tile, preview, preload)
        fun full() = XtreamConnections(viewers.size, viewers.size)
        warn(counts = full())
        assertNull(connections.warning.value)
        assertEquals(Released, reserve(first, full()))
        viewers = viewers - preload
        assertEquals(Released, reserve(first, full()))
        viewers = viewers - preview
        warn(counts = full())
        connections.answer(notice(), owner)
        assertEquals(Released, reserve(first, full()))
        assertEquals(listOf(Kind.Preload, Kind.Preview, Kind.Tile), released.map { it.first })
    }

    @Test fun recordNowOnDifferentChannelNeedsConsentAndARetryCannotInterruptViewing() {
        val immediate = first.copy(immediate = true)
        watch(stream(3))
        assertEquals(Declined, reserve(immediate))
        assertEquals(Full, reserve(first, mayRelease = false))
        assertTrue(released.isEmpty())
        assertEquals(Released, reserve(immediate.copy(allowSwitch = true)))
        assertEquals(1, released.size)
    }

    @Test fun recordNowSkipsTheAdvisoryCheckUnlessAMatchingViewerMayNeedAPrompt() {
        val row = first.copy(immediate = true)
        val other = source(lineup.copy(login = login.copy(username = "unrelated")))
        val mirror = source(lineup.copy(login = login.copy(address = "https://mirror.example")))
        fun needsReview() = connections.needsReview(source, row, owner)
        assertFalse(needsReview())
        watch(stream(1), stream(2, Kind.Preview), stream(3, Kind.Preload),
            stream(4, Kind.Tile, pending = true), stream(5, from = other))
        assertFalse(needsReview())
        viewers = viewers + stream(2, Kind.Tile)
        assertTrue(needsReview())
        viewers = listOf(stream(1, live = false))
        assertTrue(needsReview())
        viewers = listOf(stream(1, from = mirror))
        assertTrue(needsReview())
        viewers = listOf(stream(1, viewer = guest))
        assertTrue(needsReview())
        viewers = listOf(stream(2, Kind.Preview, viewer = guest))
        assertTrue(needsReview())
        assertNull(connections.warning.value)
        assertTrue(released.isEmpty())
    }

    @Test fun recordNowChecksWritersAcrossAliasesAndProfilesOnlyForTheSameSubscription() {
        val mirror = source(lineup.copy(login = login.copy(address = "https://mirror.example")))
        val other = source(lineup.copy(login = login.copy(username = "unrelated")))
        val row = first.copy(immediate = true)
        assertEquals(Acquired, reserve(second, one.copy(active = 0)))
        assertTrue(connections.needsReview(source, row, owner))
        assertTrue(connections.needsReview(mirror, airing(1, mirror).copy(immediate = true), guest))
        assertFalse(connections.needsReview(other, airing(1, other).copy(immediate = true), owner))
        assertTrue(connections.suspendForRetry(second.ticket))
        assertTrue(connections.needsReview(source, row, owner))
        connections.relinquish(second.ticket)
        assertFalse(connections.needsReview(source, row, owner))
    }

    @Test fun recordNowReleasesOnlyALoneLiveGuidePreviewForTheExactOwnerAndChannel() {
        val row = first.copy(immediate = true)
        val current = DvrOwner("server", "account", "owner", "new")
        val old = DvrOwner("server", "account", "owner", "old")
        val preview = stream(1, Kind.Preview, viewer = current)
        val mirror = source(lineup.copy(login = login.copy(address = "https://mirror.example")))
        val other = source(lineup.copy(login = login.copy(username = "unrelated")))
        watch()
        fun keep(vararg streams: DvrViewing) {
            viewers = streams.toList()
            assertFalse(connections.releaseMatchingPreview(current, row, source))
            assertTrue(released.isEmpty())
        }
        keep()
        keep(stream(2, Kind.Preview))
        keep(stream(1, Kind.Preview, mirror))
        keep(stream(1, Kind.Preview, viewer = old))
        keep(stream(1, Kind.Preview, viewer = guest))
        keep(stream(1, Kind.Preview, viewer = null))
        keep(stream(1, Kind.Preview, pending = true))
        keep(stream(1, Kind.Preview, live = false))
        keep(stream(1, Kind.Primary))
        keep(stream(1, Kind.Preload))
        keep(stream(1, Kind.Tile))
        keep(preview, stream(2, Kind.Preview, mirror))
        keep(preview, stream(2, Kind.Tile))
        keep(preview, stream(2, Kind.Tile, other))
        viewers = listOf(preview)
        assertTrue(connections.releaseMatchingPreview(current, row, source))
        assertEquals(listOf(Kind.Preview to preview.channel), released)
        assertNull(connections.warning.value)
    }

    @Test fun scheduledRestartedActiveHlsOrCompetingRecordingsKeepThePreview() {
        val row = first.copy(immediate = true)
        watch(stream(1, Kind.Preview))
        assertFalse(connections.releaseMatchingPreview(owner, first, source))
        assertFalse(connections.releaseMatchingPreview(owner, row.copy(restartUntil = row.end), source))
        assertFalse(connections.releaseMatchingPreview(owner, row.copy(status = DvrStatus.Recording), source))
        val hls = row.copy(program = row.program.copy(channel = row.channel.copy(hls = true)))
        val playlist = lineup.copy(transport = LiveTransport.Hls)
        val rendition = assertNotNull(DvrSource.resolve(listOf(playlist), hls.channel))
        assertFalse(connections.releaseMatchingPreview(owner, hls, rendition))
        assertEquals(Acquired, reserve(second, two))
        assertFalse(connections.releaseMatchingPreview(owner, row, source))
        assertTrue(released.isEmpty())
    }

    @Test fun confirmedUsageIsValidForTwoSecondsOnlyForTheSameImmediateTicketAndLogin() {
        val row = first.copy(immediate = true)
        val original = DvrOwner("server", "account", "owner", "old")
        val replacement = DvrOwner("server", "account", "owner", "new")
        val rotated = source(lineup.copy(login = login.copy(password = "changed")))
        val check = assertNotNull(connections.startCheck(original, row, source))(two, 1_000)
        assertEquals(two, check.forStart(original, row.copy(), source(lineup), now = 3_000))
        assertNull(check.forStart(original, row, source, now = 3_001))
        assertNull(check.forStart(original, first, source, now = 1_001))
        assertNull(check.forStart(original, row.copy(id = second.id), source, now = 1_001))
        assertNull(check.forStart(original, row.copy(revision = row.revision + 1), source, now = 1_001))
        assertNull(check.forStart(original, row.copy(restartUntil = row.end), source, now = 1_001))
        assertNull(check.forStart(original, row.reconnecting(), source, now = 1_001))
        assertNull(check.forStart(original, row, rotated, now = 1_001))
        assertNull(check.forStart(replacement, row, source, now = 1_001))
    }

    @Test fun changedViewersAndExistingWritersRequireAFreshCheckAtStart() {
        val row = first.copy(immediate = true)
        watch(stream(1))
        val pending = assertNotNull(connections.startCheck(owner, row, source))
        val before = pending(two, 100)
        viewers = listOf(stream(1))
        assertEquals(two, before.forStart(owner, row, source, now = 101))
        viewers = listOf(stream(3))
        assertNull(before.forStart(owner, row, source, now = 102))
        assertNull(pending(two, 102).forStart(owner, row, source, now = 103))
        val after = assertNotNull(connections.startCheck(owner, row, source))(two, 103)
        assertEquals(Acquired, reserve(second, two))
        assertNull(after.forStart(owner, row, source, now = 104))
        assertNull(connections.startCheck(owner, row, source))
    }

    @Test fun reviewOffersOnlyARealLocalSwitchAndNeverEvictsWhileChecking() {
        val row = first.copy(immediate = true)
        assertEquals(DvrAdmission(false, true), connections.admission(source, one, row, owner))
        watch(stream(3))
        assertTrue(connections.conflicts(source, one, row, owner))
        assertEquals(DvrAdmission(true, false), connections.admission(source, one, row, owner))
        assertEquals(DvrAdmission(false, false), connections.admission(source, two, row, owner))
        viewers = listOf(stream(3, Kind.Preview))
        assertEquals(DvrAdmission(false, false), connections.admission(source, one, row, owner))
        viewers = listOf(stream(1))
        assertEquals(DvrAdmission(false, false), connections.admission(source, one, row, owner))
        viewers = listOf(stream(1, live = false))
        assertEquals(DvrAdmission(true, false), connections.admission(source, one, row, owner))
        assertNull(connections.warning.value)
        assertTrue(released.isEmpty())
    }

    @Test fun lowerViewerCapAndOverfullProviderPreventUnnecessaryRelease() {
        watch(stream(3, cap = 1))
        assertTrue(connections.conflicts(source, two))
        warn(counts = two)
        assertNotNull(connections.warning.value)
        val over = two.copy(active = 2)
        assertEquals(Full, reserve(first, over))
        assertNull(connections.warning.value)
        assertTrue(released.isEmpty())
    }
}
