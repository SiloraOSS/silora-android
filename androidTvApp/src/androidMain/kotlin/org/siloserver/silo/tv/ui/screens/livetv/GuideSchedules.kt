package org.siloserver.silo.tv.ui.screens.livetv

import android.util.LruCache
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

internal const val REFRESH_SECONDS = 15 * 60L
internal fun clockSeconds() = System.currentTimeMillis() / 1000

internal class GuideSchedules(private val provider: XtreamProvider, private val store: LiveTvStore) {
    data class Entry(
        val programs: List<GuideProgram>,
        val refreshed: Long,
        val failed: Boolean = false,
        val partial: Boolean = false,
    ) {
        val lifetime get() = if (failed) 60L else REFRESH_SECONDS
        fun fresh(now: Long) = !partial && now - refreshed in 0 until lifetime
    }

    private val cache = LruCache<Long, Entry>(64)
    // A row, the player and a prefetch can all request the same stream.
    private val locks = object : LruCache<Long, Mutex>(64) {
        override fun create(key: Long) = Mutex()
    }
    fun cached(channel: LiveChannel): Entry? = cache.get(channel.id)

    var index by mutableStateOf<XmlGuideIndex?>(null)
        private set

    suspend fun maintainIndex(
        directory: File,
        prepared: XmlGuideIndex?,
        xmlSlots: Semaphore,
        onLineupFailure: (ProviderProblem) -> Unit,
        onLineup: suspend (GuideLineup) -> Unit,
    ) {
        index = prepared
        var needsXml = prepared == null
        var building: XmlGuideIndex? = null
        try {
            while (true) {
                try {
                    val lineup = try {
                        provider.guideLineup()
                    } catch (failure: ProviderFailure) {
                        onLineupFailure(failure.problem)
                        throw failure
                    }
                    onLineup(lineup)
                    if (needsXml) xmlSlots.withPermit {
                        withContext(Dispatchers.IO) { building = XmlGuideIndex(directory, lineup.guideIds) }
                        val fresh = checkNotNull(building)
                        provider.loadXmlGuide(fresh, clockSeconds())
                        val previous = index
                        index = fresh
                        building = null
                        previous?.close()
                    }
                } catch (_: IOException) {
                    building?.close()
                    building = null
                }
                needsXml = true
                delay(if (index == null) 60_000L else 60 * 60_000L)
            }
        } finally {
            building?.close()
            index?.close()
            index = null
        }
    }

    private suspend fun restore(channel: LiveChannel): Entry? {
        cached(channel)?.let { return it }
        val saved = store.cachedSchedule(channel.key) ?: return null
        if (Log.isLoggable("SiloraGuide", Log.DEBUG)) Log.d("SiloraGuide", "restored schedule")
        return cached(channel) ?: saved.also { cache.put(channel.id, it) }
    }

    suspend fun prefetch(channel: LiveChannel, slots: Semaphore) {
        if (restore(channel)?.fresh(clockSeconds()) == true) return
        // A fast scroll should only read local files. Leave provider capacity
        // for newly visible rows and keep a pending read when it scrolls in.
        delay(200)
        slots.withPermit { refresh(channel) }
    }

    suspend fun observe(channel: LiveChannel, update: (Entry) -> Unit) {
        restore(channel)?.let(update)
        while (true) {
            val entry = refresh(channel)
            update(entry)
            delay((entry.refreshed + entry.lifetime - clockSeconds()).coerceAtLeast(1L) * 1000)
        }
    }

    suspend fun nextReplay(channel: LiveChannel, program: GuideProgram, days: Int): GuideProgram? {
        // The banner may have been hidden for the whole program, or the guide may have
        // evicted this channel while its replay continued in the preview.
        val entry = cached(channel)
        val now = clockSeconds()
        if (entry != null && !entry.failed && entry.fresh(now)) {
            program.nextReplay(entry.programs, days, now)?.let { return it }
        }
        return program.nextReplay(refresh(channel, force = true).programs, days, clockSeconds())
    }

    private suspend fun refresh(channel: LiveChannel, force: Boolean = false): Entry =
        checkNotNull(locks.get(channel.id)).withLock {
            val previous = cached(channel)
            val now = clockSeconds()
            if (!force && previous != null && previous.fresh(now)) return previous
            if (Log.isLoggable("SiloraGuide", Log.DEBUG)) Log.d("SiloraGuide", "requesting schedule")
            val entry = try {
                Entry(provider.schedule(channel), now)
            } catch (_: ProviderFailure) {
                Entry(previous?.programs.orEmpty(), now, failed = true)
            }
            cache.put(channel.id, entry)
            if (!entry.failed) store.cacheSchedule(channel.key, entry)
            entry
        }
}
