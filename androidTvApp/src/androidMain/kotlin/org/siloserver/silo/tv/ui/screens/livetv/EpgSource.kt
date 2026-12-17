package org.siloserver.silo.tv.ui.screens.livetv

import java.util.UUID
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** The URL can contain a subscription key. Store this list only with the encrypted playlist settings. */
internal data class EpgSource(
    val id: String,
    val name: String,
    val url: String?,
    val enabled: Boolean = true,
) {
    val isProvider get() = id == PROVIDER.id

    override fun toString() = "EpgSource(redacted)"

    fun externalUrl(): HttpUrl? = if (isProvider) null else url?.let { parseUrl(it) }

    companion object {
        val PROVIDER = EpgSource("provider", "", null)
        private val safeId = Regex("[A-Za-z0-9_-]{1,64}")

        private fun parseUrl(raw: String): HttpUrl? {
            if (!raw.startsWith("https://", true) && !raw.startsWith("http://", true)) return null
            if (raw.any { it.isISOControl() || it == '\\' }) return null
            return raw.toHttpUrlOrNull()?.takeIf {
                it.username.isEmpty() && it.password.isEmpty() && it.fragment == null
            }
        }

        private fun validName(name: String) = name.isNotBlank() && name.none { it.isISOControl() }

        fun external(name: String, url: String): EpgSource? {
            val label = name.trim().takeIf(::validName) ?: return null
            val address = parseUrl(url.trim()) ?: return null
            return EpgSource(UUID.randomUUID().toString(), label, address.toString())
        }

        private fun validate(sources: List<EpgSource>) {
            require(sources.count { it.isProvider } == 1)
            val ids = mutableSetOf<String>()
            for (source in sources) {
                require(safeId.matches(source.id) && source.id != "xtream" && ids.add(source.id))
                if (source.isProvider) {
                    require(source.name.isEmpty() && source.url == null)
                } else {
                    require(validName(source.name) && source.externalUrl() != null)
                }
            }
        }

        fun encode(sources: List<EpgSource>): String {
            validate(sources)
            return Json.encodeToString(sources.map { source ->
                buildMap {
                    put("id", source.id)
                    put("enabled", source.enabled.toString())
                    put("name", source.name)
                    source.url?.let { put("url", it) }
                }
            })
        }

        fun decode(raw: String?): List<EpgSource> {
            if (raw == null) return listOf(PROVIDER)
            return try {
                Json.decodeFromString<List<Map<String, String>>>(raw).map { fields ->
                    EpgSource(
                        requireNotNull(fields["id"]),
                        requireNotNull(fields["name"]),
                        fields["url"],
                        requireNotNull(fields["enabled"]).toBooleanStrict(),
                    )
                }.also(::validate)
            } catch (_: IllegalArgumentException) {
                // JSON exceptions can include the original string, including signed URLs.
                throw IllegalArgumentException("Invalid EPG sources")
            }
        }
    }
}
