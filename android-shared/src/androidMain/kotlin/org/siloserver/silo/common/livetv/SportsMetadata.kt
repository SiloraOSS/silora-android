package org.siloserver.silo.common.livetv

import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.decodeFromJsonElement
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

// Neither the authenticated Silo client nor an IPTV client may be used here.
private val sportsHttp by lazy {
    OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        // Two-minute date polls outlive the service's idle timeout. Allow
        // OkHttp to repeat this read-only GET on a fresh connection.
        .retryOnConnectionFailure(true)
        .connectTimeout(4, TimeUnit.SECONDS)
        .callTimeout(16, TimeUnit.SECONDS)
        .build()
}

private const val IPTV_TEST_PACKAGE = "org.silora.app.iptvtest"

internal fun sportsOrigin(origin: String, packageName: String): HttpUrl? {
    val url = origin.toHttpUrlOrNull() ?: return null
    if (url.username.isNotEmpty() || url.password.isNotEmpty() ||
        url.encodedPath != "/" || url.query != null || url.fragment != null) return null
    if (url.isHttps) return url
    return url.takeIf { origin == "http://127.0.0.1:18765" && packageName == IPTV_TEST_PACKAGE }
}

@Serializable
private data class SportsPage(
    val updatedAt: Long,
    val events: JsonArray,
    val stale: Boolean = false,
    val partial: Boolean = false,
)

internal data class SportsMetadata(
    val events: List<SportsEvent> = emptyList(),
    val updatedAt: Long? = null,
    val partial: Boolean = false,
    val stale: Boolean = false,
)

private const val MAX_PAGE_BYTES = 4L * 1024 * 1024
internal const val SPORTS_REFRESH_SECONDS = 120L
private const val RETAIN_SECONDS = 12 * 3600L

// A date may have been served from the two-minute client cache. After
// playback or sleep, don't show that old "Live" status during revalidation.
internal fun SportsMetadata.forDisplay(checkedAt: Long, now: Long): SportsMetadata =
    if (!stale && updatedAt != null && now - checkedAt !in 0..(2 * SPORTS_REFRESH_SECONDS)) copy(stale = true) else this

// Only an up-to-date status can outlast an EPG slot. A live fight card
// doesn't establish that a particular prelim or main-card feed is still on.
internal fun SportsMetadata.confirmedLiveGames(checkedAt: Long, now: Long): Set<String> {
    if (updatedAt == null || forDisplay(checkedAt, now).stale) return emptySet()
    return buildSet {
        for (event in events) {
            if (!event.local && !event.isFight && event.status == SportsStatus.LIVE) add(event.id)
        }
    }
}

private val sportsJson = Json { ignoreUnknownKeys = true; coerceInputValues = true }

internal fun decodeSportsPage(body: String, day: LocalDate): SportsMetadata {
    val page = sportsJson.decodeFromString<SportsPage>(body)
    require(page.updatedAt > 0 && page.events.size <= 6_000)
    val start = day.toEpochDay() * 86_400L
    var partial = page.partial
    val events = page.events.mapNotNull { item ->
        // A single bad row should not hide the other sports.
        try {
            val event = sportsJson.decodeFromJsonElement<SportsEvent>(item)
            require(event.id.isNotBlank() && event.id.length <= 128 && event.title.length in 1..320)
            if (event.league in raceLeagues || event.race != null) {
                require(event.validRace(day))
                return@mapNotNull event
            }
            require(event.league in sportsLeagues && event.start in start until start + 86_400L)
            require(event.end == null || event.end > event.start)
            require(event.bouts.size <= 100 && event.segments.size <= 30)
            if (event.league == "AEW") {
                // Wrestling schedules describe broadcasts, not games or individual bouts.
                require(event.title.startsWith("AEW ") && event.title.drop(4).isNotBlank())
                require(event.home == null && event.away == null && event.bouts.isEmpty() &&
                    event.homeScore == null && event.awayScore == null && event.result == null)
            } else {
                require(event.isFight || (!event.home?.name.isNullOrBlank() && !event.away?.name.isNullOrBlank()))
            }
            event
        } catch (_: IllegalArgumentException) {
            partial = true
            null
        }
    }
    // A quiet day can clear the slate. A payload with no readable rows
    // must go through the same stale-cache path as a broken connection.
    require(page.events.isEmpty() || events.isNotEmpty())
    return SportsMetadata(events, page.updatedAt, partial, page.stale)
}

private data class SportsReply(val data: SportsMetadata, val supportsRacing: Boolean)

