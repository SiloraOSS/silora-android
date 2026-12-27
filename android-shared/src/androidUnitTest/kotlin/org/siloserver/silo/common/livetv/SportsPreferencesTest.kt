package org.siloserver.silo.common.livetv

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.siloserver.silo.network.DefaultIdentityTransitionBarrier
import org.siloserver.silo.network.IdentityTransitionKind

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class SportsPreferencesTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val transitions = DefaultIdentityTransitionBarrier()
    private val prefs = context.getSharedPreferences("sports-choices", 0)
    private fun store(server: String = "home", account: String = "one", profile: String = "main") =
        LiveTvStore(prefs, context.filesDir, server, account, profile, transitions, transitions.generation.value)
    private val now = 1_797_752_000L
    private val a = SportsParticipant("City", "10")
    private val b = SportsParticipant("United", "12")
    private val game = SportsEvent("101", "EPL", now, "City vs United", a, b, SportsStatus.LIVE,
        homeScore = 3, awayScore = 1)
    private val fight = SportsEvent("102", "UFC", now, "UFC 418: Vega defeats Okada by KO in round 2",
        status = SportsStatus.LIVE, result = "Vega wins by KO", bouts = listOf(
            SportsBout(SportsParticipant("Vega", "10"), SportsParticipant("Okada", "20"), "Main card",
                status = SportsStatus.FINAL, result = "Vega wins by KO in round 2")))
    private fun show(
        settings: SportsPreferences = SportsPreferences(),
        delayed: Boolean = false,
        filters: SportsFilters = SportsFilters(),
        stale: Boolean = false,
        results: Map<String, SportsEvent> = emptyMap(),
        scannedMatching: SportsMatching = settings.channelMatching,
    ) = SportsPresentation(context, now, LocalDate.now(), mapOf("home" to "Primary"),
        filters, settings, delayed, stale, results, scannedMatching)

    @Test fun choicesAreProfileScopedAndASignedOutSessionCannotRecreateThem() = runBlocking {
        val original = store()
        original.sports.load()
        assertEquals(SportsPreferences(), original.sports.value)
        val choice = game.favoriteOptions().first()
        coroutineScope {
            original.sports.change(this) { it.copy(channelsOnly = false) }
            original.sports.change(this) { it.copy(showGameClock = true) }
            original.sports.change(this) { it.copy(hideScores = true) }
            original.sports.change(this) { it.copy(localAffiliates = LocalAffiliates.Hide) }
            original.sports.change(this) { it.copy(channelSort = SportsChannelSort.ByPlaylist) }
            original.sports.change(this) { it.copy(channelMatching = SportsMatching.Relaxed) }
            original.sports.change(this) { it.toggle(choice) }
        }
        assertEquals(SportsPreferences(true, false, listOf(choice), LocalAffiliates.Hide,
            SportsChannelSort.ByPlaylist, showGameClock = true, channelMatching = SportsMatching.Relaxed), store().readSports())
        assertEquals(SportsPreferences(), store(profile = "second").readSports())
        assertEquals(SportsPreferences(), store(account = "two").readSports())
        assertEquals(SportsPreferences(), store(server = "work").readSports())
        transitions.changing(IdentityTransitionKind.SIGN_OUT) { prefs.edit().clear().commit() }
        assertFailsWith<CancellationException> { original.saveSports(SportsPreferences(false)) }
        assertEquals(SportsPreferences(), store().readSports())
    }

    @Test fun scoresShowByDefaultUnlessTheSavedProfileExplicitlyHidesThem() = runBlocking {
        assertTrue(SportsGuideState().hideScores)
        assertFalse(store().readSports().hideScores)
        val legacy = Json.decodeFromString<SportsPreferences>("""{"channelsOnly":false}""")
        assertFalse(legacy.hideScores)
        assertFalse(legacy.channelsOnly)
        store().saveSports(legacy.copy(hideScores = true))
        assertTrue(store().readSports().hideScores)
        store().saveSports(legacy)
        assertEquals(legacy, store().readSports())
        assertEquals("3 – 1", show().card(SportsRowText(SportsListing(game, emptyList()))).score)
    }

    @Test fun existingProfilesDefaultToCollapsedWithoutChangingOtherChoices() {
        val old = Json.decodeFromString<SportsPreferences>("""{"hideScores":false,"channelsOnly":false}""")
        assertEquals(LocalAffiliates.Collapsed, old.localAffiliates)
        assertEquals(SportsChannelSort.Default, old.channelSort)
        assertEquals(SportsMatching.Strict, old.channelMatching)
        assertEquals(SportsMatching.Strict, SportsGuideState().channelMatching)
        assertFalse(old.includeHiddenChannels)
        assertFalse(old.showGameClock)
        assertFalse(old.hideScores)
        assertFalse(old.channelsOnly)
    }

    @Test fun approximateChannelsStayInTheirNormalOrderWithAnIndependentMarker() {
        val source = listOf(false, true, false).mapIndexed { index, fuzzy ->
            SportsFeed(LiveChannel(index.toLong(), "Sports $index", playlist = "home"),
                SportsEvidence.GuideTitle, SportsTiming.GuideStart, fuzzy = fuzzy)
        }
        val row = SportsRowText(SportsListing(game, source))
        val options = show(SportsPreferences(channelMatching = SportsMatching.Aggressive)).card(row)
        assertEquals("3 channels", options.count)
        assertEquals(source.map { it.channel }, options.feeds.map { it.channel })
        assertEquals(listOf(false, true, false), options.feeds.map { it.fuzzy })
        val lower = show(SportsPreferences(channelMatching = SportsMatching.Flexible),
            scannedMatching = SportsMatching.Aggressive).card(row)
        assertEquals(options.feeds.filterNot { it.fuzzy }, lower.feeds)
        assertEquals(lower.feeds, show().card(row).feeds)
        val higher = show(SportsPreferences(channelMatching = SportsMatching.Aggressive),
            scannedMatching = SportsMatching.Relaxed).card(row)
        assertEquals(options.feeds, higher.feeds)
        for (sort in SportsChannelSort.entries) {
            assertEquals(options.feeds, options.channelRows(sort, SportsChannelSections()))
        }
    }

    @Test fun hiddenChannelChoicesAreIndependentAcrossScreensAndProfiles() = runBlocking {
        val original = store()
        assertFalse(original.searchIncludesHiddenChannels())
        original.saveSearchIncludesHiddenChannels(true)
        assertTrue(store().searchIncludesHiddenChannels())
        assertFalse(store().readSports().includeHiddenChannels)
        original.saveSports(SportsPreferences(includeHiddenChannels = true))
        for (other in listOf(store(profile = "second"), store(account = "two"), store(server = "work"))) {
            assertFalse(other.searchIncludesHiddenChannels())
            assertFalse(other.readSports().includeHiddenChannels)
        }
        original.saveSearchIncludesHiddenChannels(false)
        assertFalse(store().searchIncludesHiddenChannels())
        assertTrue(store().readSports().includeHiddenChannels)
        transitions.changing(IdentityTransitionKind.SIGN_OUT) { prefs.edit().clear().commit() }
        assertFailsWith<CancellationException> { original.saveSearchIncludesHiddenChannels(true) }
        assertFalse(store().searchIncludesHiddenChannels())
    }

    @Test fun hiddenFeedsRespectPlaylistIdentityAndSurviveFilterResetUntilDisabled() = runBlocking {
        fun feed(playlist: String, id: Long, name: String) = SportsFeed(
            LiveChannel(id, name, playlist = playlist), SportsEvidence.GuideTitle, SportsTiming.GuideStart,
        )
        val a = feed("a", 1, "NFL 01")
        val b = feed("b", 1, "NFL 01")
        val local = feed("a", 2, "FOX 5")
        val row = SportsRowText(SportsListing(game, listOf(a, b, local)))
        val hidden = setOf(a.channel.key, local.channel.key)
        val visit = SportsGuideState.Session()
        val state = SportsGuideState(visit)
        val original = store()
        original.sports.load()
        suspend fun render(): SportsCard {
            val view = SportsPresentation(context, now, LocalDate.now(), mapOf("a" to "First", "b" to "Second"),
                visit.filters.value, store().readSports(), hiddenChannels = hidden)
            val card = view.card(row)
            val summary = view.cards(listOf(row)).single()
            assertEquals(card.count, summary.count)
            assertEquals(card.feeds.isNotEmpty(), summary.hasChannels)
            return card
        }
        assertEquals(b.channel.key, render().feeds.single().key)
        assertEquals(0, render().groupedAffiliates)
        state.choose(SportsFilter.PLAYLIST, "a")
        assertFalse(render().hasChannels)
        coroutineScope { original.sports.change(this) { it.copy(includeHiddenChannels = true) } }
        val included = render()
        assertEquals(listOf(a.channel.key, local.channel.key), included.feeds.map { it.key })
        assertEquals(1, included.groupedAffiliates)
        assertEquals("2 channels", included.count)
        state.clearFilters()
        assertEquals(setOf(a.channel.key, b.channel.key, local.channel.key), render().feeds.map { it.key }.toSet())
        coroutineScope { original.sports.change(this) { it.copy(includeHiddenChannels = false) } }
        assertEquals(b.channel.key, render().feeds.single().key)
    }

    @Test fun leagueEventSlotsPrecedeNumberedServicesAcrossAndWithinPlaylists() {
        val event = game.copy(league = "NFL", title = "Philadelphia Eagles vs Dallas Cowboys",
            home = SportsParticipant("Philadelphia Eagles"), away = SportsParticipant("Dallas Cowboys"))
        fun feed(playlist: String, id: Long, name: String, original: String? = null, fuzzy: Boolean = false) =
            SportsFeed(LiveChannel(id, name, playlist = playlist, groupId = "7", originalName = original),
                SportsEvidence.GuideTitle, SportsTiming.GuideStart, fuzzy = fuzzy)
        val dazn = feed("a", 1, "NFL 08", original = "GB-DAZN 061: NFL 08 Eagles vs Cowboys")
        val fox = feed("b", 1, "FOX ONE 06: Thursday Night Football")
        val network = feed("b", 2, "NFL Network")
        val nfl = feed("a", 2, "Game", original = "US | NFL B 04: Eagles at Cowboys (DAZN)")
        val otherLeague = feed("b", 3, "NBA 03")
        val groupOnly = feed("b", 4, "Game 02")
        val named = feed("b", 5, "Eagles vs Cowboys", fuzzy = true)
        val row = SportsRowText(SportsListing(event, listOf(dazn, fox, network, nfl, otherLeague, groupOnly, named)),
            mapOf("a" to mapOf("7" to "Sports | DAZN"), "b" to mapOf("7" to "Sports | NFL")))
        fun render(mode: SportsMatching) = SportsPresentation(context, now, LocalDate.now(),
            linkedMapOf("b" to "Second", "a" to "First"), SportsFilters(),
            SportsPreferences(channelMatching = mode),
            names = mapOf("b" to LiveNameOverrides(groups = mapOf("group-7" to "Movies")))).card(row)
        val card = render(SportsMatching.Flexible)
        assertEquals(listOf(nfl, groupOnly, named, dazn, fox, otherLeague, network).map { it.channel },
            card.feeds.map { it.channel })
        assertEquals(named.channel, card.feeds.single { it.fuzzy }.channel)
        assertEquals(card.feeds.filterNot { it.fuzzy }, render(SportsMatching.Strict).feeds)
        assertEquals(listOf(groupOnly, named, fox, otherLeague, network, nfl, dazn).map { it.channel },
            card.channelRows(SportsChannelSort.ByPlaylist, SportsChannelSections())
                .filterIsInstance<SportsChoice>().map { it.channel })
    }

    @Test fun eventSlotPriorityFollowsTheCompetitionAndKeepsOtherTiersIntact() {
        fun type(league: String, name: String, group: String? = null) =
            SportsFeed(LiveChannel(1, name), SportsEvidence.GuideTitle, SportsTiming.GuideStart)
                .channelType(game.copy(league = league), group)
        for ((league, name) in listOf("NFL" to "Sunday Ticket 03", "NBA" to "NBA 05",
            "NCAAF" to "College Football 01", "WNCAAB" to "WNCAAB 03", "EPL" to "Premier League 04",
            "UCL" to "Champions League 05", "UFC" to "UFC 324", "AEW" to "AEW 02")) {
            assertEquals(SportsChannelType.LeagueEvent, type(league, name), name)
        }
        assertEquals(SportsChannelType.Event, type("EPL", "NFL 04", "Sports | EPL"))
        assertEquals(SportsChannelType.Event, type("NFL", "DAZN 03: NFL 04", "Sports | NFL"))
        assertEquals(SportsChannelType.Event, type("NFL", "Prime Video: NFL 04", "Sports | NFL"))
        assertEquals(SportsChannelType.Event, type("NFL", "NFL Network: Eagles vs Cowboys", "Sports | NFL"))
        assertEquals(SportsChannelType.Event, type("NFL", "ESPN: Eagles vs Cowboys", "Sports | NFL"))
        assertEquals(SportsChannelType.LeagueEvent, type("NFL", "NFL Sunday Ticket 03"))
        assertEquals(SportsChannelType.Network, type("NFL", "CBS", "Sports | NFL"))
        assertEquals(SportsChannelType.Affiliate, type("NFL", "FOX 11 Green Bay", "Sports | NFL"))
        assertEquals(SportsChannelType.Team, type("NFL", "Green Bay", "NFL Teams"))
    }

    @Test fun rankAcrossPlaylistsBeforeGroupingWithOriginalNamesAndPlaylistScopedGroups() {
        val event = game.copy(league = "NFL", home = SportsParticipant("Green Bay Packers"),
            away = SportsParticipant("Miami Dolphins"), title = "Green Bay Packers vs Miami Dolphins")
        fun feed(id: Long, name: String, provider: String = "home", original: String? = null) =
            SportsFeed(LiveChannel(id, name, playlist = provider, groupId = "8", originalName = original),
                SportsEvidence.GuideTitle, SportsTiming.GuideStart)
        // All have the same evidence, IDs overlap, and the viewer hides a
        // prefix. Neither the reason nor the visible name alone gives the tier.
        val station = feed(1, "Green Bay", "second")
        val regional = feed(1, "US | FanDuel Sports Network North")
        val team = feed(2, "Green Bay Packers", original = "US NFL Green Bay Packers HD")
        val eventA = feed(3, "NFL B 04: Dolphins at Packers")
        val national = feed(4, "US FOX EAST")
        val eventB = feed(1, "NFL 08", "third")
        val stationB = feed(5, "Miami", original = "FL | Miami | FOX 7 WSVN")
        val row = SportsRowText(SportsListing(event,
            listOf(station, regional, team, eventA, national, eventB, stationB)),
            mapOf("home" to mapOf("8" to "US Entertainment"), "second" to mapOf("8" to "US | Local FOX")))
        fun render(mode: LocalAffiliates, playlist: String = ""): SportsCard {
            val view = SportsPresentation(context, now, LocalDate.now(),
                mapOf("home" to "Primary", "second" to "Other", "third" to "Extra"),
                SportsFilters(playlist = playlist), SportsPreferences(localAffiliates = mode))
            val summary = view.cards(listOf(row)).single()
            val card = view.card(row)
            assertEquals(summary.count, card.count)
            assertEquals(summary.hasChannels, card.feeds.isNotEmpty())
            return card
        }
        val main = listOf(eventA, eventB, team, national, regional).map { it.channel }
        val all = main + listOf(station.channel, stationB.channel)
        val collapsed = render(LocalAffiliates.Collapsed)
        assertEquals(all, collapsed.feeds.map { it.channel })
        assertEquals("7 channels", collapsed.count)
        val sections = SportsChannelSections()
        fun SportsCard.rows() = channelRows(SportsChannelSort.Default, sections)
        assertEquals(SportsAffiliateGroup(2), collapsed.rows().last())
        assertEquals(main, collapsed.rows().filterIsInstance<SportsChoice>().map { it.channel })
        sections.toggle(SportsAffiliateGroup(2))
        assertEquals(all, collapsed.rows().filterIsInstance<SportsChoice>().map { it.channel })
        assertEquals(8, collapsed.rows().map { it.key }.distinct().size)
        val shown = render(LocalAffiliates.ShowAtEnd)
        assertEquals(all, shown.feeds.map { it.channel })
        assertEquals(shown.feeds, shown.rows())
        val hidden = render(LocalAffiliates.Hide)
        assertEquals(main, hidden.feeds.map { it.channel })
        assertEquals("5 channels", hidden.count)
        assertEquals(hidden.feeds, hidden.rows())
        val only = render(LocalAffiliates.Collapsed, "second")
        assertEquals(station.channel.key, only.rows().single().key)
        assertFalse(only.canSort)
        assertEquals(only.feeds, only.channelRows(SportsChannelSort.ByPlaylist, sections))
        assertFalse(render(LocalAffiliates.Hide, "second").hasChannels)
        assertEquals(1, render(LocalAffiliates.Collapsed, "home").groupedAffiliates)
        assertEquals(0, render(LocalAffiliates.Collapsed, "third").groupedAffiliates)
    }

    @Test fun playlistOrderUsesConfiguredSourcesAndKeepsNestedAffiliatesIndependent() {
        fun feed(playlist: String, id: Long, name: String, group: String) =
            SportsFeed(LiveChannel(id, name, playlist = playlist, groupId = group),
                SportsEvidence.GuideTitle, SportsTiming.GuideStart)
        val a = feed("a", 1, "NFL 03", "1")
        val b = feed("b", 1, "NFL 04", "1")
        val network = feed("b", 2, "FOX East", "2")
        val localA = feed("a", 3, "FOX 5", "3")
        val localB = feed("b", 3, "FOX 7", "3")
        val localOnly = feed("c", 3, "FOX 9", "3")
        val row = SportsRowText(SportsListing(game, listOf(network, localA, a, localB, localOnly, b)),
            mapOf("a" to mapOf("1" to "NFL Games"), "b" to mapOf("1" to "Sunday Ticket")))
        fun render(mode: LocalAffiliates) = SportsPresentation(context, now, LocalDate.now(),
            linkedMapOf("empty" to "Missing", "b" to "Zeta", "a" to "Alpha", "c" to "Local"),
            SportsFilters(), SportsPreferences(localAffiliates = mode)).card(row)
        val card = render(LocalAffiliates.Collapsed)
        val sections = SportsChannelSections()
        fun SportsCard.grouped() = channelRows(SportsChannelSort.ByPlaylist, sections)
        val first = SportsPlaylistGroup("b", "Zeta", 3)
        val second = SportsPlaylistGroup("a", "Alpha", 2)
        val third = SportsPlaylistGroup("c", "Local", 1)
        val firstLocals = SportsAffiliateGroup(1, "b")
        val secondLocals = SportsAffiliateGroup(1, "a")
        assertTrue(card.canSort)
        assertEquals(listOf(a, b, network, localA, localB, localOnly).map { it.channel }, card.feeds.map { it.channel })
        assertEquals(listOf(first, firstLocals, second, secondLocals, third), card.grouped().filterIsInstance<SportsGroupRow>())
        assertEquals(listOf(b, network, a, localOnly).map { it.channel },
            card.grouped().filterIsInstance<SportsChoice>().map { it.channel })
        assertEquals("NFL Games", card.feeds[0].groupName)
        assertEquals("Sunday Ticket", card.feeds[1].groupName)
        assertTrue(card.feeds[1].canOmitReason)
        assertTrue(card.feeds[1].subtitle.startsWith("Zeta  ·  Sunday Ticket"))
        assertNull(card.feeds[2].groupName)
        assertFalse(card.feeds[2].canOmitReason)
        assertEquals("Zeta  ·  Guide listing", card.feeds[2].subtitle)
        sections.toggle(firstLocals)
        assertTrue(sections.expanded(firstLocals.copy(count = 2)))
        assertFalse(sections.expanded(secondLocals))
        assertEquals(card.grouped().size, card.grouped().distinctBy { it.key }.size)
        sections.toggle(first)
        assertEquals(listOf(first, second, secondLocals, third), card.grouped().filterIsInstance<SportsGroupRow>())
        assertEquals(listOf(a.channel, localOnly.channel), card.grouped().filterIsInstance<SportsChoice>().map { it.channel })
        sections.toggle(first)
        assertEquals(localB.channel, (card.grouped()[4] as SportsChoice).channel)
        assertEquals(listOf(b, network, localB, a, localA, localOnly).map { it.channel },
            render(LocalAffiliates.ShowAtEnd).grouped().filterIsInstance<SportsChoice>().map { it.channel })
        val hidden = render(LocalAffiliates.Hide)
        assertEquals(listOf("b", "a"), hidden.playlistOrder)
        assertEquals(listOf(first.copy(count = 2), second.copy(count = 1)), hidden.grouped().filterIsInstance<SportsGroupRow>())
    }

    @Test fun customNamesOnlyAffectFeedPresentationAndRespectHiddenScores() {
        val channel = LiveChannel(1, "ABC", playlist = "home", groupId = "7", originalName = "US ABC HD")
        val row = SportsRowText(SportsListing(game, listOf(SportsFeed(channel,
            SportsEvidence.GuideTitle, SportsTiming.GuideStart))), mapOf("home" to mapOf("7" to "Sports")))
        val names = mapOf<String?, LiveNameOverrides>("home" to LiveNameOverrides(
            mapOf(1L to "Team A 3–2 Team B"), mapOf("group-7" to "City wins 3-1")))
        fun choice(hide: Boolean) = SportsPresentation(context, now, LocalDate.now(), mapOf("home" to "Primary"),
            SportsFilters(), SportsPreferences(hideScores = hide), names = names).card(row).feeds.single()
        val visible = choice(false)
        assertEquals("Team A 3–2 Team B", visible.name)
        assertEquals("City wins 3-1", visible.groupName)
        assertEquals(channel, visible.channel)
        assertEquals("US ABC HD", visible.channel.providerName)
        assertEquals("Sports", row.groupName(channel))
        val hidden = choice(true)
        assertFalse("3–2" in hidden.name)
        assertNull(hidden.groupName)
        assertEquals("Live channel", channel.sportsDisplayName(true, "Live channel", names))
    }

    @Test fun groupTextObeysScorePrivacyAndDoesNotDiscardUnverifiedTiming() {
        val channel = LiveChannel(1, "ABC", playlist = "home", groupId = "7")
        val row = SportsRowText(SportsListing(game, listOf(SportsFeed(channel,
            SportsEvidence.EventChannel, SportsTiming.Unverified))),
            mapOf("home" to mapOf("7" to "City wins 3-1")))
        val hidden = show(SportsPreferences(hideScores = true)).card(row).feeds.single()
        assertNull(hidden.groupName)
        assertTrue("Time unverified" in hidden.subtitle)
        val allow = SportsPreferences(hideScores = false)
        assertEquals("City wins 3-1", show(allow).card(row).feeds.single().groupName)
        assertFalse(show(allow).card(row).feeds.single().canOmitReason)
        assertNull(show(allow, delayed = true).card(row).feeds.single().groupName)
    }

    @Test fun stationCreditsAndMarketNamesDoNotTurnDedicatedOrNationalFeedsIntoLocals() {
        fun type(name: String, category: String? = null) =
            SportsFeed(LiveChannel(1, name), SportsEvidence.GuideDescription, SportsTiming.GuideStart)
                .channelType(game, category)
        for (name in listOf("US FOX ONE 06: 13:00 Dolphins at Packers (FOX WFLX)", "NFL SD 01",
            "GB-DAZN 061: 18:00 UTC Dolphins vs Packers", "NFL Sunday Ticket 03")) {
            assertEquals(SportsChannelType.Event, type(name), name)
        }
        for (name in listOf("US FOX WEST", "ABC East", "NBC", "ESPN", "FS1", "FOX Sports 1",
            "National", "CBS Sports Network", "Kids", "WILD", "New York Sports")) {
            assertEquals(SportsChannelType.Network, type(name), name)
        }
        for (name in listOf("NESN", "US | YES", "NBC Sports Boston", "Monumental Sports Network")) {
            assertEquals(SportsChannelType.Regional, type(name), name)
        }
        for (name in listOf("FOX 11 Green Bay", "CBS 2 New York", "AK | FAIRBANKS | FOX 2 KATN-DT2",
            "ABC WABC", "KTTV", "WI | Green Bay | ABC 2 WBAY")) {
            assertEquals(SportsChannelType.Affiliate, type(name), name)
        }
        assertEquals(SportsChannelType.Affiliate, type("Green Bay", "US LOCALS"))
        assertEquals(SportsChannelType.Network, type("Local Sports", "Local Sports"))
    }

    @Test fun onlyVerifiedPeopleCanBeFollowedAndSeveralFavoritesStillProduceOneCard() {
        val first = game.favoriteOptions().first()
        assertEquals(first.key, game.copy(league = "UCL").favoriteOptions().first().key)
        assertFalse(first.key == fight.favoriteOptions().first().key)
        assertEquals(3, listOf("WNCAAB", "NCAAB", "NCAAF").map {
            game.copy(league = it).favoriteOptions().first().key
        }.toSet().size)
        assertTrue(game.copy(local = true).favoriteOptions().isEmpty())
        assertTrue(game.copy(home = a.copy(id = "0"), away = b.copy(id = null)).favoriteOptions().isEmpty())
        val ucl = game.copy(id = "103", league = "UCL")
        val all = listOf(game, ucl, fight).map { SportsListing(it, emptyList()) }
        val followed = SportsPreferences(favorites = game.favoriteOptions() + fight.favoriteOptions())
        val filter = SportsFilters(favoritesOnly = true)
        assertEquals(3, show(followed, filters = filter).cards(all.map(::SportsRowText)).size)
        assertEquals(2, show(SportsPreferences().toggle(first), filters = filter).cards(all.map(::SportsRowText)).size)
        assertTrue(show(followed, filters = filter.copy(query = "Okada")).cards(all.map(::SportsRowText)).single().favorite)
        assertTrue(show(filters = filter).cards(all.map(::SportsRowText)).isEmpty())
    }

    @Test fun searchFindsTheSameClubByItsLocalOrScheduledName() {
        val club = game.copy(title = "Freiburg vs Stuttgart", league = "BUNDESLIGA",
            home = SportsParticipant("Freiburg"), away = SportsParticipant("Stuttgart"))
        val rows = listOf(SportsRowText(SportsListing(club, emptyList())))
        assertEquals(club.id, show(filters = SportsFilters(query = "VfB Stuttgart")).cards(rows).single().id)
        assertTrue(show(filters = SportsFilters(query = "Stuttgart Kickers")).cards(rows).isEmpty())
    }

    @Test fun wrestlingFiltersAndSearchFindShowsWithoutTeamOrFightActions() {
        val event = SportsEvent("201", "AEW", now + 900, "AEW Dynamite", status = SportsStatus.SCHEDULED)
        val rows = listOf(event, game, fight).map { SportsRowText(SportsListing(it, emptyList())) }
        val sports = show().menus().single { it.filter == SportsFilter.SPORT }.options
        val wrestling = SportsFilters(sport = sports.single { it.label == "Wrestling" }.id)
        val view = show(filters = wrestling)
        val leagues = view.menus().single { it.filter == SportsFilter.LEAGUE }.options
        assertEquals(listOf("All leagues", "AEW"), leagues.map { it.label })
        val card = view.cards(rows).single()
        assertEquals(event.title, card.title)
        assertEquals("AEW", card.league)
        assertTrue(card.upcoming)
        assertEquals(card.time, card.status)
        val details = view.card(rows.first())
        assertTrue(details.participants.isEmpty())
        assertTrue(details.bouts.isEmpty())
        assertNull(details.score)
        assertEquals(event.id, show(filters = SportsFilters(league = "AEW")).cards(rows).single().id)
        for (query in listOf("AEW", "dynamite", "All Elite Wrestling Dynamite")) {
            assertEquals(event.id, show(filters = SportsFilters(query = query)).cards(rows).single().id)
        }
    }

    @Test fun listCountsFollowThePlaylistAndAgreeWithTheFullChannelPicker() {
        val channels = listOf("home", "other").map { source ->
            SportsFeed(LiveChannel(8, "Network", playlist = source),
                SportsEvidence.EventChannel, SportsTiming.Unverified)
        }
        val row = SportsRowText(SportsListing(game, channels))
        for (filter in listOf("", "home", "other")) {
            val view = show(filters = SportsFilters(playlist = filter))
            val summary = view.cards(listOf(row)).single()
            val details = view.card(row)
            assertTrue(summary.feeds.isEmpty())
            assertEquals(filter != "other", summary.hasChannels)
            assertEquals(summary.hasChannels, details.feeds.isNotEmpty())
            assertEquals(summary.count, details.count)
        }
    }

    @Test fun scoresAndFightOutcomesAreExcludedFromTitlesSearchAndAccessibleFeedLabels() {
        val feed = SportsFeed(LiveChannel(8, "Vega wins by KO", playlist = "home"),
            SportsEvidence.EventChannel, SportsTiming.Unverified)
        val listing = SportsListing(fight, listOf(feed))
        for (render in listOf(show(SportsPreferences(hideScores = true)), show(delayed = true))) {
            val card = render.card(SportsRowText(listing))
            assertEquals("UFC 418", card.title)
            assertNull(card.score)
            assertTrue(card.bouts.single().contains("Okada vs Vega"))
            assertFalse(sportsOutcome(card.bouts.single()))
            assertFalse(sportsOutcome(card.feeds.single().name))
            assertNull(render.card(SportsRowText(SportsListing(game, emptyList()))).score)
        }
        assertTrue(show(filters = SportsFilters(query = "defeats")).cards(listOf(listing).map(::SportsRowText)).isEmpty())
        val visible = show(SportsPreferences(false)).card(SportsRowText(listing))
        assertEquals("Vega wins by KO", visible.score)
        assertTrue("round 2" in visible.bouts.single())
        assertEquals("3 – 1", game.visibleScore())
        assertEquals("1 – 3", game.copy(status = SportsStatus.FINAL, title = "United at City").visibleScore())
        assertNull(game.copy(status = SportsStatus.SCHEDULED).visibleScore())
        assertNull(game.copy(awayScore = null).visibleScore())
        assertFalse(sportsOutcome("NFL B 06: 13:00 Giants vs Patriots"))
        assertTrue(sportsOutcome("City vs United 3-1"))
        assertTrue(sportsOutcome("City wins 3:1"))
    }

    @Test fun progressOnlyAccompaniesFreshVisibleScoresInRowsAndDetails() {
        val live = game.copy(league = "NFL", period = "Q3", clock = "11:49")
        fun row(event: SportsEvent) = SportsRowText(SportsListing(event, emptyList()))
        val sample = row(live)
        assertEquals("3 – 1 · Q3", show().cards(listOf(sample)).single().scoreLine)
        assertEquals("3 – 1 · Q3", show().card(sample).scoreLine)
        val settings = SportsPreferences(showGameClock = true)
        val view = show(settings)
        assertEquals("3 – 1 · Q3 11:49", view.cards(listOf(sample)).single().scoreLine)
        assertEquals("3 – 1 · Q3 11:49", view.card(sample).scoreLine)
        assertEquals("1 – 3 · Q3 11:49", view.card(row(live.copy(title = "United at City"))).scoreLine)
        assertEquals("3 – 1 · Halftime", view.card(row(live.copy(period = "HT"))).scoreLine)
        assertEquals("3 – 1 · Q3", view.card(row(live.copy(clock = null))).scoreLine)
        assertEquals("3 – 1", view.card(row(live.copy(status = SportsStatus.FINAL))).scoreLine)
        assertEquals("Last known · 3 – 1", show(settings, stale = true).card(sample).scoreLine)
        assertTrue(show(settings, filters = SportsFilters(query = "11:49")).cards(listOf(sample)).isEmpty())
        for (render in listOf(show(settings.copy(hideScores = true)), show(settings, delayed = true))) {
            assertNull(render.card(sample).scoreLine)
            assertNull(render.cards(listOf(sample)).single().progress)
        }
        for (event in listOf(live.copy(awayScore = null), live.copy(status = SportsStatus.SCHEDULED))) {
            assertNull(view.card(row(event)).scoreLine)
            assertNull(view.card(row(event)).progress)
        }
    }

    @Test fun scoresAndBoutResultsRefreshOnExistingRowsIncludingOpenDetails() {
        val before = game.copy(league = "NFL", period = "Q2", clock = "1:10")
        val listing = SportsListing(before, listOf(SportsFeed(LiveChannel(1, "Station", playlist = "home"),
            SportsEvidence.GuideTitle, SportsTiming.GuideStart)))
        val row = SportsRowText(listing)
        val settings = SportsPreferences(showGameClock = true)
        val tick = show(settings, results = mapOf(game.id to before.copy(clock = "0:29")))
        assertEquals("Q2 0:29", tick.cards(listOf(row)).single().progress)
        assertEquals("Q2 0:29", tick.card(row).progress)
        val bout = fight.bouts.single().copy(result = "Decision")
        val results = mapOf(game.id to before.copy(homeScore = 10, period = "HT"),
            fight.id to fight.copy(bouts = listOf(bout), result = "New result"))
        val view = show(settings, results = results)
        assertEquals("10 – 1 · Halftime", view.cards(listOf(row)).single().scoreLine)
        val details = view.card(row)
        assertEquals("10 – 1 · Halftime", details.scoreLine)
        assertEquals("Station", details.feeds.single().name)
        assertEquals("New result", view.card(SportsRowText(SportsListing(fight, emptyList()))).score)
        assertTrue(view.card(SportsRowText(SportsListing(fight, emptyList()))).bouts.single().contains("Decision"))
        assertNull(show(delayed = true, results = results).card(row).scoreLine)
        assertEquals("Last known · 10 – 1", show(stale = true, results = results).card(row).scoreLine)
    }

    @Test fun collegeBasketballPeriodsAreIndependentOfTheGameClock() {
        for (clock in listOf(false, true)) {
            val view = show(SportsPreferences(showGameClock = clock))
            fun line(league: String, period: String): String? {
                val event = game.copy(league = league, period = period)
                return view.card(SportsRowText(SportsListing(event, emptyList()))).scoreLine
            }
            assertEquals("3 – 1 · 1H", line("NCAAB", "1H"))
            assertEquals("3 – 1 · Halftime", line("NCAAB", "HT"))
            assertEquals("3 – 1 · 2H", line("NCAAB", "2H"))
            assertEquals("3 – 1 · OT", line("NCAAB", "OT"))
            assertEquals("3 – 1 · Q2", line("WNCAAB", "Q2"))
            assertEquals("3 – 1 · Q2", line("NBA", "Q2"))
        }
    }

    @Test fun onlyVerifiedFootballQuarterClocksAreShownWhenEnabled() {
        val view = show(SportsPreferences(showGameClock = true))
        fun line(league: String, period: String?, clock: String? = "0:30"): String? {
            val event = game.copy(league = league, period = period, clock = clock)
            return view.card(SportsRowText(SportsListing(event, emptyList()))).scoreLine
        }
        assertEquals("3 – 1 · Q1 15:00", line("NCAAF", "Q1", "15:00"))
        assertEquals("3 – 1 · Q4 0:30", line("NFL", "Q4"))
        for (invalid in listOf("15:01", "11:60", "5:6", "10:43 final", "55:00")) {
            assertEquals("3 – 1 · Q2", line("NFL", "Q2", invalid))
        }
        assertEquals("3 – 1 · OT", line("NFL", "OT"))
        assertEquals("3 – 1 · Q2", line("NBA", "Q2"))
        assertEquals("3 – 1 · 1H", line("NCAAB", "1H"))
        assertEquals("3 – 1 · P3", line("NHL", "P3"))
        assertEquals("3 – 1 · 2H", line("EPL", "2H"))
        for (unsupported in listOf(null, "Q5", "P3", "Q3 final")) assertEquals("3 – 1", line("NFL", unsupported))
    }

    @Test fun startingSoonKeepsTimedEventsUntilLiveOrTenMinutesAfterStart() {
        val kickoff = SportsEvent("nfl", "NFL", now, "Panthers vs Steelers",
            SportsParticipant("Panthers"), SportsParticipant("Steelers"), SportsStatus.SCHEDULED)
        for (event in listOf(kickoff, kickoff.copy(status = SportsStatus.UNKNOWN))) {
            assertEquals(SportsSection.UPCOMING, event.section(now - 3_601))
            assertEquals(SportsSection.SOON, event.section(now - 3_600))
            assertEquals(SportsSection.SOON, event.section(now))
            assertEquals(SportsSection.SOON, event.section(now + 599))
            assertEquals(SportsSection.OTHER, event.section(now + 600))
        }
        assertEquals(SportsSection.OTHER, kickoff.copy(start = 0).section(now))
        fun card(status: SportsStatus, start: Long = now - 180) =
            show().card(SportsRowText(SportsListing(kickoff.copy(start = start, status = status), emptyList())))
        assertTrue(card(SportsStatus.SCHEDULED, now + 1).warnEarlyTune)
        val pending = card(SportsStatus.SCHEDULED)
        assertEquals("Starting soon", pending.section)
        assertFalse(pending.live)
        assertFalse(pending.upcoming)
        assertFalse(pending.warnEarlyTune)
        assertEquals("Live now", card(SportsStatus.LIVE).section)
        assertEquals("On the schedule", card(SportsStatus.DELAYED).section)
        assertEquals("On the schedule", card(SportsStatus.POSTPONED).section)
        assertEquals("Finished", card(SportsStatus.CANCELED).section)
        assertEquals("Finished", card(SportsStatus.FINAL).section)
    }

    @Test fun aScheduledKickoffDoesNotGoLiveAndStaleResultsAreIdentified() {
        val event = SportsListing(game, emptyList())
        val old = show(SportsPreferences(false), stale = true).card(SportsRowText(event))
        assertFalse(old.live)
        assertTrue(old.score!!.contains("Last known"))
        val rows = SportsStatus.entries.map { status ->
            show().card(SportsRowText(event.copy(event = game.copy(status = status))))
        }
        assertEquals(1, rows.count { it.live })
        val checked = SportsMetadata(listOf(game), now)
        assertFalse(checked.forDisplay(now, now + 120).stale)
        assertTrue(checked.forDisplay(now, now + 1800).stale)
        assertTrue(checked.forDisplay(now + 1, now).stale)
        val oldFight = show(SportsPreferences(false), stale = true).card(SportsRowText(SportsListing(fight, emptyList())))
        assertTrue(oldFight.bouts.single().contains("Last known"))
    }

    @Test fun playlistOnlyShowingsCannotCrowdTheScheduledGamesOffAMixedBoard() {
        fun row(event: SportsEvent) = SportsRowText(SportsListing(event, emptyList()))
        val upcoming = game.copy(id = "tom", status = SportsStatus.SCHEDULED, start = now + 7200)
        val local = game.copy(id = "provider", status = SportsStatus.UNKNOWN, start = now + 60, local = true)
        val soon = game.copy(id = "soon", status = SportsStatus.SCHEDULED, start = now + 900)
        val rows = listOf(row(local), row(upcoming), row(game), row(soon))
        val cards = show().cards(rows)
        assertEquals(listOf("101", "soon", "tom", "provider"), cards.map { it.id })
        assertEquals(listOf("Live now", "Starting soon", "Upcoming", "From playlists"), cards.map { it.section })
        assertTrue(cards.last().upcoming)
        assertFalse(cards.last().live)
        assertEquals("Starting soon", show().cards(listOf(row(local))).single().section)
    }

    @Test fun cancelingOneBoutKeepsTheCardButRemovesTheOldPairFromSearchAndFavorites() {
        val slot = fight.bouts.single().copy(status = SportsStatus.SCHEDULED)
        val booked = fight.copy(title = "UFC 418: Vega vs Okada", bouts = listOf(slot))
        val other = SportsParticipant("Victor Ortiz", "33")
        val backup = slot.copy(second = other)
        val canceled = slot.copy(status = SportsStatus.CANCELED)
        assertFalse(booked.sameBroadcastAs(booked.copy(bouts = listOf(canceled))))
        assertTrue(booked.sameBroadcastAs(booked.copy(bouts = listOf(slot.copy(status = SportsStatus.LIVE)))))
        val fixed = booked.copy(bouts = listOf(canceled, backup))
        val listings = listOf(SportsListing(fixed, emptyList()))
        val previous = SportsPreferences().toggle(booked.favoriteOptions().first { it.name == "Okada" })
        assertTrue(show(previous, filters = SportsFilters(favoritesOnly = true)).cards(listings.map(::SportsRowText)).isEmpty())
        assertTrue(show(filters = SportsFilters(query = "Okada")).cards(listings.map(::SportsRowText)).isEmpty())
        val presentation = show(filters = SportsFilters(query = "Ortiz"))
        val row = SportsRowText(listings.single())
        val result = presentation.cards(listOf(row)).single()
        val card = presentation.card(row)
        assertEquals(result.title, card.title)
        assertEquals("UFC 418", card.title)
        assertEquals(listOf("Vega", "Victor Ortiz"), card.participants.map { it.name })
        assertTrue(card.bouts.single().contains("Vega vs Victor Ortiz"))
        assertFalse(card.bouts.single().contains("Live"))
    }

    @Test fun outcomeVariantsDoNotLeakThroughChannelLabelsAliasesOrScoreOrdering() {
        for (outcome in listOf("City (3) vs United (1)", "City 102, United 98", "City 3 United 1",
            "UFC 418: Vega [W] vs Knight", "City vs United 2-1 ET",
            "City [W] vs United [L]", "City 14:13 vs United", "UFC 418: Vega (W) vs Knight (L)",
            "Vega submitted Knight", "Vega chokes out Knight", "City 2 × 1 United", "Miami 114 / Dallas 115",
            "Vega outpoints Knight", "Vega KOs Knight", "Vega knocks Knight out", "Vega via armbar")) {
            assertTrue(sportsOutcome(outcome), outcome)
            assertEquals("Feed", outcome.sportsChannelLabel("Feed"))
        }
        assertFalse(sportsOutcome("City (W) vs United (W) 13:00 ET"))
        val label = "NFL E 10: 13:00 Tennessee Titans vs Indianapolis Colts (CBS)"
        assertEquals(label, (label + " 12-20").sportsChannelLabel("Feed"))
        val numbered = game.copy(title = "City 3-1 United", home = a.copy(aliases = setOf("City won by 2 goals")))
        assertEquals("United vs City", numbered.safeTitle())
        assertEquals("1 – 3", numbered.visibleScore())
        assertTrue(show(filters = SportsFilters(query = "won by"))
            .cards(listOf(SportsListing(numbered, emptyList())).map(::SportsRowText)).isEmpty())
        val college = game.copy(home = a.copy(name = "Michigan State"), away = b.copy(name = "Michigan"),
            title = "Michigan State vs Michigan")
        assertEquals("3 – 1", college.visibleScore())
    }

    @Test fun splitScoreboardsStayOutOfCardsChannelLabelsDescriptionsAndSearch() {
        for (separator in listOf("–", "-", "—", "•", "·", "|", ":")) {
            val label = "City 24 $separator United 17 (Final)"
            val row = SportsRowText(SportsListing(game.copy(title = label), emptyList()))
            assertEquals("United vs City", row.title)
            assertFalse(row.matches("24"))
            assertEquals("Feed", label.sportsDisplayText(true, "Feed"))
            assertEquals("", label.sportsDescription(true))
            assertEquals(label, label.sportsDescription(false))
        }
        assertFalse(sportsOutcome("UFC 418: Vega vs Knight 2"))
        assertFalse(sportsOutcome("ESPN 8 | UFC 418"))
        assertFalse(sportsOutcome("NHL 01 | Giants vs Patriots 12/20 13:00 ET"))
        assertFalse(sportsOutcome("UD Las Palmas vs Union"))
        assertTrue(sportsOutcome("UFC 418: Vega UD Knight"))
    }

    @Test fun winnerMarkersNeverAppearInHiddenBoutParticipantsOrSearch() {
        val first = fight.bouts.single().first.copy(name = "Vega [W]", aliases = setOf("Vega (W)"))
        val event = fight.copy(bouts = listOf(fight.bouts.single().copy(first = first)))
        val row = SportsRowText(SportsListing(event, emptyList()))
        assertFalse(row.matches("[w]"))
        assertFalse(row.matches("(w)"))
        for (view in listOf(show(SportsPreferences(hideScores = true)), show(delayed = true))) {
            val card = view.card(row)
            assertEquals("Main card · Okada vs Vega", card.bouts.single())
            assertEquals(listOf("Okada", "Vega"), card.participants.map { it.name })
        }
        assertEquals("City (W)", game.copy(home = a.copy(name = "City (W)")).favoriteOptions().first().name)
    }

    @Test fun completedPageStopsPollingButManualRefreshCanStillCheckForCorrections() = runBlocking {
        val day = LocalDate.of(2026, 12, 20).toEpochDay() * 86_400
        var calls = 0
        val cache = SportsCalendar("https://sports.invalid".toHttpUrl()) { _, _ ->
            calls++
            SportsMetadata(listOf(game.copy(status = SportsStatus.FINAL)), day)
        }
        repeat(5) { cache.read(day + 36_000, day + 70_000, day + 120L * it) }
        assertEquals(1, calls)
        cache.read(day + 36_000, day + 70_000, day + 1_000, force = true)
        assertEquals(2, calls)
    }
}
