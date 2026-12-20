package org.siloserver.silo.common.livetv

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class SportsScanTest {
    private val rows = SportsSchedule(emptyList(), true)

    @Test fun slowReaderPublishesAcrossTheWallClockBoundaryAndObservesTheNextPoll() = runTest {
        val polls = MutableStateFlow(0L)
        val starts = mutableListOf<Long>()
        val published = mutableListOf<Long>()
        fun now() = 119L + currentTime / 1_000
        backgroundScope.launch {
            observeSportsScans(polls, { true }, { at ->
                starts += at
                delay(50_000)
                rows
            }, { published += now() }, ::now)
        }
        advanceTimeBy(4_000)
        // The poll at open failed, or returned the same slate.
        polls.value = 119
        advanceTimeBy(50_000)
        assertEquals(listOf(119L), starts)
        assertEquals(listOf(169L), published)
        advanceTimeBy(70_000)
        polls.value = now()
        advanceTimeBy(51_000)
        assertEquals(listOf(119L, 243L), starts)
        assertEquals(listOf(169L, 293L), published)
    }

    @Test fun pollsDuringAnOverlongScanCoalesceAndNeverStarvePublication() = runTest {
        val polls = MutableStateFlow(0L)
        val starts = mutableListOf<Long>()
        val published = mutableListOf<Long>()
        fun now() = currentTime / 1_000
        backgroundScope.launch {
            observeSportsScans(polls, { true }, { at ->
                starts += at
                delay(250_000)
                rows
            }, { published += now() }, ::now)
        }
        repeat(2) {
            advanceTimeBy(SPORTS_REFRESH_SECONDS * 1_000)
            polls.value = now()
        }
        advanceTimeBy(11_000)
        assertEquals(listOf(0L, 250L), starts)
        assertEquals(listOf(250L), published)
    }

    @Test fun readerReplacementAndChangedFixturesCannotPublishObsoleteRows() = runTest {
        val polls = MutableStateFlow(0L)
        val published = mutableListOf<Int>()
        var revision = 1
        fun observe(key: Int) = backgroundScope.launch {
            observeSportsScans(polls, { revision == key }, {
                delay(5_000)
                rows
            }, { published += key }, { currentTime / 1_000 })
        }
        val first = observe(1)
        advanceTimeBy(1_000)
        first.cancelAndJoin()
        revision = 2
        val second = observe(2)
        advanceTimeBy(1_000)
        revision = 3 // changed after the scan started but before recomposition
        advanceTimeBy(6_000)
        second.cancelAndJoin()
        observe(3)
        advanceTimeBy(6_000)
        assertEquals(listOf(3), published)
    }
}