private suspend fun fetchSportsPage(origin: HttpUrl, day: LocalDate, iptvTest: Boolean, format: Int): SportsReply? =
    suspendCancellableCoroutine { continuation ->
        val url = origin.newBuilder().addPathSegments("v1/events").addQueryParameter("date", day.toString()).build()
        // Both formats support AEW. Only the test package can opt into simulated listings.
        val version = if (iptvTest) "$format-iptvtest" else format.toString()
        val call = sportsHttp.newCall(Request.Builder().url(url).header("X-Silora-Sports", version).build())
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = continuation.resume(null)

            override fun onResponse(call: Call, response: Response) {
                val page = try {
                    response.use {
                        val source = it.body?.source()
                        if (!iptvTest && it.header("X-Silora-Diagnostics") == "1") null
                        else if (!it.isSuccessful || source == null || source.request(MAX_PAGE_BYTES + 1)) null
                        else SportsReply(decodeSportsPage(source.readUtf8(), day), it.header("X-Silora-Sports") == "3")
                    }
                } catch (_: IOException) {
                    null
                } catch (_: IllegalArgumentException) {
                    null
                }
                continuation.resume(page)
            }
        })
    }

/** Owned by one guide. Requests carry a UTC date and a fixed format marker. */
internal class SportsCalendar(
    private val origin: HttpUrl?,
    packageName: String = "",
    private val fetch: (suspend (HttpUrl, LocalDate) -> SportsMetadata?)? = null,
) {
    private val testClient = packageName == IPTV_TEST_PACKAGE
    private var retryRacingAt = 0L

    private suspend fun load(url: HttpUrl, day: LocalDate, now: Long): SportsMetadata? {
        if (fetch != null) return fetch.invoke(url, day)
        // Older gateways silently return their pre-AEW lineup for an unknown
        // marker. Only retry a valid unversioned reply, never a network error.
        if (now < retryRacingAt) return fetchSportsPage(url, day, testClient, 2)?.data
        val reply = fetchSportsPage(url, day, testClient, 3) ?: return null
        if (reply.supportsRacing) return reply.data
        retryRacingAt = now + 15 * 60
        return fetchSportsPage(url, day, testClient, 2)?.data ?: reply.data.copy(partial = true)
    }

    private data class Saved(
        val page: SportsMetadata?,
        val fetched: Long,
        val retryAfter: Long,
        val checked: Long = fetched,
    )
    private val pages = linkedMapOf<LocalDate, Saved>()
    // Reopening a guide on a cache hit must not postpone the next score check.
    var checkedAt = 0L
        private set

    private suspend fun page(day: LocalDate, now: Long, force: Boolean): SportsMetadata? {
        val old = pages[day]?.takeIf { now >= it.fetched && now - it.fetched < RETAIN_SECONDS }
        if (!force && old != null && now < old.retryAfter) return old.page
        val result = load(origin ?: return null, day, now)
        val saved = if (result != null) {
            // A final-only page cannot need live scores. A manual refresh can
            // still pick up corrections or a later addition to the schedule.
            val complete = !result.stale && !result.partial && result.events.isNotEmpty() &&
                result.events.all { it.status == SportsStatus.FINAL || it.status == SportsStatus.CANCELED }
            Saved(result, now, if (complete) Long.MAX_VALUE else now + SPORTS_REFRESH_SECONDS)
        } else {
            Saved(old?.page?.copy(stale = true), old?.fetched ?: now, now + 30, checked = now)
        }
        pages[day] = saved
        while (pages.size > 12) pages.remove(pages.keys.first())
        return saved.page
    }

    suspend fun read(from: Long, until: Long, now: Long, force: Boolean = false): SportsMetadata = coroutineScope {
        if (origin == null) {
            checkedAt = now
            return@coroutineScope SportsMetadata()
        }
        // Include games in progress at local midnight. DST days can cross three UTC dates.
        val first = Instant.ofEpochSecond(from - 8 * 3600).atZone(ZoneOffset.UTC).toLocalDate()
        val last = Instant.ofEpochSecond(until - 1).atZone(ZoneOffset.UTC).toLocalDate()
        val dates = generateSequence(first) { it.plusDays(1) }.takeWhile { !it.isAfter(last) }.toList()
        val available = dates.map { async { page(it, now, force) } }.awaitAll().filterNotNull()
        // A final-only page can be retained for hours. Only active dates
        // determine when to poll again. Keep the normal cadence on errors.
        checkedAt = dates.minOf { date ->
            pages[date]?.takeUnless { it.retryAfter == Long.MAX_VALUE }?.checked ?: now
        }
        SportsMetadata(
            // An event can move between UTC days while an older day is offline.
            // Prefer the new fixture even when its UTC page sorts after the old one.
            events = available.sortedWith(compareBy<SportsMetadata> { it.stale }.thenByDescending { it.updatedAt })
                .flatMap { it.events }.distinctBy { it.id },
            updatedAt = available.mapNotNull { it.updatedAt }.minOrNull(),
            partial = available.size != dates.size || available.any { it.partial },
            stale = available.any { it.stale },
        )
    }
}
