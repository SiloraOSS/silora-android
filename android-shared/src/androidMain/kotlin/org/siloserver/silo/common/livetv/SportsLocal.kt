package org.siloserver.silo.common.livetv

/** Never index a city by itself. Generate league-specific short forms only
 * when they remain unambiguous on both sides of a matchup. */
private val proLeagues = setOf("NFL", "NBA", "NHL", "MLB")
private val nicknames = listOf(
    "trail blazers", "golden knights", "maple leafs", "blue jackets", "red wings",
    "red sox", "white sox", "blue jays",
)
private val alternativeNames = mapOf(
    "philadelphia 76ers" to "sixers",
    "oklahoma city thunder" to "okc thunder",
    "portland trail blazers" to "blazers",
    "golden state warriors" to "gs warriors",
    "manchester city" to "man city",
    "tottenham hotspur" to "tottenham",
    "paris saint germain" to "psg",
    "internazionale" to "inter milan",
    "bayern munchen" to "bayern munich",
    "borussia dortmund" to "dortmund",
    "los angeles fc" to "lafc",
    "new york city fc" to "nycfc",
    "inter miami cf" to "inter miami",
)

// Expand only known club identities, in both directions for local listings.
// Never generate these by taking a first word or dropping "Town" or "United".
private val clubIndex = buildMap<String, Pair<String, Set<String>>> {
    fun club(league: String, vararg names: String) {
        val entry = league to names.toSet()
        for (name in names) put(name, entry)
    }
    club("EPL", "brighton and hove albion", "brighton")
    club("EPL", "ipswich town", "ipswich")
    club("EPL", "manchester united", "man united", "man utd", "manchester utd")
    club("EPL", "nottingham forest", "nottm forest", "nottingham")
    club("BUNDESLIGA", "freiburg", "sc freiburg")
    club("BUNDESLIGA", "stuttgart", "vfb stuttgart")
    club("BUNDESLIGA", "union berlin", "fc union berlin", "1 fc union berlin")
    club("BUNDESLIGA", "hoffenheim", "tsg hoffenheim", "tsg 1899 hoffenheim")
    club("BUNDESLIGA", "schalke 04", "schalke", "fc schalke 04")
    club("BUNDESLIGA", "borussia monchengladbach", "monchengladbach", "gladbach")
    club("LALIGA", "atletico madrid", "atletico de madrid")
    club("LALIGA", "celta vigo", "celta de vigo", "celta")
    club("LALIGA", "rayo vallecano", "rayo")
    club("LALIGA", "deportivo de a coruna", "deportivo de la coruna", "deportivo la coruna")
}

internal fun clubNames(league: String, name: String): Set<String> {
    val (domestic, names) = clubIndex[name] ?: return emptySet()
    return if (league == domestic || league == "UCL") names else emptySet()
}

internal val schoolLeagues = setOf("NCAAF", "NCAAB", "WNCAAB")
internal fun String.withoutWomensQualifier() =
    removePrefix("women ").removePrefix("womens ").removeSuffix(" women").removeSuffix(" womens")

internal val collegeSuffix = Regex(
    """ (?:fighting irish|blue devils|golden eagles|crimson tide|tar heels|nittany lions|red raiders|""" +
        """wolverines|trojans|wildcats|huskies|bulldogs|tigers|buckeyes|bruins|gators|longhorns|bears|jayhawks|cyclones|""" +
        """seminoles|cougars|eagles)$""",
)

// At the start of a school name St. means Saint. At the end it means
// State. Preserve both the institution and any campus qualifiers.
private fun MutableSet<String>.addSchool(school: String) {
    add(school)
    val base = school.replace(collegeSuffix, "")
    add(base)
    when {
        base.startsWith("saint ") -> add("st " + base.removePrefix("saint "))
        base.startsWith("st ") -> add("saint " + base.removePrefix("st "))
    }
    when {
        base.endsWith(" state") -> add(base.removeSuffix(" state") + " st")
        base.endsWith(" st") -> add(base.removeSuffix(" st") + " state")
    }
}

internal val schoolRank = Regex("""(?i)(?<![\p{L}\d])(?:(?:#\s*|no\.?\s*)\d{1,2}|\(#?\d{1,2}\))\s+(?=\p{L})""")

