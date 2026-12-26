package org.siloserver.silo.common.livetv

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.siloserver.silo.common.livetv.LiveTvBackupCategory.ChannelOrder
import org.siloserver.silo.common.livetv.LiveTvBackupCategory.Epg
import org.siloserver.silo.common.livetv.LiveTvBackupCategory.Favorites
import org.siloserver.silo.common.livetv.LiveTvBackupCategory.Groups
import org.siloserver.silo.common.livetv.LiveTvBackupCategory.HiddenChannels
import org.siloserver.silo.common.livetv.LiveTvBackupCategory.Names
import org.siloserver.silo.common.livetv.LiveTvBackupCategory.Playback
import org.siloserver.silo.common.livetv.LiveTvBackupCategory.Playlists
import org.siloserver.silo.common.livetv.LiveTvBackupCategory.Schedules
import org.siloserver.silo.network.AndroidServerRegistry
import org.siloserver.silo.network.DefaultIdentityTransitionBarrier
import org.siloserver.silo.network.IdentityTransitionKind

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class LiveTvBackupStoreTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val prefs = context.getSharedPreferences("live-backup", 0)
    private val gate = DefaultIdentityTransitionBarrier()
    private val first = LivePlaylist(ProviderLogin("https://one.example", "member", "private-A"), "Station A",
        transport = LiveTransport.Hls, channelNames = ChannelNames("US ;", " HD"))
    private val second = LivePlaylist(ProviderLogin("http://two.example:80/player_api.php", "other", "private-B"),
        "Station B", enabled = false)
    private val a = first.channel(LiveChannel(9, "US News HD"))
    private val b = second.channel(LiveChannel(9, "Drama"))
    private val c = first.channel(LiveChannel(10, "Sports"))
    private val both = setOf(first.key, second.key)
    private val sources = listOf(
        checkNotNull(EpgSource.external("Regional", "https://epg.example/feed?key=private-token")),
        EpgSource.PROVIDER,
        checkNotNull(EpgSource.external("Backup", "https://backup.example/feed")).copy(enabled = false),
    )
    private val assignment = EpgAssignment(c.id, "regional", c.name)
    private val policy = PlaylistUpdatePolicy(16, 6, channelsOnStart = true, guideDays = 3, pastDays = 7)

    private fun store(account: String, profile: String = "viewer", settings: SharedPreferences = prefs) =
        LiveTvStore(settings, context.filesDir, "server", account, profile, gate, gate.generation.value)

    private suspend fun export(device: LiveTvBackupDevice? = null): ByteArray {
        val source = store("source")
        source.savePlaylists(emptyList(), listOf(first.copy(verifiedConnections = 3), second))
        source.toggle(a)
        source.toggle(b)
        source.toggle(c)
        source.saveChannelOrder(first.key, "group-21", listOf(c, a))
        source.saveChannelOrder(first.key, "favorites", listOf(a, c))
        source.saveChannelOrder(second.key, "all", listOf(b))
        source.saveChannelOrder(null, "favorites", listOf(b, c, a))
        source.saveChannelOrder(null, "all", listOf(a, b, c))
        source.recordChannel(c.copy(name = "History only"))
        source.saveEpgSources(first, listOf(EpgSource.PROVIDER), sources)
        source.assignEpg(a.key, assignment)
        source.saveUpdatePolicy(first, policy)
        store("source", "different").toggle(a.copy(name = "Other profile", originalName = null))
        return source.exportBackup(device)
    }

    @Test fun encryptedTransferDoesNotMigrateOrEditSourceDuringExport() = runBlocking {
        val source = store("source")
        val password = "a portable backup".toCharArray()
        assertFailsWith<NoLiveTvPlaylists> { source.createBackup(password) }
        assertTrue(source.matchesOwner("server", "source", "viewer"))
        assertFalse(source.matchesOwner("other", "source", "viewer"))
        assertFalse(source.matchesOwner("server", "other", "viewer"))
        assertFalse(source.matchesOwner("server", "source", "someone else"))
        val key = AndroidServerRegistry.accountScopedKey("server", "source", "live_tv.v1.login")
        prefs.edit().putString(key, """["https://legacy.example","customer","secret-login"]""").commit()
        val before = prefs.all.toMap()
        val file = source.createBackup(password)
        assertFalse("secret-login" in file.decodeToString())
        val destination = store("destination")
        assertFailsWith<IllegalArgumentException> { destination.previewBackup(file, "a wrong password".toCharArray()) }
        val preview = destination.previewBackup(file, password)
        assertEquals(before, prefs.all)
        destination.restoreBackup(preview)
        assertEquals(ProviderLogin("https://legacy.example", "customer", "secret-login"), destination.playlists().single().login)
    }

    @Test fun customNamesFollowIdsAcrossRefreshAndRestoreTheLatestFormattedDefault() = runBlocking {
        val owner = store("owner")
        owner.savePlaylists(emptyList(), listOf(first, second))
        val names = LiveNames(owner)
        names.load(both)
        val group = LiveNameTarget.Group(first.key, "group-21", "News")
        val shared = LiveNameTarget.Group(null, "favorites", "All Favorites")
        names.save(LiveNameTarget.Channel(a), "  US My News HD  ")
        names.save(group, "Headlines")
        names.save(shared, "My picks")
        owner.toggle(a)
        owner.recordChannel(a)
        val other = store("owner", "other")
        assertTrue(other.customNames(both).values.all { it == LiveNameOverrides() })
        assertEquals(LiveNameOverrides(), names.byPlaylist[second.key])
        assertEquals("US News HD", owner.favorites(both)[a.key])
        assertEquals("US News HD", owner.recentChannels(both).single().providerName)
        val fresh = first.copy(channelNames = ChannelNames("UK ", " HD"))
        owner.savePlaylists(listOf(first, second), listOf(fresh, second))
        val updated = LiveNameTarget.Channel(fresh.channel(LiveChannel(a.id, "UK News 24 HD")))
        val visit = LiveNames(store("owner"))
        visit.load(both)
        val saved = visit.byPlaylist.getValue(first.key)
        assertEquals("US My News HD", updated.custom(saved))
        assertEquals("News 24", updated.default)
        assertEquals("Headlines", LiveNameTarget.Group(first.key, "group-21", "Local").custom(saved))
        assertEquals("My picks", shared.custom(visit.byPlaylist.getValue(null)))
        assertFailsWith<LiveTvStorageFailure> { visit.save(group, " ") }
        assertFailsWith<LiveTvStorageFailure> { visit.save(group, "bad\nlabel") }
        assertFailsWith<LiveTvStorageFailure> { visit.save(group, "a".repeat(257)) }
        visit.save(updated, null)
        assertEquals(LiveNameOverrides(groups = mapOf("group-21" to "Headlines")), owner.customNames(both)[first.key])
        other.rename(group, "Other")
        owner.removePlaylist(listOf(fresh, second), fresh)
        assertFailsWith<LiveTvStorageFailure> { visit.save(group, "Removed") }
        owner.savePlaylists(listOf(second), listOf(fresh, second))
        for (profile in listOf(owner, other)) assertEquals(LiveNameOverrides(), profile.customNames(both)[first.key])
    }

    @Test fun namesRestoreIsSelectiveAndOlderBackupsKeepLocalNames() = runBlocking {
        val legacy = export().decodeToString().replace("\"version\":4", "\"version\":3")
            .replace(",\"names\":{}", "").replace(",\"combinedNames\":{}", "")
        val source = store("source")
        source.rename(LiveNameTarget.Channel(a), "Local")
        source.rename(LiveNameTarget.Channel(b), "Movies")
        source.rename(LiveNameTarget.Group(null, "all", "All Channels"), "Everything")
        source.rename(LiveNameTarget.Group(first.key, "group-21", "News"), "Newsroom")
        val backup = source.exportBackup()
        val target = store("destination")
        target.savePlaylists(emptyList(), listOf(first))
        val before = target.previewBackup(backup)
        target.rename(LiveNameTarget.Channel(a), "Existing")
        assertFailsWith<LiveTvStorageFailure> { target.restoreBackup(before) }
        val old = target.previewBackup(legacy.encodeToByteArray())
        assertFalse(Names in old.available)
        target.restoreBackup(target.selectBackup(old, setOf(Groups)))
        target.restoreBackup(target.selectBackup(target.previewBackup(backup), setOf(ChannelOrder)))
        assertEquals("Existing", target.customNames(both).getValue(first.key).channels[a.id])
        target.restoreBackup(target.selectBackup(target.previewBackup(backup), setOf(Names)))
        val current = target.customNames(both)
        assertEquals(source.customNames(both)[first.key], current[first.key])
        assertEquals("Everything", current.getValue(null).groups["all"])
        assertEquals(LiveNameOverrides(), current[second.key])
        assertEquals(listOf(first), target.playlists())
        assertTrue(store("destination", "other").customNames(both).values.all { it == LiveNameOverrides() })
    }

    @Test fun groupLayoutsAreIndependentOfChannelOrderAndOtherProfiles() = runBlocking {
        val source = store("source")
        source.savePlaylists(emptyList(), listOf(first, second))
        val combined = ChannelGroupLayout(hidden = setOf("all"))
        val custom = ChannelGroupLayout(setOf("group-21"), listOf("all", "group-21", "favorites"))
        source.saveGroupLayouts(mapOf(null to combined, first.key to custom))
        assertEquals(ChannelGroupLayout(), source.groupLayouts(both)[second.key])
        val target = store("destination")
        target.savePlaylists(emptyList(), listOf(first))
        target.saveChannelOrder(first.key, "all", listOf(c, a))
        val other = store("destination", "other")
        other.saveGroupLayouts(mapOf(first.key to combined))
        val backup = source.exportBackup()
        val preview = target.selectBackup(target.previewBackup(backup), setOf(Groups))
        target.restoreBackup(preview)
        assertEquals(listOf(first), target.playlists())
        assertEquals(listOf(c.key, a.key), target.channelOrder(first.key, "all"))
        assertEquals(custom, store("destination").groupLayouts(both)[first.key])
        assertEquals(combined, target.groupLayouts(both)[null])
        assertEquals(combined, other.groupLayouts(both)[first.key])

        val stale = target.previewBackup(backup)
        target.saveGroupLayouts(mapOf(first.key to custom.copy(order = emptyList())))
        assertFailsWith<LiveTvStorageFailure> { target.restoreBackup(stale) }
        target.removePlaylist(listOf(first), first)
        target.savePlaylists(emptyList(), listOf(first))
        assertEquals(ChannelGroupLayout(), target.groupLayouts(both)[first.key])
        assertEquals(ChannelGroupLayout(), other.groupLayouts(both)[first.key])
    }

    @Test fun channelVisibilitySurvivesReorderingAndRestoresIndependentlyOfGroupChoices() = runBlocking {
        val source = store("source")
        source.savePlaylists(emptyList(), listOf(first, second))
        source.toggle(a)
        val original = source.exportBackup()
        val layout = ChannelGroupLayout(hidden = setOf("group-21"), hiddenChannels = setOf(a.id))
        source.saveGroupLayouts(mapOf(first.key to layout))
        val reopened = store("source")
        assertEquals(layout, reopened.groupLayouts(both)[first.key])
        assertTrue(reopened.groupLayouts(both).getValue(second.key).hiddenChannels.isEmpty())
        assertTrue(store("source", "other").groupLayouts(both).getValue(first.key).hiddenChannels.isEmpty())
        assertTrue(a.key in reopened.favorites(both))
        val extra = first.channel(LiveChannel(11, "Weather"))
        for (playlist in listOf(first.key, null)) {
            reopened.saveChannelOrder(playlist, "all", listOf(c, a, extra))
            reopened.saveChannelOrder(playlist, "all", listOf(extra, c), setOf(a.key))
            assertEquals(listOf(extra.key, a.key, c.key), reopened.channelOrder(playlist, "all"))
        }
        val backup = reopened.exportBackup()
        val target = store("target")
        target.savePlaylists(emptyList(), listOf(first, second))
        val custom = ChannelGroupLayout(hidden = setOf("favorites"), hiddenChannels = setOf(c.id))
        target.saveGroupLayouts(mapOf(first.key to custom))
        assertTrue(HiddenChannels in target.previewBackup(backup).available)
        target.restoreBackup(target.selectBackup(target.previewBackup(backup), setOf(Groups)))
        assertEquals(layout.copy(hiddenChannels = setOf(c.id)), target.groupLayouts(both)[first.key])
        target.restoreBackup(target.selectBackup(target.previewBackup(original), setOf(Groups)))
        assertEquals(ChannelGroupLayout(hiddenChannels = setOf(c.id)), target.groupLayouts(both)[first.key])
        target.restoreBackup(target.selectBackup(target.previewBackup(backup), setOf(HiddenChannels)))
        assertEquals(ChannelGroupLayout(hiddenChannels = setOf(a.id)), target.groupLayouts(both)[first.key])
        assertFailsWith<LiveTvStorageFailure> { target.saveGroupLayouts(mapOf(null to layout)) }
        assertFailsWith<LiveTvStorageFailure> {
            target.saveGroupLayouts(mapOf(first.key to layout.copy(hiddenChannels = setOf(0L))))
        }
        assertFailsWith<IllegalArgumentException> {
            target.previewBackup(backup.decodeToString().replace("\"version\":5", "\"version\":4").encodeToByteArray())
        }
        Unit
    }

    @Test fun olderAndPartialRestoresLeaveExistingGroupChoicesIntact() = runBlocking {
        val target = store("destination")
        val payload = export()
        target.savePlaylists(emptyList(), listOf(first))
        val custom = ChannelGroupLayout(hidden = setOf("all", "group-3"))
        target.saveGroupLayouts(mapOf(first.key to custom))
        val legacy = payload.decodeToString().replace("\"version\":4", "\"version\":2")
            .replace(",\"names\":{}", "").replace(",\"combinedNames\":{}", "")
            .replace(",\"groups\":{}", "").replace(",\"combinedGroups\":{}", "")
        val preview = target.previewBackup(legacy.encodeToByteArray())
        assertFalse(Groups in preview.available)
        target.restoreBackup(preview)
        assertEquals(custom, target.groupLayouts(both)[first.key])
        val current = target.previewBackup(payload)
        target.restoreBackup(target.selectBackup(current, setOf(ChannelOrder)))
        assertEquals(custom, target.groupLayouts(both)[first.key])
        target.restoreBackup(target.selectBackup(target.previewBackup(payload), setOf(Groups)))
        assertEquals(ChannelGroupLayout(), target.groupLayouts(both)[first.key])
    }

    @Test fun offlineRoundTripKeepsDisabledLineupsAndCollidingStreamIdsSeparate() = runBlocking {
        val payload = export()
        for (omitted in listOf("History only", "Other profile", "verifiedConnections", "viewer")) {
            assertFalse(omitted in payload.decodeToString())
        }
        val target = store("destination")
        val before = prefs.all.toMap()
        val preview = target.previewBackup(payload)
        assertEquals(before, prefs.all)
        assertEquals(listOf(first.name, second.name), preview.newPlaylistNames)
        assertEquals(0, preview.existingPlaylists)
        assertEquals(3, preview.favorites)
        assertEquals(5, preview.orders)
        assertEquals(setOf(Playlists, Favorites, ChannelOrder, Groups, Names, Epg, Schedules), preview.available)
        assertEquals(preview.available, preview.selected)
        assertFalse("epg.example" in preview.toString())
        assertFalse("private-A" in preview.toString())
        payload.fill(0)
        target.restoreBackup(preview)
        assertEquals(listOf(first, second), target.playlists())
        assertEquals(mapOf(a.key to "US News HD", b.key to b.name, c.key to c.name), target.favorites(both))
        assertEquals(listOf(c.key, a.key), target.channelOrder(first.key, "group-21"))
        assertEquals(listOf(a.key, c.key), target.channelOrder(first.key, "favorites"))
        assertEquals(listOf(b.key), target.channelOrder(second.key, "all"))
        assertEquals(listOf(b.key, c.key, a.key), target.channelOrder(null, "favorites"))
        assertEquals(listOf(a.key, b.key, c.key), target.channelOrder(null, "all"))
        assertTrue(target.recentChannels(both).isEmpty())
        assertEquals(sources, target.epgSources(first))
        assertEquals(policy, target.updatePolicy(first))
        assertTrue(target.epgAssignments(second.key).isEmpty())
        val other = store("destination", "different")
        assertEquals(mapOf(a.id to assignment), other.epgAssignments(first.key))
        assertEquals(sources.filter { it.enabled }.map { it.id }, other.enabledSourceIds(first.key))
        assertEquals(target.playlists(), other.playlists())
        assertTrue(other.favorites(both).isEmpty())
        assertTrue(other.channelOrder(null, "favorites").isEmpty())
    }

    @Test fun repeatingAnEncryptedTransferAfterReopeningKeepsOneCopyOfEachLineupAndOrder() = runBlocking {
        val password = "portable test".toCharArray()
        val file = LiveTvBackupFile.encrypt(export(), password)
        val sourceBefore = prefs.all.toMap()
        val destination = context.getSharedPreferences("new-install", 0)
        fun open() = store("destination", settings = destination)
        val rotated = first.copy(login = first.login.copy(
            address = "https://one.example:443/player_api.php", password = "rotated",
        ))
        open().savePlaylists(emptyList(), listOf(rotated))
        val other = store("destination", "other", destination)
        other.toggle(c)
        val initial = open()
        val preview = initial.previewBackup(LiveTvBackupFile.read(file.inputStream()), password)
        assertEquals(listOf(second.name), preview.newPlaylistNames)
        initial.restoreBackup(preview)
        val afterFirst = destination.all.toMap()

        val reopened = open()
        val repeated = reopened.previewBackup(file, password)
        assertEquals(0, repeated.newPlaylists)
        assertEquals(2, repeated.existingPlaylists)
        reopened.restoreBackup(repeated)
        assertEquals(afterFirst, destination.all)
        assertEquals(listOf(rotated, second), open().playlists())
        assertEquals(listOf(a.key, b.key, c.key), open().channelOrder(null, "all"))
        assertEquals(listOf(b.key, c.key, a.key), open().channelOrder(null, "favorites"))
        assertEquals(listOf(c.key, a.key), open().channelOrder(first.key, "group-21"))
        assertEquals(setOf(c.key), other.favorites(both).keys)
        assertEquals(sourceBefore, prefs.all)
    }

    @Test fun freshIndexesUseRestoredAssignmentAndSourcePriority() = runBlocking {
        val target = store("destination")
        val device = FailingDevice()
        val payload = export(device)
        val now = clockSeconds()
        val format = java.time.format.DateTimeFormatter.ofPattern("yyyyMMddHHmmss")
            .withZone(java.time.ZoneOffset.UTC)
        fun stamp(offset: Long) = format.format(java.time.Instant.ofEpochSecond(now + offset))
        suspend fun publish(source: EpgSource, title: String): Boolean {
            val xml = """<tv><programme channel="regional" start="${stamp(-600)}" stop="${stamp(3000)}">
                <title>$title</title></programme></tv>"""
            return XmlGuideIndex(context.cacheDir, mapOf(c.id to "regional"),
                guideDays = policy.guideDays, pastDays = policy.pastDays).use { index ->
                index.build(xml.byteInputStream(), now)
                target.saveGuide(first, index, source = source)
            }
        }
        // A source edited on a second TV can retain its ID while its feed changes.
        val old = sources.first().copy(url = "https://old.example/feed")
        target.savePlaylists(emptyList(), listOf(first))
        target.saveUpdatePolicy(first, policy)
        target.saveEpgSources(first, listOf(EpgSource.PROVIDER), listOf(old, EpgSource.PROVIDER))
        assertTrue(publish(old, "Original"))
        val failed = target.previewBackup(payload, device)
        assertFailsWith<LiveTvStorageFailure> { target.restoreBackup(failed) }
        assertEquals("Original", target.openGuide(first, source = old)?.use { it.programs("regional").single().title })
        target.restoreBackup(target.previewBackup(payload))
        assertTrue(target.openGuide(first, source = sources.first()) == null)
        assertFalse(publish(old, "Late result"))
        // Refresh two feeds with conflicting titles and reopen the destination.
        for (source in target.epgSources(first).filter { it.enabled }) {
            assertTrue(publish(source, if (source.isProvider) "Provider" else "Regional"))
        }
        val provider = XtreamProvider(first.login.address, "member", "secret", okhttp3.OkHttpClient())
        val schedules = GuideSchedules(provider, store("destination"))
        schedules.loadAssignments(first.key)
        assertEquals(c.id, schedules.listingChannel(a).id)
        assertTrue(schedules.restoreIndex(first).isEmpty())
        try {
            val id = checkNotNull(schedules.assignment(a)?.guideId)
            val row = checkNotNull(schedules.index).row(id)
            assertEquals("Regional", row.listings(emptyList()).single().title)
        } finally {
            schedules.closeIndex()
        }
    }

    @Test fun br1FileDoesNotResetSettingsItCannotContain() = runBlocking {
        val target = store("destination")
        val colored = first.copy(genreColors = true)
        target.savePlaylists(emptyList(), listOf(colored))
        target.saveEpgSources(first, listOf(EpgSource.PROVIDER), sources)
        target.assignEpg(a.key, assignment)
        target.saveUpdatePolicy(first, policy)
        val password = "sample backup".toCharArray()
        val file = LiveTvBackupFile.encrypt("""
            {"version":1,"playlists":[{"address":"https://one.example","username":"member","password":"old",
             "name":"Original","enabled":true,"transport":"MpegTs","prefixes":"","suffixes":"",
             "favorites":{"9":"News"},"orders":{"all":[10,9]}}],"allChannels":[],"allFavorites":[]}
        """.trimIndent().encodeToByteArray(), password)
        val device = FailingDevice()
        val preview = target.previewBackup(file, password, device)
        assertEquals(setOf(Playlists, Favorites, ChannelOrder), preview.available)
        target.restoreBackup(preview)
        assertFalse(device.attempted)
        val reopened = store("destination")
        assertEquals(listOf(colored), reopened.playlists())
        assertEquals(mapOf(a.key to "News"), reopened.favorites(both))
        assertEquals(listOf(c.key, a.key), reopened.channelOrder(first.key, "all"))
        assertEquals(sources, reopened.epgSources(first))
        assertEquals(mapOf(a.id to assignment), reopened.epgAssignments(first.key))
        assertEquals(policy, reopened.updatePolicy(first))
    }

    @Test fun epgRestoreAppliesMixedAndLegacyColorsOnlyToIncludedPlaylists() = runBlocking {
        val source = store("source")
        val device = FailingDevice()
        val colored = first.copy(genreColors = true)
        source.savePlaylists(emptyList(), listOf(colored, second))
        val payload = source.exportBackup(device)
        val target = store("destination")
        val local = first.copy(name = "Local", login = first.login.copy(password = "rotated"))
        val unrelated = LivePlaylist(ProviderLogin("https://three.example", "third", "other"))
        target.savePlaylists(emptyList(), listOf(unrelated, local))
        suspend fun restore(bytes: ByteArray, vararg categories: LiveTvBackupCategory) {
            val preview = target.previewBackup(bytes, device)
            target.restoreBackup(target.selectBackup(preview, categories.toSet()))
        }
        restore(payload, Playlists)
        assertEquals(listOf(unrelated, local, second), target.playlists())
        val localColored = local.copy(genreColors = true)
        val secondColored = second.copy(genreColors = true)
        source.savePlaylists(listOf(colored, second), listOf(colored, secondColored))
        // Uniform choices use the original BR2 device field with no playlist overrides.
        val legacy = source.exportBackup(device)
        assertTrue(LiveTvBackup.decode(legacy).playlists.all { it.epg?.genreColors == null })
        restore(legacy, Epg)
        assertEquals(listOf(unrelated, localColored, secondColored), target.playlists())
        restore(payload, Epg)
        assertEquals(listOf(unrelated, localColored, second), target.playlists())
        assertFalse(device.attempted)
    }

    @Test fun skippingPlaylistsOnlyUpdatesMatchedListsAndNeverAddsLogins() = runBlocking {
        val target = store("destination")
        val payload = export()
        val categories = setOf(Favorites, ChannelOrder)
        val none = target.selectBackup(target.previewBackup(payload), categories)
        assertFalse(none.canRestore)
        assertEquals(listOf(first.name, second.name), none.skippedPlaylistNames)
        assertFailsWith<LiveTvStorageFailure> { target.restoreBackup(none) }
        target.savePlaylists(emptyList(), listOf(first))
        val before = prefs.all.toMap()
        val empty = target.selectBackup(target.previewBackup(payload), emptySet())
        assertFalse(empty.canRestore)
        val matched = target.selectBackup(empty, categories)
        assertEquals(before, prefs.all)
        assertTrue(matched.canRestore)
        assertEquals(categories, matched.selected)
        assertEquals(listOf(second.name), matched.skippedPlaylistNames)
        assertEquals(0, matched.newPlaylists)
        assertEquals(2, matched.favorites)
        target.restoreBackup(matched)
        assertEquals(listOf(first), target.playlists())
        assertEquals(setOf(a.key, c.key), target.favorites(both).keys)
        assertEquals(listOf(a.key, c.key), target.channelOrder(null, "all"))
        assertEquals(listOf(c.key, a.key), target.channelOrder(null, "favorites"))
        assertTrue(target.channelOrder(second.key, "all").isEmpty())
        assertEquals(listOf(EpgSource.PROVIDER), target.epgSources(first))
        assertTrue(target.epgAssignments(first.key).isEmpty())
        assertEquals(PlaylistUpdatePolicy(), target.updatePolicy(first))
    }

    @Test fun favoritesAndOrderCanBeRestoredIndependently() = runBlocking {
        val target = store("destination")
        val payload = export()
        target.savePlaylists(emptyList(), listOf(first))
        target.toggle(c)
        target.restoreBackup(target.selectBackup(target.previewBackup(payload), setOf(ChannelOrder)))
        assertEquals(setOf(c.key), target.favorites(both).keys)
        assertEquals(listOf(c.key), target.channelOrder(first.key, "favorites"))
        assertEquals(listOf(c.key), target.channelOrder(null, "favorites"))
        assertEquals(listOf(c.key, a.key), target.channelOrder(first.key, "group-21"))

        val old = first.channel(LiveChannel(101, "Removed"))
        target.toggle(old)
        target.toggle(a)
        target.saveChannelOrder(first.key, "favorites", listOf(c, old, a))
        target.saveChannelOrder(null, "favorites", listOf(a, old, c))
        target.saveChannelOrder(first.key, "group-21", listOf(a, c))
        target.restoreBackup(target.selectBackup(target.previewBackup(payload), setOf(Favorites)))
        assertEquals(setOf(c.key, a.key), target.favorites(both).keys)
        assertEquals(listOf(c.key, a.key), target.channelOrder(first.key, "favorites"))
        assertEquals(listOf(a.key, c.key), target.channelOrder(null, "favorites"))
        assertEquals(listOf(a.key, c.key), target.channelOrder(first.key, "group-21"))
    }

    @Test fun scheduleAndSourceSelectionsAreIndependentAndRejectStaleChanges() = runBlocking {
        val target = store("destination")
        val payload = export()
        target.savePlaylists(emptyList(), listOf(first))
        val stale = target.previewBackup(payload)
        target.assignEpg(c.key, EpgAssignment(a.id, null, a.name))
        assertFailsWith<LiveTvStorageFailure> { target.selectBackup(stale, setOf(Epg)) }
        target.restoreBackup(target.selectBackup(target.previewBackup(payload), setOf(Epg)))
        assertEquals(mapOf(a.id to assignment), target.epgAssignments(first.key))
        assertEquals(sources, target.epgSources(first))
        assertEquals(PlaylistUpdatePolicy(), target.updatePolicy(first))
        val schedules = target.selectBackup(target.previewBackup(payload), setOf(Schedules))
        target.saveUpdatePolicy(first, policy.copy(guideHours = 1))
        assertFailsWith<LiveTvStorageFailure> { target.restoreBackup(schedules) }
        target.saveEpgSources(first, sources, sources.reversed())
        target.assignEpg(a.key, null)
        target.restoreBackup(target.selectBackup(target.previewBackup(payload), setOf(Schedules)))
        assertEquals(policy, target.updatePolicy(first))
        assertEquals(sources.reversed(), target.epgSources(first))
        assertTrue(target.epgAssignments(first.key).isEmpty())
        assertTrue(target.favorites(both).isEmpty())
    }

    @Test fun restorePreservesRotatedCredentialsOtherPlaylistsAndOtherProfiles() = runBlocking {
        val payload = export()
        val target = store("destination")
        val rotated = first.copy(name = "Renamed", login = first.login.copy(password = "new-password"),
            verifiedConnections = 2, transport = LiveTransport.MpegTs)
        val third = LivePlaylist(first.login.copy(username = "third"), "Third")
        val thirdRow = third.channel(LiveChannel(9, "Unrelated"))
        val old = first.channel(LiveChannel(101, "Old"))
        target.savePlaylists(emptyList(), listOf(third, rotated))
        target.toggle(thirdRow)
        target.toggle(old)
        target.saveChannelOrder(first.key, "group-999", listOf(old))
        target.saveChannelOrder(third.key, "favorites", listOf(thirdRow))
        target.saveChannelOrder(null, "favorites", listOf(old, thirdRow))
        val other = store("destination", "second")
        other.toggle(old)
        other.saveChannelOrder(first.key, "group-999", listOf(old))
        val preview = target.previewBackup(payload)
        assertEquals(listOf(rotated.name), preview.existingPlaylistNames)
        assertEquals(listOf(second.name), preview.newPlaylistNames)
        target.restoreBackup(preview)
        assertEquals(listOf(third, rotated, second), target.playlists())
        assertTrue(old.key !in target.favorites(both))
        assertTrue(target.channelOrder(first.key, "group-999").isEmpty())
        assertEquals(listOf(b.key, thirdRow.key, c.key, a.key), target.channelOrder(null, "favorites"))
        assertEquals(listOf(thirdRow.key), target.channelOrder(third.key, "favorites"))
        assertEquals(mapOf(thirdRow.key to thirdRow.name), target.favorites(setOf(third.key)))
        assertEquals(listOf(old.key), other.channelOrder(first.key, "group-999"))
        assertEquals(mapOf(old.key to old.name), other.favorites(both))
    }

    @Test fun staleConfirmationAndIdentityChangeCannotApply() = runBlocking {
        val payload = export()
        val target = store("destination")
        val preview = target.previewBackup(payload)
        assertFailsWith<LiveTvStorageFailure> { store("destination", "other").restoreBackup(preview) }
        target.savePlaylists(emptyList(), listOf(first))
        assertFailsWith<LiveTvStorageFailure> { target.restoreBackup(preview) }
        val updated = target.previewBackup(payload)
        target.toggle(a)
        assertFailsWith<LiveTvStorageFailure> { target.restoreBackup(updated) }
        val latest = target.previewBackup(payload)
        val before = prefs.all.toMap()
        gate.changing(IdentityTransitionKind.PROFILE_SWITCH) {}
        assertFailsWith<CancellationException> { target.restoreBackup(latest) }
        assertEquals(before, prefs.all)
    }

    @Test fun signingOutBeforeConfirmationCannotRecreateTheErasedAccount() = runBlocking {
        val payload = export()
        val destination = context.getSharedPreferences("signed-out", 0)
        val previous = store("destination", settings = destination)
        previous.savePlaylists(emptyList(), listOf(first))
        val preview = previous.previewBackup(payload)
        gate.changing(IdentityTransitionKind.SIGN_OUT) { destination.edit().clear().commit() }
        val next = store("different-account", settings = destination)
        next.savePlaylists(emptyList(), listOf(second))
        val before = destination.all.toMap()
        assertFailsWith<CancellationException> { previous.selectBackup(preview, setOf(Favorites)) }
        assertFailsWith<CancellationException> { previous.restoreBackup(preview) }
        assertFailsWith<LiveTvStorageFailure> { next.restoreBackup(preview) }
        assertEquals(before, destination.all)
    }

    @Test fun damagedAndFutureFilesCannotChangeAPopulatedDestinationOrExposeSecrets() = runBlocking {
        val password = "portable test".toCharArray()
        val payload = export()
        val file = LiveTvBackupFile.encrypt(payload, password)
        val future = payload.decodeToString().replace("\"version\":4", "\"version\":5")
        val target = store("destination")
        target.savePlaylists(emptyList(), listOf(first))
        target.toggle(c)
        target.saveChannelOrder(null, "favorites", listOf(c))
        val before = prefs.all.toMap()
        for (invalid in listOf(
            file.copyOf(file.size - 1),
            file.copyOf().also { it[8] = 2 }, // Future envelope.
            file.copyOf().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() },
            LiveTvBackupFile.encrypt(future.encodeToByteArray(), password),
        )) {
            val error = assertFailsWith<IllegalArgumentException> { target.previewBackup(invalid, password) }
            val trace = error.stackTraceToString()
            for (secret in listOf("private-", "one.example", "epg.example", "portable test")) {
                assertFalse(secret in trace)
            }
            assertEquals(before, prefs.all)
        }
    }

    @Test fun malformedPayloadsCannotWriteOrEchoSecrets() = runBlocking {
        val json = export().decodeToString()
        val target = store("destination")
        val before = prefs.all.toMap()
        for (invalid in listOf(
            json.dropLast(2),
            json.replace("\"version\":4", "\"version\":3"),
            json.replace("\"combinedNames\":{}", "\"combinedNames\":{\"channels\":{\"9\":\"Wrong\"}}"),
            json.replace("\"names\":{}", "\"names\":{\"groups\":{\"group-21\":\"  \"}}"),
            json.replace("\"names\":{}", "\"names\":{\"channels\":{\"-1\":\"Bad ID\"}}"),
            json.replace("\"version\":4", "\"version\":5"),
            json.replace("\"version\":4", "\"version\":2"),
            json.replace("\"version\":4", "\"version\":1"),
            json.replace("\"combinedGroups\":{}", "\"combinedGroups\":{\"hidden\":[\"group-1\"]}"),
            json.replace("\"groups\":{}", "\"groups\":{\"order\":[\"all\",\"all\"]}"),
            json.replace("\"groups\":{}", "\"groups\":{\"hidden\":[\"header\"]}"),
            json.replace("https://epg.example", "file:///epg.example"),
            json.replace("\"guideDays\":3", "\"guideDays\":4"),
            json.replace("https://one.example", "https://one.example?key=secret"),
            json.replace("group-21", "playlists"),
            json.replace("\"first\":0", "\"first\":-1"),
            json.replace("\"second\":9", "\"second\":0"),
            json.replace("http://two.example:80/player_api.php", "https://one.example").replace("other", "member"),
        )) {
            assertTrue(json != invalid)
            val error = assertFailsWith<IllegalArgumentException> { target.previewBackup(invalid.encodeToByteArray()) }
            assertFalse("private-" in error.message.orEmpty())
            assertFalse("epg.example" in error.message.orEmpty())
        }
        assertEquals(before, prefs.all)
    }

    @Test fun failedCommitRestoresPreviousInMemoryState() = runBlocking {
        val payload = export()
        val failing = object : SharedPreferences by prefs {
            var fail = true
            override fun edit(): SharedPreferences.Editor {
                val delegate = prefs.edit()
                return object : SharedPreferences.Editor by delegate {
                    override fun commit(): Boolean {
                        val result = delegate.commit()
                        if (!fail) return result
                        fail = false
                        return false
                    }
                }
            }
        }
        val target = store("destination", settings = failing)
        val preview = target.previewBackup(payload)
        val before = prefs.all.toMap()
        assertFailsWith<LiveTvStorageFailure> { target.restoreBackup(preview) }
        assertEquals(before, prefs.all)
        assertTrue(target.playlists().isEmpty())
    }

    private class FailingDevice : LiveTvBackupDevice {
        val original = LiveTvBackupSettings(
            LiveTvBackupSettings.Guide(
                showPreview = true, showCombinedGroups = true, showLogos = true, showChannelNumbers = false,
                genreColors = false, genreColorStrength = 50, genreColorDarkness = 20, showCatchUp = true,
                twoLineNames = false, scrollNames = false, loopChannels = true, confirmExit = true,
                inactivityMinutes = 10, showAudioCodec = false,
            ),
            LiveTvBackupSettings.Playback(
                bufferSeconds = 50, playbackDelay = -1, adaptiveBuffering = false, preloadNextReplay = false,
                forwardSkipSeconds = 30, preferSurroundSound = false, timeshift = LiveTvBackupSettings.Timeshift.Off,
                rewindMinutes = 30,
            ),
            mapOf("left" to "default"),
        )
        var current = original
        var attempted = false
        override fun snapshot() = current
        override fun prepare(settings: LiveTvBackupSettings, categories: Set<LiveTvBackupCategory>) =
            object : LiveTvSettingsChange {
                override fun apply() {
                    attempted = true
                    current = settings
                    throw LiveTvStorageFailure()
                }
                override fun rollback() { current = original }
            }
    }

    @Test fun earlierBr2SettingsKeepOriginalAdaptiveTuningAndDefaultGuidePaging() = runBlocking {
        val device = FailingDevice()
        device.current = device.original.copy(playback = device.original.playback.copy(adaptiveBuffering = true))
        val payload = export(device)
        // Default-valued optional fields are omitted, matching the original BR2 format.
        val json = payload.decodeToString()
        assertFalse("adaptiveTargetMs" in json)
        assertFalse("adaptiveSlowdownPercent" in json)
        assertFalse("reverseGuidePaging" in json)
        assertFalse("scrollGroupNames" in json)
        assertFalse("previewGroupsOnFocus" in json)
        val settings = checkNotNull(LiveTvBackup.decode(payload).settings)
        assertFalse(settings.guide.reverseGuidePaging)
        assertFalse(settings.guide.scrollGroupNames)
        assertFalse(settings.guide.previewGroupsOnFocus)
        val playback = settings.playback
        assertTrue(playback.adaptiveBuffering)
        assertEquals(22_500, playback.adaptiveTargetMs)
        assertEquals(3, playback.adaptiveSlowdownPercent)
    }

    @Test fun staleAndFailedDeviceWritesPreserveAccountProfileAndLocalSettings() = runBlocking {
        val device = FailingDevice()
        val imported = device.original.playback.copy(
            preloadNextReplay = true, timeshift = LiveTvBackupSettings.Timeshift.Storage,
            adaptiveBuffering = true, adaptiveTargetMs = 25_000, adaptiveSlowdownPercent = 5,
        )
        device.current = device.original.copy(
            guide = device.original.guide.copy(
                reverseGuidePaging = true, scrollGroupNames = true, previewGroupsOnFocus = true,
            ),
            playback = imported,
        )
        val password = "backup password".toCharArray()
        val file = LiveTvBackupFile.encrypt(export(device), password)
        assertFalse("private-token" in file.decodeToString())
        device.current = device.original
        val target = store("destination")
        target.savePlaylists(emptyList(), listOf(first))
        target.toggle(a)
        target.saveUpdatePolicy(first, policy.copy(pastDays = 1))
        val before = prefs.all.toMap()
        val partial = target.previewBackup(file, password, device)
        val settings = checkNotNull(partial.session.backup.settings)
        assertEquals(imported, settings.playback)
        assertTrue(settings.guide.reverseGuidePaging)
        assertTrue(settings.guide.scrollGroupNames)
        assertTrue(settings.guide.previewGroupsOnFocus)
        assertEquals(LiveTvBackupCategory.entries.toSet() - HiddenChannels, partial.available)
        assertEquals(partial.available - Playback, partial.selected)
        assertFalse(partial.needsRewindFolder || partial.preloadsReplay)
        device.current = device.original.copy(shortcuts = mapOf("left" to "none"))
        assertFailsWith<LiveTvStorageFailure> { target.restoreBackup(partial) }
        assertFalse(device.attempted)
        assertEquals(before, prefs.all)

        device.current = device.original
        val full = target.selectBackup(partial, partial.available)
        assertTrue(full.needsRewindFolder && full.preloadsReplay)
        assertFailsWith<LiveTvStorageFailure> { target.restoreBackup(full) }
        assertTrue(device.attempted)
        assertEquals(device.original, device.current)
        assertEquals(before, prefs.all)
    }
}
