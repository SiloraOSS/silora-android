package org.siloserver.silo.tv.ui.screens.livetv

import android.util.LruCache
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

internal const val REFRESH_SECONDS = 15 * 60L
internal fun clockSeconds() = System.currentTimeMillis() / 1000

internal class GuideSchedules(private val provider: XtreamProvider) {
    data class Entry(val programs: List<GuideProgram>, val refreshed: Long, val failed: Boolean = false)

    private val cache = LruCache<Long, Entry>(64)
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

    suspend fun observe(channel: LiveChannel, update: (Entry) -> Unit) {
        while (true) {
            val entry = refresh(channel)
            update(entry)
            val lifetime = if (entry.failed) 60L else REFRESH_SECONDS
            delay((entry.refreshed + lifetime - clockSeconds()).coerceAtLeast(1L) * 1000)
        }
    }

    suspend fun nextReplay(channel: LiveChannel, program: GuideProgram, days: Int): GuideProgram? {
        // The banner may have been hidden for the whole program, or the guide may have
        // evicted this channel while its replay continued in the preview.
        val entry = cached(channel)
        val now = clockSeconds()
        if (entry != null && now - entry.refreshed in 0 until REFRESH_SECONDS) {
            program.nextReplay(entry.programs, days, now)?.let { return it }
        }
        return program.nextReplay(refresh(channel, force = true).programs, days, clockSeconds())
    }

    private suspend fun refresh(channel: LiveChannel, force: Boolean = false): Entry {
        val previous = cached(channel)
        val now = clockSeconds()
        if (!force && previous != null && now - previous.refreshed in 0 until REFRESH_SECONDS) return previous
        return try {
            Entry(provider.schedule(channel), now).also { cache.put(channel.id, it) }
        } catch (_: ProviderFailure) {
            Entry(previous?.programs.orEmpty(), now, failed = true)
        }
    }
}
