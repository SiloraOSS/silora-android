package org.siloserver.silo.tv.ui.screens.livetv

private const val SLOWDOWN_PERCENT = 3

/**
 * Per live connection. Watch playable video ahead, independently of the startup
 * timer and rewind history. A low point between bursts shouldn't change speed.
 */
internal class AdaptiveLiveBuffer(maximumMs: Int) {
    // Leave headroom for the loader to stop at the small (30 s) maximum.
    private val targetMs = minOf(30_000, maximumMs - 3_000)
    private var lowSinceMs: Long? = null
    private var slowedSinceMs: Long? = null
    private var slowedMs = 0L
    private var accountedMs = 0L

    val speed: Float get() = if (slowedSinceMs == null) 1f else (100 - SLOWDOWN_PERCENT) / 100f

    // Only count time deliberately spent at reduced speed. Pauses and local
    // seeks have their own offsets in the live program clock.
    fun takeDelayMs(nowMs: Long): Long {
        val total = addedDelayMs(nowMs)
        val delta = total - accountedMs
        accountedMs = total
        return delta
    }

    private fun addedDelayMs(nowMs: Long): Long {
        val activeMs = slowedSinceMs?.let { nowMs - it } ?: 0L
        return (slowedMs + activeMs) * SLOWDOWN_PERCENT / 100
    }

    fun stop(nowMs: Long) {
        slowedSinceMs?.let { slowedMs += nowMs - it }
        slowedSinceMs = null
        lowSinceMs = null
    }

    fun sample(nowMs: Long, aheadMs: Long, loading: Boolean) {
        // A memory-limited loader may stop well below the time target. Also
        // bound total drift if the provider simply cannot keep up.
        if (!loading || aheadMs >= targetMs || addedDelayMs(nowMs) >= 20_000L) {
            stop(nowMs)
            return
        }
        if (slowedSinceMs != null) return
        val since = lowSinceMs
        when {
            aheadMs >= targetMs - 6_000 -> lowSinceMs = null
            since == null -> lowSinceMs = nowMs
            nowMs - since >= 10_000L -> slowedSinceMs = nowMs
        }
    }
}
