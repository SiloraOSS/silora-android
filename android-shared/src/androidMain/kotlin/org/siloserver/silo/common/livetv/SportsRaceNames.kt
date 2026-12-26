package org.siloserver.silo.common.livetv

// Use the same identity in search, the XMLTV scan, original slot names,
// playlist-specific groups and ranking. Never rewrite a provider's label.
internal fun raceWords(text: String) = sportsWords(text).replace("o reilly", "oreilly")

private data class SeriesNames(
    val phrases: List<String>,
    val short: List<String> = emptyList(),
)

private val seriesNames = mapOf(
    "NASCAR_CUP" to SeriesNames(listOf("Monster Energy NASCAR Cup Series", "NASCAR Cup Series", "NASCAR Cup",
        "Sprint Cup Series", "Sprint Cup", "Nextel Cup Series", "Nextel Cup", "Winston Cup Series",
        "Winston Cup", "Monster Energy Cup Series"), listOf("NCS", "Cup Series", "Cup")),
    "NASCAR_OREILLY" to SeriesNames(listOf("NASCAR O'Reilly Auto Parts Series", "O'Reilly Auto Parts Series",
        "O'Reilly Series", "NASCAR O'Reilly", "NASCAR Xfinity Series", "Xfinity Series", "NASCAR Xfinity",
        "Nationwide Series", "Busch Grand National Series", "Busch Series"),
        listOf("NOAPS", "NXS", "NNS", "Xfinity", "O'Reilly")),
    "NASCAR_TRUCK" to SeriesNames(listOf("NASCAR Craftsman Truck Series", "Craftsman Truck Series",
        "NASCAR Truck Series", "NASCAR Trucks", "Camping World Truck Series", "Gander Outdoors Truck Series",
        "Gander RV & Outdoors Truck Series", "SuperTruck Series", "Craftsman Trucks"),
        listOf("NCTS", "NCWTS", "Trucks", "Truck Series")),
    "F1" to SeriesNames(listOf("Formula 1", "Formula One", "Formula1", "F1")),
    "INDYCAR" to SeriesNames(listOf("NTT IndyCar Series", "IndyCar Series", "IndyCar", "Indy Car")),
    "MOTOGP" to SeriesNames(listOf("MotoGP", "Moto GP")),
)

private val aliases = seriesNames.flatMap { (id, names) -> names.phrases.map { raceWords(it) to id } }.toMap()
private val shortNames = seriesNames.flatMap { (id, names) -> names.short.map { raceWords(it) to id } }.toMap()
private fun phrases(words: Collection<String>) =
    Regex(words.sortedByDescending { it.length }.joinToString("|", """\b(?:""", """)\b""") {
        // "NASCAR Xfinity 500" names a race sponsor, not a series.
        val guard = when (it) {
            "nascar xfinity", "nascar oreilly" -> """(?! (?:auto parts )?\d{3}\b)"""
            else -> ""
        }
        Regex.escape(it) + guard
    })
private val fullSeries = phrases(aliases.keys)
private val shortSeries = phrases(shortNames.keys)
private val otherSeries = Regex(
    """\b(?:formula ?(?:[23e]|two|three)|f[23]|f1 academy|moto ?[23e]|indy ?nxt|indy lights|arca|enascar|""" +
        """nascar (?:canada|mexico|euro|local racing)|superbike|imsa|nhra)\b""",
)
private val nascar = Regex("""\bnascar\b""")
private val sponsorRace = Regex("""\b(?:oreilly(?: auto parts)?|xfinity) \d{3}\b""")
private val tag = Regex("""\b(?:nascar|fia|live|uhd|fhd|hd|sd|4k|1080p|720p|coverage|motorsports?)\b""")
private val spaces = Regex("""\s+""")
private val slot = Regex("""^(?:(?:us|usa|uk|ca|sports|event|game|channel|feed|stream|ppv|[0-9]{1,2})\s+)+""")
private val year = Regex("""\b20\d\d\b""")

internal const val RACE_CONFLICT = "unsupported motorsport"