internal fun SportsParticipant.asTeam(league: String): SportsTeam {
    val full = sportsWords(name)
    val variants = aliases.toMutableSet()
    alternativeNames[full]?.let(variants::add)
    when {
        league in proLeagues && ' ' in full -> {
            val short = nicknames.firstOrNull { full.endsWith(" $it") } ?: full.substringAfterLast(' ')
            if (short.length >= 3 && short.any(Char::isLetter)) variants.add(short)
            if (full.startsWith("los angeles ")) variants.add("la $short")
            if (full.startsWith("new york ")) variants.add("ny $short")
        }
        league == "WNCAAB" -> variants.addSchool(full.withoutWomensQualifier())
        league in schoolLeagues -> variants.addSchool(full.removeSuffix(" women").removeSuffix(" men"))
        league == "UFC" || league == "BOXING" -> {
            val surname = full.removeSuffix(" jr").removeSuffix(" sr").substringAfterLast(" ")
            if (surname.length >= 3) variants.add(surname)
        }
        else -> {
            variants.addAll(clubNames(league, full))
            val club = full.removePrefix("fc ").removeSuffix(" fc").removeSuffix(" cf")
            if (club.length >= 4) variants.add(club)
        }
    }
    return SportsTeam(name, variants)
}

internal fun SportsTeam.matches(other: SportsTeam): Boolean {
    val left = sportsWords(name)
    val right = sportsWords(other.name)
    return left == right || aliases.any { sportsWords(it) == right } || other.aliases.any { sportsWords(it) == left }
}

internal fun SportsEvent.asGame(): SportsGame? {
    val first = home?.asTeam(league) ?: return null
    val second = away?.asTeam(league) ?: return null
    return SportsGame(id, league, start, first, second)
}

internal val fixtureNumber = Regex("""(?i)\bgame\s*#?\s*(\d+)\b""")
internal val explicitPair = Regex("""(?i)\b(?:vs?|versus|at)\b\.?|@""")
internal val pairSeparator = Regex("""(?i)(?:\b(?:vs?|versus|at)\b\.?|@|(?<=\s)[–—/-](?=\s))""")
// Some guides append decorative superscripts directly to an opponent.
// They are station labels, never part of a team name or evidence of play.
private val providerBadge = Regex("""ᴸᶦᵛᵉ|ᴸᴵⱽᴱ|ᴺᵉʷ|ᴺᴱᵂ|ᵁ?ᴴᴰ""")
internal fun String.withoutSportsBadges() =
    if (all { it.code < 128 }) this else replace(providerBadge, " ")

private val extra = Regex(
    """(?i)\([^)]{0,80}\)|\[[^]]{0,80}]|\b(?:4k|8k|uhd|fhd|hd|sd|2160p|1080[pi]|720p|60fps|live|""" +
        """early prelim(?:s|inaries)?|prelim(?:s|inaries)?|main card|under ?card|main event|home feed|away feed)\b""",
)
private val leading = Regex("""(?i)^(?:[a-z] ?)?#?\d{1,3}(?:\s*[:|.-]\s*|\s+)""")
private val suffix = Regex("""(?i)^\s*(?:[CEPM][DS]?T|GMT|UTC)\b""")
private val name = Regex("""[\p{L}\d][\p{L}\d \-'.’&]{1,63}""")
private const val monthName = """(?:Jan(?:uary)?|Feb(?:ruary)?|Mar(?:ch)?|Apr(?:il)?|May|Jun(?:e)?|Jul(?:y)?|""" +
    """Aug(?:ust)?|Sep(?:t|tember)?|Oct(?:ober)?|Nov(?:ember)?|Dec(?:ember)?)\.?"""
private const val dayNumber = """(?:0?[1-9]|[12]\d|3[01])(?:st|nd|rd|th)?"""
private val dateSide = Regex("""(?i)(?:$dayNumber[\s-]+$monthName|$monthName[\s-]+$dayNumber)(?:[\s-]+\d{4})?""")
private val outcome = Regex("""(?i)\b(?:won|wins?|winner|defeats?|def\.|by KO|TKO|knockout|decision|stoppage|final score)\b""")
private val invalidSide = setOf(
    "tba", "tbd", "unknown", "team", "network", "live", "espn", "ppv", "bye", "news", "now", "noon", "today", "midnight",
)
private val campusCode = Regex("""\(([A-Za-z]{2})\)""")
private val broadcastLanguage = Regex("""(?i)\s+(?:spanish|english)$""")
private val broadcastHeading = Regex("""(?i)^(?:football|basketball|hockey|baseball|soccer)\s+[-–—:|]\s+""")
private val schoolTail = Regex(
    collegeSuffix.pattern.removeSuffix("$") + """\b| (?:f?hd|uhd|sd|live|abc|cbs|espn\d*|fox|nbc|home|away|national)\b| \d""",
)

