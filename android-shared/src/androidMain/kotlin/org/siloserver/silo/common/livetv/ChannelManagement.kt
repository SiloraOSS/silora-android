package org.siloserver.silo.common.livetv

/** Resolve the saved order against current provider metadata, including any new streams. */
fun List<LiveChannel>.inGuideOrder(order: List<ChannelKey>): List<LiveChannel> {
    if (order.isEmpty()) return this
    val remaining = associateByTo(LinkedHashMap(size)) { it.key }
    return buildList(size) {
        for (id in order) remaining.remove(id)?.let { add(it) }
        addAll(remaining.values)
    }
}

private val feedQuality = Regex("""(?i)\b(?:4k|8k|uhd|fhd|hd|sd|2160p|1080[pi]|720p|hdr(?:10)?|hevc|60fps)\b""")
private val separators = Regex("""[\s|:()\[\]{}/_-]+""")
private val regionPrefix = Regex("""(?i)^(?:US|USA|UK|CA) """)

fun epgSearchName(name: String): String {
    val clean = separators.replace(feedQuality.replace(name, " "), " ").trim()
    return regionPrefix.replaceFirst(clean, "").ifBlank { name }
}

fun epgMatches(
    target: Long,
    query: String,
    channels: List<LiveChannel>,
    ids: Map<Long, String>,
    customNames: Map<Long, String> = emptyMap(),
): List<LiveChannel> {
    val term = query.trim()
    if (term.isEmpty()) return channels.filter { it.id != target }
    val tokens = term.split(Regex("""\s+"""))
    val exact = mutableListOf<LiveChannel>()
    val variants = mutableListOf<LiveChannel>()
    val other = mutableListOf<LiveChannel>()
    for (item in channels) {
        if (item.id == target) continue
        val id = ids[item.id]
        val custom = customNames[item.id]
        val matches = tokens.all { token ->
            custom?.contains(token, true) == true || item.name.contains(token, true) ||
                item.originalName?.contains(token, true) == true || id?.contains(token, true) == true
        }
        if (!matches) continue
        when {
            custom.equals(term, true) || item.name.equals(term, true) ||
                item.originalName.equals(term, true) || id.equals(term, true) -> exact.add(item)
            epgSearchName(item.name).equals(term, true) -> variants.add(item)
            else -> other.add(item)
        }
    }
    return exact + variants + other
}
