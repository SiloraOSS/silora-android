package org.siloserver.silo.tv.dvr

import okhttp3.HttpUrl

/** Only a self-contained, unencrypted live MPEG-TS rendition can be replayed without a provider. */
internal class DvrSegment(
    val url: HttpUrl,
    val sequence: Long,
    val durationMs: Long,
    val discontinuity: Boolean,
    val gap: Boolean,
)

internal class DvrPlaylist(
    val url: HttpUrl,
    val segments: List<DvrSegment>,
    val targetMs: Long,
    val ended: Boolean,
)

internal class DvrHls(private val read: (HttpUrl) -> Pair<HttpUrl, String>) {
    private fun unsupported(): Nothing = throw DvrFailure(DvrIssue.Unsupported)
    private class Variant(val url: HttpUrl, val bandwidth: Long, val audio: String?)

    /** Pin the chosen media playlist after redirects. No segment or key requests are made here. */
    fun load(url: HttpUrl, master: Boolean = true): DvrPlaylist {
        val (base, body) = read(url)
        val lines = body.removePrefix("\uFEFF").lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.iterator()
        if (!lines.hasNext() || lines.next() != "#EXTM3U") unsupported()
        var sequence = 0L
        var target = 0L
        var duration: Long? = null
        var gap = false
        var discontinuity = false
        var ended = false
        var variant: String? = null
        val variants = mutableListOf<Variant>()
        val embeddedAudio = mutableSetOf<String>()
        val segments = mutableListOf<DvrSegment>()
        for (line in lines) {
            val value = line.substringAfter(':', "")
            when (line.substringBefore(':')) {
                "#EXT-X-STREAM-INF" -> {
                    if (!master || segments.isNotEmpty() || variant != null || duration != null) unsupported()
                    variant = value
                }
                "#EXT-X-MEDIA" -> {
                    // A rendition without a URI is carried in the selected TS stream.
                    if (AUDIO_TYPE.containsMatchIn(value) && !URI.containsMatchIn(value)) {
                        embeddedAudio += GROUP.find(value)?.groupValues?.get(1) ?: unsupported()
                    }
                }
                "#EXT-X-KEY", "#EXT-X-SESSION-KEY" -> if (value != "METHOD=NONE") unsupported()
                "#EXT-X-MAP", "#EXT-X-BYTERANGE", "#EXT-X-I-FRAMES-ONLY", "#EXT-X-SKIP", "#EXT-X-DEFINE" -> unsupported()
                "#EXT-X-PLAYLIST-TYPE" -> if (value != "EVENT") unsupported()
                "#EXT-X-TARGETDURATION" -> target = (value.toLongOrNull()?.takeIf { it in 1..120 } ?: unsupported()) * 1000
                "#EXT-X-MEDIA-SEQUENCE" -> {
                    if (segments.isNotEmpty()) unsupported()
                    sequence = value.toLongOrNull()?.takeIf { it >= 0 && it < Long.MAX_VALUE - 1_000_000 } ?: unsupported()
                }
                "#EXTINF" -> {
                    if (duration != null || variant != null || variants.isNotEmpty() || ended) unsupported()
                    val seconds = value.substringBefore(',').toDoubleOrNull() ?: unsupported()
                    duration = (seconds * 1000).toLong().takeIf { it in 1..120_000 } ?: unsupported()
                }
                "#EXT-X-DISCONTINUITY" -> discontinuity = true
                "#EXT-X-GAP" -> gap = true
                "#EXT-X-ENDLIST" -> ended = true
                else -> if (!line.startsWith('#')) {
                    val reference = base.resolve(line) ?: unsupported()
                    if (reference.username.isNotEmpty() || reference.password.isNotEmpty()) unsupported()
                    val attributes = variant
                    val extension = reference.pathSegments.last().substringAfterLast('.', "").lowercase()
                    if (attributes != null) {
                        val bandwidth = BANDWIDTH.find(attributes)?.groupValues?.get(1)?.toLongOrNull() ?: unsupported()
                        val audio = AUDIO.find(attributes)?.groupValues?.get(1)
                        // A broken master can point directly at media. Never fetch an
                        // identifiable segment while assessing a prospective timer.
                        if (bandwidth > 0 && extension !in MEDIA) {
                            variants += Variant(reference, bandwidth, audio)
                        }
                        variant = null
                    } else {
                        if (variants.isNotEmpty() || ended || extension in UNSUPPORTED) unsupported()
                        segments.add(DvrSegment(reference, sequence++, duration ?: unsupported(), discontinuity, gap))
                        duration = null
                        gap = false
                        discontinuity = false
                    }
                }
            }
        }
        if (variant != null || duration != null) unsupported()
        if (variants.isNotEmpty()) {
            val selected = variants.filter { it.audio == null || it.audio in embeddedAudio }
                .maxByOrNull { it.bandwidth } ?: unsupported()
            return load(selected.url, master = false)
        }
        if (target <= 0 || segments.isEmpty()) unsupported()
        return DvrPlaylist(base, segments, target, ended)
    }

    private companion object {
        val BANDWIDTH = Regex("""(?:^|,)\s*BANDWIDTH=(\d+)""")
        val AUDIO = Regex("""(?:^|,)\s*AUDIO="([^"]+)"""")
        val AUDIO_TYPE = Regex("""(?:^|,)\s*TYPE=AUDIO(?:,|$)""")
        val GROUP = Regex("""(?:^|,)\s*GROUP-ID="([^"]+)"""")
        val URI = Regex("""(?:^|,)\s*URI=""")
        val FRAGMENTED = setOf("mp4", "m4s", "m4v", "m4a", "cmfv", "cmfa", "aac", "ac3", "mp3", "vtt")
        val MEDIA = FRAGMENTED + setOf("ts", "m2ts", "mts")
        val UNSUPPORTED = FRAGMENTED + "m3u8"
    }
}