// Only peel off known mascots and broadcast labels. "Michigan State" or
// "Michigan Tech" cannot be reduced to a school called "Michigan".
internal fun schoolSuffixAllowed(suffix: String) = schoolTail.matchesAt(suffix, 0)
private val ambiguousMarket = setOf("la", "ny", "nyc", "los angeles", "new york", "chicago", "manchester", "milan")

/** Extract both sides only from an explicit matchup. This fallback is deliberately
 * narrower than matching against a verified schedule. Never display raw EPG prose. */
internal fun localPair(label: String): Pair<SportsParticipant, SportsParticipant>? {
    if (label.length > 320 || sportsExcluded.containsMatchIn(label) || outcome.containsMatchIn(label)) return null
    val clean = extra.replace(feedDate.replace(label.withoutSportsBadges(), " "), " ")
    val clock = feedClock.find(clean)
    val text = if (clock == null) clean else clean.take(clock.range.first) + " " +
        clean.substring(clock.range.last + 1).replaceFirst(suffix, "")
    val match = text.trim(' ', '|', '-', ':', '—', '–', '•', '·')
    // Dashes and slashes often separate a station from its region. They
    // may corroborate a known pair but cannot establish a new pairing.
    val split = explicitPair.find(match) ?: return null
    if (split.next() != null) return null
    val leftLabel = match.take(split.range.first).substringAfterLast(':').substringAfterLast('|')
        .substringAfterLast(',').trim()
    val left = leftLabel.replaceFirst(leading, "").trim()
    val right = match.substring(split.range.last + 1).substringBefore('|').substringBefore(',')
        .trim().trimEnd('.').trim()
    if (!name.matches(left) || !name.matches(right) || left.equals(right, true)) return null
    // A provider's "@" can introduce an airtime. Check the original left side
    // too when the channel prefix rule shortened "20 Dec" to "Dec".
    if (left != leftLabel && dateSide.matches(leftLabel)) return null
    if (dateSide.matches(left) || dateSide.matches(right)) return null
    if (listOf(left, right).any { it.count(Char::isLetter) < 2 || sportsWords(it) in invalidSide }) return null
    return SportsParticipant(left) to SportsParticipant(right)
}

internal fun localTeamEvent(
    label: String,
    start: Long,
    end: Long?,
    hint: String? = null,
): SportsEvent? {
    val league = sportsCompetition(label) ?: hint ?: return null
    if (league == "UFC" || league == "BOXING" || league == "AEW" || league == "WNBA" ||
        league == "college basketball" || league == "unsupported") return null
    if (start == 0L && fixtureNumber.containsMatchIn(label)) return null
    val marker = sportsLeagueLabel.find(label)
    val body = when {
        marker == null -> label
        marker.range.last < (pairSeparator.find(label)?.range?.first ?: return null) ->
            label.substring(marker.range.last + 1).trimStart(' ', '|', ':', '-').replaceFirst(broadcastHeading, "")
        else -> label.take(marker.range.first)
    }
    val teams = when (league) {
        in schoolLeagues -> campusCode.replace(schoolRank.replace(body, ""), "$1")
        in soccerLeagues -> body.replace(broadcastLanguage, "")
        else -> body
    }
    val (first, second) = localPair(teams) ?: return null
    val names = listOf(sportsWords(first.name), sportsWords(second.name))
    if (league in schoolLeagues && names.any { collegeSuffix.matches(" $it") }) return null
    if ((league in proLeagues || league == "EPL") && names.any { it in ambiguousMarket }) return null
    val pair = names.sorted().joinToString("|")
    return SportsEvent("local:$league:$start:$pair", league, start, "${first.name} vs ${second.name}",
        home = second, away = first, end = end, local = true)
}
