package org.siloserver.silo.common.livetv

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class LiveMultiviewTest {
    private val a = LiveChannel(1, "A", playlist = "lineup")
    private val b = LiveChannel(2, "B", playlist = "lineup")
    private val c = LiveChannel(3, "C", playlist = "lineup")
    private val available = XtreamConnections(2, 1)
    private val view = LiveMultiview<Tile>()
    private var ready = true
    private var checks = 0
    private var verifiedLimit: Int? = null
    private val opened = mutableListOf<Tile>()

    private class Tile(val channel: LiveChannel, val fail: (MultiviewProblem) -> Unit) : AutoCloseable {
        var closes = 0
        override fun close() { closes++ }
    }

    private fun CoroutineScope.begin(
        primary: LiveChannel = a,
        verified: Int? = null,
        account: suspend () -> XtreamConnections = { available },
        open: (LiveChannel, (MultiviewProblem) -> Unit) -> Tile? = { channel, fail -> Tile(channel, fail) },
    ) {
        verifiedLimit = verified
        view.begin(primary.key, this, { ready }, { key ->
            if (key != primary.playlist) null else MultiviewAccount(key, verifiedLimit, null) {
                checks++
                account()
            }
        }) { channel, fail ->
            // The primary keeps one of the two slots, even while a replacement is tuning.
            assertTrue(opened.all { it.closes == 1 })
            open(channel, fail)?.also { opened.add(it) }
        }
    }

    @Test fun accountUsageIncludesThePrimaryAtMostOnceAndHonorsBothCaps() {
        assertNull(XtreamConnections(2, 0).blocked(null))
        assertNull(available.blocked(null))
        assertNull(XtreamConnections(3, 2).blocked(null))
        assertEquals(MultiviewProblem.Full, XtreamConnections(2, 2).blocked(null))
        assertEquals(MultiviewProblem.Full, XtreamConnections(2, 3).blocked(5))
        assertEquals(MultiviewProblem.Full, XtreamConnections(3, 2).blocked(2))
        assertEquals(MultiviewProblem.SingleConnection, XtreamConnections(1, 0).blocked(3))
        assertEquals(MultiviewProblem.SingleConnection, available.blocked(1))
        for (counts in listOf(XtreamConnections(null, 1), XtreamConnections(2, null), XtreamConnections(null, null))) {
            assertEquals(MultiviewProblem.UnknownLimit, counts.blocked(null))
            assertNull(counts.blocked(2))
        }
        assertEquals(MultiviewProblem.Full, XtreamConnections(null, 2).blocked(2))
    }

    @Test fun pendingAndMutedTilesBothOccupyTheSecondSlot() = runTest {
        val answer = CompletableDeferred<XtreamConnections>()
        begin(account = { answer.await() })
        view.add(a.copy(name = "Alias"))
        assertEquals(MultiviewProblem.Duplicate, view.problem)
        view.add(b.copy(playlist = "other"))
        assertEquals(MultiviewProblem.OtherPlaylist, view.problem)
        view.add(b)
        assertEquals(b.key, view.reserved)
        view.add(c)
        assertEquals(MultiviewProblem.Busy, view.problem)
        runCurrent()
        assertNull(view.extra)
        view.add(b, replaceKey = view.reserved)
        assertEquals(MultiviewProblem.Duplicate, view.problem)
        answer.complete(available)
        runCurrent()
        assertNull(view.problem)
        val tile = opened.single()
        view.add(c)
        assertEquals(MultiviewProblem.Busy, view.problem)
        view.add(a, replaceKey = view.reserved)
        assertEquals(MultiviewProblem.Duplicate, view.problem)
        runCurrent()
        assertEquals(1, checks)
        assertSame(tile, view.extra)
        assertEquals(0, tile.closes)
        view.close()
        view.close()
        assertEquals(1, tile.closes)
        assertNull(view.reserved)
    }

    @Test fun changingTheVerifiedLimitAffectsThePendingCheckAndCanBeCleared() = runTest {
        val answer = CompletableDeferred<XtreamConnections>()
        begin(verified = 3, account = { answer.await() })
        view.add(b)
        runCurrent()
        assertNull(view.takeExtra())
        assertEquals(b.key, view.reserved)
        verifiedLimit = 2
        answer.complete(XtreamConnections(null, 2))
        runCurrent()
        assertEquals(MultiviewProblem.Full, view.problem)
        assertNull(view.reserved)

        verifiedLimit = null
        view.add(b)
        runCurrent()
        assertEquals(MultiviewProblem.UnknownLimit, view.problem)
        assertTrue(opened.isEmpty())

        verifiedLimit = 3
        view.add(b)
        runCurrent()
        assertNull(view.problem)
        assertSame(opened.single(), view.extra)
        assertEquals(3, checks)
        view.close()
    }

    @Test fun onlyThePromotedSportsSlotCarriesDisplayPolicyToTheNextOwner() = runTest {
        val sports = b.copy(name = "North vs South 3-1")
        begin()
        view.add(sports, fromSports = true)
        advanceUntilIdle()
        assertNull(view.promotingSport)
        val tile = checkNotNull(view.takeExtra())
        assertEquals(sports.key, view.promotingSport)
        assertSame(sports, tile.channel)
        assertEquals("North vs South", tile.channel.sportsDisplayName(true, "Feed"))
        assertEquals("North vs South 3-1", tile.channel.sportsDisplayName(false, "Feed"))
        val description = "North defeated South by decision"
        assertEquals("", description.sportsDescription(true))
        assertEquals(description, description.sportsDescription(false))
        assertEquals("Live from the arena", "Live from the arena".sportsDescription(true))
        view.releasePrimary()
        begin(primary = sports)
        assertNull(view.promotingSport)
        tile.close()
        view.add(a)
        advanceUntilIdle()
        checkNotNull(view.takeExtra()).close()
        assertNull(view.promotingSport)
        view.close()
    }

    @Test fun promotionTransfersOwnershipOnceAndDrainsTheOldPrimaryBeforeAnotherCheck() = runTest {
        begin()
        view.add(b)
        runCurrent()
        view.add(c)
        assertEquals(MultiviewProblem.Busy, view.problem)
        val promoted = opened.single()
        assertSame(promoted, view.takeExtra())
        assertNull(view.takeExtra())
        assertNull(view.extra)
        assertNull(view.reserved)
        assertNull(view.problem)

        delay(1_000) // The old surface has not yet released its player.
        view.add(c)
        assertNull(view.reserved)
        assertEquals(1, checks)
        view.close()
        begin(primary = b, account = { XtreamConnections(2, 2) })
        view.add(c)
        runCurrent()
        promoted.fail(MultiviewProblem.Playback)
        assertEquals(c.key, view.reserved)
        assertNull(view.problem)
        delay(2_499)
        assertEquals(1, checks)
        advanceUntilIdle()
        assertEquals(2, checks)
        assertEquals(MultiviewProblem.Full, view.problem)
        assertNull(view.reserved)
        view.close()
        assertEquals(0, promoted.closes)
        promoted.close()
    }

    @Test fun primaryMustRemainReadyUntilTheAccountCheckReturns() = runTest {
        ready = false
        begin()
        view.add(b)
        assertEquals(MultiviewProblem.NotReady, view.problem)
        assertNull(view.reserved)
        ready = true
        view.add(b)
        ready = false
        runCurrent()
        assertEquals(MultiviewProblem.NotReady, view.problem)
        assertTrue(opened.isEmpty())
        assertNull(view.reserved)
        view.close()
    }

    @Test fun removingDuringTuneCancelsLookupAndClosingBeforeDispatchPreventsAnother() = runTest {
        var cancelled = false
        begin(account = {
            try { awaitCancellation() } finally { cancelled = true }
        })
        view.add(b)
        runCurrent()
        view.remove()
        runCurrent()
        assertTrue(cancelled)
        assertNull(view.reserved)
        view.add(c)
        view.close()
        runCurrent()
        assertEquals(1, checks)
        assertNull(view.reserved)
        assertTrue(opened.isEmpty())
        view.add(b)
        assertEquals(MultiviewProblem.NotReady, view.problem)
    }

    @Test fun lateResponseFromAnOldTuneCannotStealTheNewReservationForTheSameChannel() = runTest {
        begin(account = {
            withContext(NonCancellable) {
                delay(500)
                available
            }
        })
        view.add(b)
        runCurrent()
        begin(primary = c, verified = 2, account = { XtreamConnections(null, 1) })
        view.add(b)
        advanceUntilIdle()
        assertSame(opened.single(), view.extra)
        assertEquals(b.key, view.reserved)
        assertNull(view.problem)
        begin(primary = a)
        assertEquals(1, opened.single().closes)
        assertNull(view.extra)
        view.close()
    }

    @Test fun replacementClosesFirstAndRechecksStaleUsageWithoutRetrying() = runTest {
        var counts = available
        begin(account = { counts })
        view.add(b)
        runCurrent()
        val old = opened.single()
        counts = XtreamConnections(2, 2)
        view.add(a, replaceKey = view.reserved, beforeReplace = { error("Duplicate must keep sound") })
        assertEquals(MultiviewProblem.Duplicate, view.problem)
        var handoffs = 0
        view.add(c, replaceKey = view.reserved, beforeReplace = {
            assertEquals(0, old.closes)
            handoffs++
        })
        assertEquals(1, handoffs)
        assertEquals(1, old.closes)
        advanceUntilIdle()
        assertEquals(MultiviewProblem.Full, view.problem)
        assertEquals(2, checks)
        assertEquals(1, opened.size)
        assertNull(view.reserved)
        counts = available
        view.add(c)
        runCurrent()
        view.add(b, replaceKey = view.reserved)
        advanceUntilIdle()
        old.fail(MultiviewProblem.Playback)
        assertNull(view.problem)
        assertEquals(listOf(b, c, b), opened.map { it.channel })
        assertSame(opened.last(), view.extra)
        view.remove()
        assertTrue(opened.all { it.closes == 1 })
        view.close()
    }

    @Test fun releaseWaitSpansRetunesAndRetriesButNeverAnOrdinaryTune() = runTest {
        var starts = 0
        begin()
        assertNull(view.startPrimary(this) { starts++ })
        assertEquals(1, starts)
        view.add(b)
        runCurrent()
        view.close()
        begin(primary = c)
        val obsolete = view.startPrimary(this) { starts++ }
        runCurrent()
        assertEquals(1, starts)
        obsolete?.cancel()
        view.close()
        begin(primary = a)
        view.startPrimary(this) { starts++ }
        delay(1_000)
        assertEquals(1, starts)
        advanceUntilIdle()
        assertEquals(2, starts)
        view.add(c)
        runCurrent()
        view.remove()
        view.startPrimary(this) { starts++ }
        runCurrent()
        assertEquals(2, starts)
        advanceUntilIdle()
        assertEquals(3, starts)
        view.close()
        assertNull(view.startPrimary(this) { starts++ })
        assertEquals(4, starts)
    }

    @Test fun replacementWaitsForPromotedAudioButNeverReopensAfterCancelOrTimeout() = runTest {
        begin(primary = b)
        ready = false
        view.add(c, afterPromotion = true)
        delay(200)
        assertEquals(c.key, view.reserved)
        assertEquals(0, checks)
        view.remove()
        ready = true
        advanceUntilIdle()
        assertEquals(0, checks)

        ready = false
        view.add(c, afterPromotion = true)
        advanceUntilIdle()
        assertEquals(MultiviewProblem.NotReady, view.problem)
        assertNull(view.reserved)
        assertEquals(0, checks)

        view.add(c, afterPromotion = true)
        delay(1_800)
        assertEquals(0, checks)
        ready = true
        advanceUntilIdle()
        assertEquals(1, checks)
        assertEquals(c, view.extra?.channel)
        view.close()
    }

    @Test fun removingAndAddingAgainCannotSkipTheReleaseWait() = runTest {
        begin()
        view.add(b)
        runCurrent()
        view.remove()
        view.add(c)
        runCurrent()
        assertEquals(c.key, view.reserved)
        assertEquals(1, checks)
        assertEquals(1, opened.single().closes)
        delay(1_000L)
        view.remove()
        view.add(b)
        runCurrent()
        assertEquals(1, checks)
        advanceUntilIdle()
        assertEquals(2, checks)
        assertEquals(b, view.extra?.channel)
        view.close()
    }

    @Test fun accountAndDecoderFailuresReleaseTheSlotForExplicitRetry() = runTest {
        begin(verified = 3, account = { throw ProviderFailure(ProviderProblem.LOGIN) })
        view.add(b)
        advanceUntilIdle()
        assertEquals(MultiviewProblem.Account, view.problem)
        assertNull(view.reserved)
        assertTrue(opened.isEmpty())
        var resources = false
        begin { channel, fail -> if (resources) Tile(channel, fail) else null }
        view.add(b)
        runCurrent()
        assertEquals(MultiviewProblem.Resources, view.problem)
        assertNull(view.reserved)
        resources = true
        view.add(b)
        runCurrent()
        opened.single().fail(MultiviewProblem.Playback)
        advanceUntilIdle()
        assertEquals(MultiviewProblem.Playback, view.problem)
        assertEquals(1, opened.single().closes)
        assertNull(view.reserved)
        assertNull(view.extra)
        view.close()
    }

    @Test fun failureReportedDuringOpenClosesTheReturnedPlayerExactlyOnce() = runTest {
        begin { channel, fail ->
            fail(MultiviewProblem.Playback)
            Tile(channel, fail)
        }
        view.add(b)
        runCurrent()
        assertEquals(MultiviewProblem.Playback, view.problem)
        assertNull(view.reserved)
        assertNull(view.extra)
        view.close()
        assertEquals(1, opened.single().closes)
    }

    private fun CoroutineScope.multiple(
        primary: LiveChannel = a,
        capacity: () -> Int = { 4 },
        counts: suspend (String) -> XtreamConnections = { XtreamConnections(4, 0) },
    ) {
        view.begin(primary.key, this, { ready },
            source = { key ->
                val account = if (key == "mirror") "lineup" else key
                MultiviewAccount(account, null, null) {
                    checks++
                    counts(account)
                }
            }, capacity = capacity,
        ) { channel, fail -> Tile(channel, fail).also { opened.add(it) } }
    }

    @Test fun countsLocalReservationsAcrossAliasesEvenWhenTheProviderReportsZero() = runTest {
        multiple { if (it == "other") XtreamConnections(1, 0) else XtreamConnections(2, 0) }
        view.add(a.copy(playlist = "mirror"))
        assertEquals(MultiviewProblem.Duplicate, view.problem)
        assertEquals(0, checks)
        view.add(b.copy(playlist = "mirror"))
        runCurrent()
        view.add(c)
        runCurrent()
        assertEquals(MultiviewProblem.Full, view.problem)
        view.add(a.copy(playlist = "other"))
        runCurrent()
        assertNull(view.problem)
        assertEquals(2, opened.size)
        view.add(b.copy(playlist = "other"))
        runCurrent()
        assertEquals(MultiviewProblem.SingleConnection, view.problem)
        assertEquals(2, view.slots.size)
        view.close()
        assertTrue(opened.all { it.closes == 1 })
    }

    @Test fun pendingAdditionRechecksAliasCapAndLeavesAnIndependentSubscriptionAlone() = runTest {
        val response = CompletableDeferred<XtreamConnections>()
        var cap = 4
        view.begin(a.key, this, { ready }, source = { key ->
            val subscription = if (key == "mirror") a.playlist else key
            MultiviewAccount(subscription, verified = 4, limit = cap) {
                checks++
                if (key == "mirror") response.await() else XtreamConnections(4, 0)
            }
        }, capacity = { 4 }) { channel, fail -> Tile(channel, fail).also { opened.add(it) } }

        val independent = a.copy(playlist = "other")
        val mirrored = c.copy(playlist = "mirror")
        view.add(independent)
        runCurrent()
        view.add(b)
        runCurrent()
        view.add(mirrored)
        runCurrent()
        // Another playlist on the same line supplied a lower limit during the check.
        cap = 2
        response.complete(XtreamConnections(4, 0))
        runCurrent()
        assertEquals(MultiviewProblem.Full, view.problem)
        assertEquals(listOf(independent, b), view.slots.map { it.channel })
        assertEquals(2, opened.size)
        assertTrue(opened.all { it.closes == 0 })

        // Only two pictures count against the primary subscription.
        cap = 3
        view.add(mirrored)
        runCurrent()
        assertEquals(4, checks)
        assertEquals(listOf(independent, b, mirrored), view.slots.map { it.channel })
        assertNull(view.problem)
        view.close()
        assertTrue(opened.all { it.closes == 1 })
    }

    @Test fun unknownSubscriptionGetsAtMostOneSlotAndNeverOverridesLowerAliasLimit() {
        assertNull(XtreamConnections(null, null).blocked(null, local = 0))
        assertEquals(MultiviewProblem.UnknownLimit, XtreamConnections(null, 1).blocked(null, local = 0))
        assertEquals(MultiviewProblem.Full, XtreamConnections(4, 0).blocked(4, local = 2, knownLimit = 2))
        assertEquals(MultiviewProblem.Full, XtreamConnections(3, 3).blocked(null, local = 0))
    }

    @Test fun anotherFailureDuringTheAccountCheckStartsAFreshReleaseWait() = runTest {
        val result = CompletableDeferred<XtreamConnections>()
        multiple { if (checks == 1) XtreamConnections(4, 1) else result.await() }
        view.add(b)
        runCurrent()
        view.add(c)
        runCurrent()
        opened.single().fail(MultiviewProblem.Playback)
        result.complete(XtreamConnections(4, 1))
        testScheduler.advanceTimeBy(2_499)
        runCurrent()
        assertEquals(1, opened.size)
        assertEquals(c.key, view.reserved)
        testScheduler.advanceTimeBy(1)
        runCurrent()
        assertEquals(2, opened.size)
        assertEquals(c, view.extra?.channel)
        assertEquals(2, checks)
        view.close()
    }

    @Test fun aFailedOrReplacedTileLeavesTheOtherDecodersRunning() = runTest {
        multiple()
        val d = a.copy(id = 4)
        listOf(b, c, d).forEach { view.add(it); runCurrent() }
        assertEquals(3, view.slots.size)
        view.add(a.copy(id = 5))
        assertEquals(MultiviewProblem.Busy, view.problem)
        assertEquals(3, checks)
        val bad = opened[1]
        bad.fail(MultiviewProblem.Playback)
        assertEquals(listOf(b, d), view.slots.map { it.channel })
        assertEquals(listOf(0, 1, 0), opened.map { it.closes })
        view.add(c, replaceKey = b.key)
        runCurrent()
        assertEquals(listOf(1, 1, 0), opened.map { it.closes })
        assertEquals(3, checks)
        advanceUntilIdle()
        bad.fail(MultiviewProblem.Playback)
        assertNull(view.problem)
        assertEquals(listOf(d, c), view.slots.map { it.channel })
        view.close()
        assertTrue(opened.all { it.closes == 1 })
    }

    @Test fun promotionRebindsTheSurvivorsWithoutOpeningOrLosingTheirFailureCallbacks() = runTest {
        multiple()
        val other = a.copy(playlist = "other")
        listOf(b, other, c).forEach { view.add(it); runCurrent() }
        val promoted = view.takeExtra(other.key, keepOthers = true)
        view.releasePrimary()
        multiple(primary = other)
        assertSame(opened[1], promoted)
        assertEquals(listOf(b, c), view.slots.map { it.channel })
        assertTrue(opened.all { it.closes == 0 })
        opened[0].fail(MultiviewProblem.Resources)
        assertEquals(c, view.extra?.channel)
        assertEquals(1, opened[0].closes)
        assertSame(opened[2], view.takeExtra(c.key))
        view.close()
        assertEquals(listOf(1, 0, 0), opened.map { it.closes })
        assertEquals(3, checks)
    }

    @Test fun lossOfDecoderCapacityDuringAccountCheckDoesNotDisruptSurvivors() = runTest {
        var capacity = 4
        val gate = CompletableDeferred<Unit>()
        multiple(capacity = { capacity }) {
            if (checks == 2) gate.await()
            XtreamConnections(4, 0)
        }
        view.add(b)
        runCurrent()
        view.add(c)
        runCurrent()
        view.add(a.copy(id = 4))
        assertEquals(MultiviewProblem.Busy, view.problem)
        capacity = 2
        gate.complete(Unit)
        runCurrent()
        assertEquals(MultiviewProblem.Resources, view.problem)
        assertEquals(1, view.slots.size)
        assertSame(opened.single(), view.extra)
        assertEquals(0, opened.single().closes)
        view.close()
    }
}
