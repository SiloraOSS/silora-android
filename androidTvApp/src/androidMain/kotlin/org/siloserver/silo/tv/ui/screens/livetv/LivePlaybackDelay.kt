package org.siloserver.silo.tv.ui.screens.livetv

// The viewer can return to the buffered live edge. Only the program clock,
// retention checks and diagnostics need the distance back to the broadcast.
internal data class LivePlaybackDelay(
    val adaptiveMs: Long = 0L,
    private val manualMs: Long = 0L,
    private val pausedAtMs: Long? = null,
) {
    fun manualAt(elapsedMs: Long): Long =
        manualMs + (pausedAtMs?.let { (elapsedMs - it).coerceAtLeast(0L) } ?: 0L)

    fun totalAt(elapsedMs: Long): Long = adaptiveMs + manualAt(elapsedMs)

    fun withPlaying(playing: Boolean, elapsedMs: Long): LivePlaybackDelay = when {
        !playing && pausedAtMs == null -> copy(pausedAtMs = elapsedMs)
        playing && pausedAtMs != null -> copy(manualMs = manualAt(elapsedMs), pausedAtMs = null)
        else -> this
    }

    // A seek replaces the accumulated user delay, including any ongoing pause.
    fun afterSeek(behindLiveMs: Long, elapsedMs: Long) = copy(
        manualMs = behindLiveMs,
        pausedAtMs = if (pausedAtMs != null && behindLiveMs > 0L) elapsedMs else null,
    )
}