// A sponsor alone is not a series. Short names need NASCAR context and
// cannot turn the Cup race "Xfinity 500" into a second-tier event.
internal fun raceSeries(words: String, context: String = ""): String? {
    if (otherSeries.containsMatchIn(words)) return RACE_CONFLICT
    val explicit = fullSeries.findAll(words).mapNotNull { aliases[it.value] }.distinct().toList()
    if (explicit.size > 1) return RACE_CONFLICT
    if (explicit.isNotEmpty()) return explicit.single()
    if (!nascar.containsMatchIn(words) && !nascar.containsMatchIn(context) &&
        fullSeries.find(context)?.let { aliases[it.value]?.startsWith("NASCAR_") } != true) return null
    val codes = shortSeries.findAll(sponsorRace.replace(words, " ")).mapNotNull { shortNames[it.value] }.distinct().toList()
    return if (codes.size > 1) RACE_CONFLICT else codes.singleOrNull()
}

internal fun raceBody(words: String, series: String?): String {
    var body = fullSeries.replace(words, " ")
    if (series != null && series.startsWith("NASCAR_")) {
        body = shortSeries.replace(body) {
            if (shortNames[it.value] == series && !sponsorRace.matchesAt(body, it.range.first)) " " else it.value
        }
    }
    return body.replace(tag, " ").replace(year, " ").replace(spaces, " ").trim().replaceFirst(slot, "")
        .removePrefix("at ").trim()
}

private val gp = Regex("""\b(?:grand prix|gp)\b""")
private val indy500 = Regex("""\b(?:\d+(?:th|st|nd|rd) running of the )?(?:indianapolis|indy) 500\b""")
private val nation = mapOf(
    "chinese" to "china", "japanese" to "japan", "spanish" to "spain", "australian" to "australia",
    "british" to "great britain", "italian" to "italy", "canadian" to "canada", "mexican" to "mexico",
    "dutch" to "netherlands", "brazilian" to "brazil", "united states" to "usa",
)

internal fun meetingKey(words: String): String {
    val base = words.replace(indy500, "indy 500").replace(gp, " ").replace(spaces, " ").trim()
        .removePrefix("of ").removeSuffix(" race")
    return nation[base] ?: base
}

internal fun sessionKey(series: String?, key: String): String =
    if (series == "F1" || series == "INDYCAR") key.removePrefix("free ") else key

internal fun SportsEvent.raceSearchTerms(): List<String> = buildList {
    val names = seriesNames[league] ?: return@buildList
    addAll(names.phrases)
    addAll(names.short)
    race?.venue?.takeUnless(::sportsOutcome)?.let(::add)
    val session = raceSessionLabel()
    add(session)
    val n = session.substringAfterLast(' ').toIntOrNull()
    if (n != null && "practice" in session) add("FP$n")
    if (n != null && "qualifying" in session) add("Q$n")
    if (session == "sprint qualifying") addAll(listOf("Sprint Shootout", "SQ"))
    if (!sportsOutcome(title)) add(meetingKey(raceWords(raceMeeting())))
}

// Preserve F1, FP2 and Q1 without loading every title with an apostrophe.
// The separate Reilly token covers both ASCII and typographic punctuation.
internal class RaceWords(events: List<SportsEvent>) {
    private val filter = SportsWordFilter(literal = true, digits = true)
    init {
        for (name in aliases.keys + shortNames.keys) filter.add(name.substringBefore(' '))
        for (word in listOf("nascar", "motorsport", "motorsports", "reilly", "indy", "daytona", "gp", "grand",
            "sprint", "practice", "qualifying", "quali", "sq", "fast", "test", "testing", "race")) filter.add(word)
        for (n in 1..9) {
            filter.add("fp$n")
            filter.add("q$n")
        }
        for (event in events) if (event.race != null) {
            for (label in listOfNotNull(event.title, event.race.venue)) {
                raceWords(label).split(' ').filter { it.length >= 3 }.forEach(filter::add)
            }
        }
    }

    fun possible(label: String) = label.length <= 320 && filter.possible(label)
}
