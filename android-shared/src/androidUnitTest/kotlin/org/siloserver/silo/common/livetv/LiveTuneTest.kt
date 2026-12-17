package org.siloserver.silo.common.livetv

import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest

@androidx.annotation.OptIn(UnstableApi::class)
class LiveTuneTest {
    private class Connection(override val retryableFailure: Boolean? = null) : PlaybackTransport {
        var cancelled = false
        override val reportedFailure = retryableFailure != null

        override fun cancel() {
            check(!cancelled)
            cancelled = true
        }
    }

    @Test fun onlyTheCurrentTuneCanOpenAfterAnInterruptedReadOrChannelChange() = runTest {
        val owner = LiveMultiview<AutoCloseable>()
        var opens = 0
        var released = 0
        val first = Connection(true)
        val second = Connection()
        val tune = LiveTune(this, owner) {
            assertTrue(second.cancelled)
            released++
        }
        tune.start {
            opens++
            tune.attach(first)
        }
        assertTrue(tune.canRetry(PlaybackException.ERROR_CODE_UNSPECIFIED))
        val delayMs = tune.recover(true, null, 0, { assertTrue(first.cancelled) }) {
            tune.start {
                opens++
                tune.attach(second)
            }
        }
        assertEquals(500L, delayMs)
        assertNull(tune.transport)
        delay(501)
        assertEquals(2, opens)
        assertTrue(tune.canRetry(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT))
        assertEquals(1_000L, tune.recover(true, null, 501, {}) { opens++ })
        tune.close()
        tune.close()
        tune.start { opens++ }
        delay(2_000)
        assertEquals(2, opens)
        assertEquals(1, released)
    }

    @Test fun permanentRefusalOverridesMediaErrorAndCannotReopen() = runTest {
        val connection = Connection(false)
        val tune = LiveTune(this, LiveMultiview<AutoCloseable>()) {}
        tune.attach(connection)
        assertFalse(tune.canRetry(PlaybackException.ERROR_CODE_TIMEOUT))
        assertNull(tune.recover(false, null, 0, {}) { error("Reopened") })
        assertTrue(connection.cancelled)
        tune.close()
    }
}
