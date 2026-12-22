package org.siloserver.silo.common.livetv

// Match evidence tells us whether a game is on a channel. An event slot,
// a team feed and a local station can all have exactly the same guide title.
internal enum class SportsChannelType { Event, Team, Network, Regional, Affiliate }

internal val sportsEventSlot = Regex(
    """\b(?:nfl|nba|wnba|mlb|nhl|ncaa[fbmw]?|college football|college basketball|mls|epl|ucl|""" +
        """premier league|la liga|bundesliga|serie a|ligue 1|liga mx|ufc|boxing|aew|ppv|dazn|fox one|espn plus) """ +
        """(?:[a-z] |game |event )?\d{1,4}\b|\bsunday ticket\b""",
)
private val teamGroup = Regex("""\b(?:nfl|nba|mlb|nhl|mls) teams?\b""")
private val regionalNetwork = Regex(
    """\b(?:yes(?: network)?|nesn|sny|msg|mnmt|monumental|marquee sports|fan ?duel sports network|""" +
    """bally sports|at and t sportsnet|nbc sports (?:bay area|boston|california|chicago|philadelphia|washington)|""" +
        """altitude sports|sportsnet (?:la|pittsburgh)|root sports)\b""",
)
private const val broadcastNetwork = """(?:abc|cbs|nbc|fox|cw|pbs|mytv|mynetworktv|telemundo|univision)"""
private val nationalFeed = Regex("""(?:$broadcastNetwork|espn\d*|fs[12])(?: east| west| national)?""")
private val localGroup = Regex(
    """\b(?:locals|local affiliates?|local channels?|local stations?|local $broadcastNetwork|$broadcastNetwork local)\b""" +
        """|^(?:us |usa )?local$""",
)
private val regionalGroup = Regex("""\b(?:regional sports|rsns?)\b""")
// Require station evidence. A city in a team name, a bare network or a
// parenthetical affiliate credit on a dedicated feed is insufficient.
private val localStation = Regex(
    """\b$broadcastNetwork ?\d{1,2}\b|\b$broadcastNetwork (?!west\b)[wk][a-z]{3}\b|""" +
        """\b(?!west\b)[wk][a-z]{3} (?:$broadcastNetwork|tv|dt\d*)\b|^(?:wabc|wcbs|wnbc|wfox|wluk|wflx|kabc|kcbs|knbc|kttv)$""",
)

internal fun SportsFeed.channelType(event: SportsEvent, group: String?): SportsChannelType {
    val name = sportsWords(epgSearchName(channel.providerName))
    val category = group?.let(::sportsWords).orEmpty()
    return when {
        sportsEventSlot.containsMatchIn(name) -> SportsChannelType.Event
        evidence == SportsEvidence.TeamChannel -> SportsChannelType.Team
        evidence == SportsEvidence.RegionalListing || regionalNetwork.containsMatchIn(name) -> SportsChannelType.Regional
        nationalFeed.matches(name) -> SportsChannelType.Network
        localGroup.containsMatchIn(category) -> SportsChannelType.Affiliate
        regionalGroup.containsMatchIn(category) -> SportsChannelType.Regional
        evidence == SportsEvidence.EventChannel || explicitPair.containsMatchIn(channel.providerName) ->
            SportsChannelType.Event
        localStation.containsMatchIn(name) -> SportsChannelType.Affiliate
        teamGroup.containsMatchIn(category) || listOfNotNull(event.home, event.away).any {
            val team = sportsWords(it.name)
            name == team || name == event.league.lowercase() + " " + team
        } -> SportsChannelType.Team
        else -> SportsChannelType.Network
    }
}

/** Stable across playlists within each tier. Classify only matched feeds
 * on the discovery worker, before display aliases and score masking. */
internal class SportsChannelOrder(listing: SportsListing, groups: Map<String, Map<String, String>>) {
    val main: List<SportsFeed>
    val affiliates: List<SportsFeed>

    init {
        val byType = listing.feeds.groupBy { feed ->
            val channel = feed.channel
            feed.channelType(listing.event, groups[channel.playlist]?.get(channel.groupId))
        }
        affiliates = byType[SportsChannelType.Affiliate].orEmpty()
        main = buildList {
            for (type in SportsChannelType.entries) {
                if (type != SportsChannelType.Affiliate) addAll(byType[type].orEmpty())
            }
        }
    }
}
