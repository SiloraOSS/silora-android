package org.siloserver.silo.common.livetv

class LiveSearchQuery(text: String) {
    val term = text.trim()
    private val words = term.split(Regex("""\s+"""))
    internal val mask = words.fold(0L) { bits, word -> bits or titleMask(word) }
    fun matches(title: String) = term.isNotEmpty() && words.all { title.contains(it, ignoreCase = true) }
}

// Each pair of letters sets one bit. The scan skips titles missing a required
// pair without decoding them. Always check the full title after a possible hit.
internal fun titleMask(title: String): Long {
    var bits = 0L
    var previous = 0
    for (i in title.indices) {
        val letter = title[i].uppercaseChar().lowercaseChar().code
        if (i > 0) bits = bits or (1L shl ((previous * 31 + letter) and 63))
        previous = letter
    }
    return bits
}
