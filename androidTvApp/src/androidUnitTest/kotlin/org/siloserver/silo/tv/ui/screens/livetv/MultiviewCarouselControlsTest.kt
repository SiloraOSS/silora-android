package org.siloserver.silo.tv.ui.screens.livetv

import android.app.Application
import android.os.Looper
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.siloserver.silo.common.livetv.ChannelTransport
import org.siloserver.silo.common.livetv.InsetCorner
import org.siloserver.silo.common.livetv.LiveBufferSize
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.livetv.LiveLoadControl
import org.siloserver.silo.common.livetv.LiveMultiview
import org.siloserver.silo.common.livetv.LivePlaylist
import org.siloserver.silo.common.livetv.LiveTile
import org.siloserver.silo.common.livetv.LiveTvStore
import org.siloserver.silo.common.livetv.MultiviewAccount
import org.siloserver.silo.common.livetv.MultiviewProblem
import org.siloserver.silo.common.livetv.MultiviewSources
import org.siloserver.silo.common.livetv.PlaylistGuide
import org.siloserver.silo.common.livetv.ProviderLogin
import org.siloserver.silo.common.livetv.TvMultiviewPair
import org.siloserver.silo.common.livetv.XtreamConnections
import org.siloserver.silo.common.livetv.XtreamProvider
import org.siloserver.silo.network.DefaultIdentityTransitionBarrier

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w960dp-h540dp-land-television-mdpi")
@androidx.annotation.OptIn(UnstableApi::class)
class MultiviewCarouselControlsTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    private val http = OkHttpClient.Builder().addInterceptor { error("Unexpected media request") }.build()
    private val login = ProviderLogin("https://example.test", "local", "local")
    private val playlist = LivePlaylist(login)
    private val channels = listOf("One", "Two", "Three", "Four", "Five").mapIndexed { index, name ->
        LiveChannel(index + 1L, name, playlist = playlist.key)
    }
    private val session = LiveMultiview<LiveTile>()
    private var keepPlaying = true
    private var controls by mutableStateOf(MultiviewControls(session, keepPlaying = { keepPlaying }))
    private lateinit var store: LiveTvStore
    private val playback = TestCoroutineScheduler()
    private val scope = CoroutineScope(StandardTestDispatcher(playback))
    private var counts = XtreamConnections(4, 0)
    private var renderOnOpen = true
    private var budget = LiveLoadControl(LiveBufferSize.Default, 96 * 1024 * 1024)
    private var primary by mutableStateOf(channels.first())
    private lateinit var owner: ExoPlayer
    private var onTune: (LiveChannel) -> Unit = ::promote

    // LiveTile.open requires a hardware decoder and starts the transport. Construct
    // an idle tile instead, retaining the real reservation, player and audio group.
    private fun open(channel: LiveChannel, fail: (MultiviewProblem) -> Unit): LiveTile {
        val reservation = checkNotNull(budget.reserveTile(false, 4))
        val player = ExoPlayer.Builder(ui.activity).setLoadControl(reservation.loadControl).build()
        val sound = budget.soundFor(owner)
        val transport = ChannelTransport(http, "https://example.test/test.ts".toHttpUrl(), null)
        val report: (MultiviewProblem) -> Unit = {
            controls.losingExtra(primary, channel.key)
            fail(it)
        }
        val constructor = LiveTile::class.java.declaredConstructors.single { !it.isSynthetic }
        constructor.isAccessible = true
        val tile = constructor.newInstance(channel, player, transport, null, null, null, null,
            sound, reservation, report) as LiveTile
        sound.attach(player)
        if (renderOnOpen) tile.onRenderedFirstFrame()
        return tile
    }

    private fun begin() {
        session.begin(primary.key, scope, { true }, { MultiviewAccount(it, null, null) { counts } }, { 4 }, ::open)
    }

    private fun promote(next: LiveChannel) {
        owner.release()
        session.releasePrimary()
        val promoted = checkNotNull(controls.claim(next.key))
        primary = next
        owner = promoted.player
        budget = promoted.loadControl
        begin()
        controls.onPromoted()
    }

    @Before fun startThreeChannels() {
        val context = ui.activity
        store = LiveTvStore(context.getSharedPreferences("carousel", 0), context.filesDir,
            "local", "local", "viewer", DefaultIdentityTransitionBarrier(), 0)
        val guide = PlaylistGuide(playlist, XtreamProvider(login.address, login.username, login.password, http), store)
        val sources = MultiviewSources(mapOf(playlist.key to guide), { _, _ -> }, channels, emptyMap(), emptyList())
        ui.runOnUiThread {
            owner = ExoPlayer.Builder(context).setLoadControl(budget).build()
            begin()
            for (channel in channels.slice(1..2)) {
                session.add(channel)
                playback.runCurrent()
            }
        }
        ui.setContent { key(controls) { controls.Panels(primary, sources) { onTune(it) } } }
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        click("Carousel mode")
        ui.runOnIdle { assertTrue(controls.carousel) }
    }

    @After fun close() {
        ui.mainClock.autoAdvance = true
        ui.runOnUiThread {
            controls.dispose()
            session.close()
            if (::owner.isInitialized) owner.release()
            scope.cancel()
        }
    }

    private fun click(label: String) = ui.onNodeWithText(label).performSemanticsAction(SemanticsActions.OnClick)

    private fun press(code: Int, held: Boolean = false) = ui.runOnUiThread {
        fun send(action: Int, repeat: Int = 0) {
            val key = KeyEvent(0, 0, action, code, repeat)
            val event = if (repeat == 0) key else KeyEvent.changeFlags(key, KeyEvent.FLAG_LONG_PRESS)
            assertTrue(controls.handle(event, primary, onTune))
        }
        send(KeyEvent.ACTION_DOWN)
        if (held) send(KeyEvent.ACTION_DOWN, repeat = 1)
        send(KeyEvent.ACTION_UP)
        Snapshot.sendApplyNotifications()
    }

    private fun expect(center: String, sound: String = center) = ui.runOnUiThread {
        val pictures = controls.pictures(owner, primary, null)
        assertEquals(center, pictures.single { it.selected }.channel.name)
        assertSame(pictures.single { it.channel.name == sound }.engine, budget.soundFor(owner).selected ?: owner)
    }

    private val ExoPlayer.audioEnabled get() = C.TRACK_TYPE_AUDIO !in trackSelectionParameters.disabledTrackTypes

    // The previous sound owner posts completion from its playback looper.
    // Wait for the actual track selection before exercising another handoff.
    private fun expectOnlyAudio(name: String) {
        val pictures = controls.pictures(owner, primary, null)
        repeat(2) {
            pictures.forEach { shadowOf(checkNotNull(it.engine).playbackLooper).idle() }
        }
        shadowOf(owner.applicationLooper).idle()
        assertEquals(name, pictures.single { checkNotNull(it.engine).audioEnabled }.channel.name)
    }

    private fun startInset() {
        ui.runOnIdle { session.removeOne(channels[2].key) }
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        ui.onNodeWithText("Move small picture").assertDoesNotExist()
        click("Picture in picture")
        ui.runOnIdle { assertEquals(InsetCorner.TopRight, controls.inset) }
    }

    @Test fun fullScreenMenuAndBackKeepBothSwappedPicturesAndTheirSoundAfterIdle() {
        startInset()
        press(KeyEvent.KEYCODE_DPAD_UP)
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        click("Swap positions")
        val before = ui.runOnIdle { controls.pictures(owner, primary, null) }
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        click("Full screen")
        ui.mainClock.advanceTimeBy(MULTIVIEW_IDLE_MS + 500)
        ui.runOnIdle {
            assertTrue(controls.expanded)
            assertFalse(controls.idle.dimmed)
            assertFalse(controls.modal)
            assertEquals(before, controls.pictures(owner, primary, null))
            expectOnlyAudio("Two")
            controls.leave(onTune)
            assertFalse(controls.expanded)
            assertEquals(InsetCorner.TopRight, controls.inset)
            assertEquals(before, controls.pictures(owner, primary, null))
        }
        ui.mainClock.advanceTimeBy(MULTIVIEW_BACKGROUND_MS)
        ui.runOnIdle { assertEquals(before, controls.pictures(owner, primary, null)) }
    }

    @Test fun holdingOkThroughARotationKeepsTheCenterAndOnlyReopensOthersAfterFifteenMinutes() {
        addFourth()
        val before = ui.runOnIdle { controls.pictures(owner, primary, null) }
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        press(KeyEvent.KEYCODE_DPAD_CENTER, held = true)
        ui.mainClock.advanceTimeBy(14 * 60_000L)
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        ui.runOnIdle {
            assertTrue(controls.expanded)
            assertEquals(before.map { it.engine }, controls.pictures(owner, primary, null).map { it.engine })
            expectOnlyAudio("Three")
        }
        ui.mainClock.advanceTimeBy(61_000)
        ui.runOnIdle {
            assertTrue(controls.expanded)
            assertSame(before[2].engine, owner)
            assertTrue(before.filterIndexed { i, _ -> i != 2 }.all { it.engine!!.isReleased })
            assertTrue(session.slots.isEmpty())
            assertTrue(owner.audioEnabled)
            controls.leave(onTune)
            assertEquals(before.map { it.channel }, controls.pictures(owner, primary, null).map { it.channel })
        }
        repeat(3) { ui.runOnIdle { playback.advanceUntilIdle() } }
        ui.runOnIdle {
            assertFalse(controls.expanded)
            assertTrue(controls.carousel)
            val after = controls.pictures(owner, primary, null)
            assertEquals(before.map { it.channel }, after.map { it.channel })
            assertSame(before[2].engine, after[2].engine)
            assertTrue(after.all { it.engine?.isReleased == false })
            expectOnlyAudio("Three")
            controls.leave(onTune)
            assertSame(after.first().engine, owner)
        }
    }

    private fun expandSecond() {
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        ui.mainClock.advanceTimeBy(300)
        press(KeyEvent.KEYCODE_DPAD_CENTER, held = true)
        ui.runOnIdle {
            assertTrue(controls.expanded)
            expectOnlyAudio("Two")
        }
    }

    @Test fun disabledBackgroundPlaybackReleasesImmediatelyAndBackRestoresTheSwappedPair() {
        keepPlaying = false
        startInset()
        press(KeyEvent.KEYCODE_DPAD_UP)
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        click("Swap positions")
        val before = ui.runOnIdle { controls.pictures(owner, primary, null) }
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        click("Full screen")
        ui.runOnIdle {
            assertTrue(controls.expanded)
            assertSame(before.first().engine, owner)
            assertTrue(before.last().engine!!.isReleased)
            assertTrue(session.slots.isEmpty())
            controls.leave(onTune)
        }
        ui.runOnIdle { playback.advanceUntilIdle() }
        ui.runOnIdle {
            assertEquals(before.map { it.channel }, controls.pictures(owner, primary, null).map { it.channel })
            assertSame(before.first().engine, owner)
            assertEquals(InsetCorner.TopRight, controls.inset)
            expectOnlyAudio("Two")
        }
    }

    @Test fun backDuringTheImmediateHandoffWaitsForTheSelectedPlayerToBeClaimed() {
        keepPlaying = false
        val before = ui.runOnIdle { controls.pictures(owner, primary, null) }
        var requested: LiveChannel? = null
        onTune = { requested = it }
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        press(KeyEvent.KEYCODE_DPAD_CENTER, held = true)
        ui.runOnIdle {
            assertEquals(channels[1], requested)
            assertTrue(session.slots.isEmpty())
            controls.leave(onTune)
        }
        ui.runOnIdle {
            assertTrue(session.slots.isEmpty())
            promote(checkNotNull(requested))
        }
        repeat(2) { ui.runOnIdle { playback.advanceUntilIdle() } }
        ui.runOnIdle {
            val after = controls.pictures(owner, primary, null)
            assertEquals(before.map { it.channel }, after.map { it.channel })
            assertTrue(controls.carousel)
            assertSame(before[1].engine, owner)
            assertTrue(after.all { it.engine?.isReleased == false })
            expectOnlyAudio("Two")
        }
    }

    @Test fun disablingBackgroundPlaybackAlsoKeepsTheOriginalPrimaryWithoutRetuning() {
        keepPlaying = false
        val original = owner
        press(KeyEvent.KEYCODE_DPAD_CENTER, held = true)
        ui.runOnIdle {
            assertTrue(controls.expanded)
            assertTrue(session.slots.isEmpty())
            assertSame(original, owner)
            controls.leave(onTune)
        }
        repeat(2) { ui.runOnIdle { playback.advanceUntilIdle() } }
        ui.runOnIdle {
            assertSame(original, owner)
            assertTrue(controls.carousel)
            expectOnlyAudio("One")
        }
    }

    @Test fun expandedControlsPassThroughVolumeAndLetTheViewerKeepOnlyTheSelectedStream() {
        expandSecond()
        val selected = ui.runOnIdle {
            assertFalse(controls.handle(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_UP), primary, onTune))
            checkNotNull(session.extra).player
        }
        ui.mainClock.advanceTimeBy(5_000)
        ui.onNodeWithText("Exit Multiview").assertDoesNotExist()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        ui.onNodeWithText("Exit Multiview").assertExists()
        ui.runOnIdle {
            assertTrue(controls.expanded)
            controls.handle(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER), primary, onTune)
            val held = KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER, 1)
            controls.handle(KeyEvent.changeFlags(held, KeyEvent.FLAG_LONG_PRESS), primary, onTune)
            assertFalse(controls.active)
            assertSame(selected, owner)
            assertTrue(owner.audioEnabled)
            assertTrue(session.slots.isEmpty())
        }
    }

    @Test fun secondBackDuringRestoreKeepsTheReadmittedOriginalAndCancelsRemainingChecks() {
        addFourth()
        press(KeyEvent.KEYCODE_DPAD_CENTER, held = true)
        ui.mainClock.advanceTimeBy(MULTIVIEW_BACKGROUND_MS + 500)
        ui.runOnIdle {
            assertEquals("Four", primary.name)
            assertTrue(session.slots.isEmpty())
            controls.leave(onTune)
        }
        // One has opened, Two is waiting on the provider and Three is still queued.
        ui.runOnIdle { playback.advanceUntilIdle() }
        val original = ui.runOnIdle {
            val restored = checkNotNull(session.extra)
            assertEquals("One", restored.channel.name)
            assertTrue(session.slots.single { it.channel.name == "Two" }.tile == null)
            controls.leave(onTune)
            assertFalse(controls.active)
            restored.player
        }
        ui.runOnIdle { playback.advanceUntilIdle() }
        ui.runOnIdle {
            assertSame(original, owner)
            assertTrue(owner.audioEnabled)
            assertFalse(controls.active)
            assertFalse(controls.modal)
            assertTrue(session.slots.isEmpty())
        }
    }

    @Test fun aMutedSecondaryFailureWaitsForBackAndOnlyReopensThatPicture() {
        expandSecond()
        val before = ui.runOnIdle { controls.pictures(owner, primary, null) }
        ui.runOnIdle {
            checkNotNull(session.slots.last().tile).onPlaybackStateChanged(Player.STATE_ENDED)
            shadowOf(Looper.getMainLooper()).idle()
            playback.advanceUntilIdle()
        }
        ui.runOnIdle {
            assertTrue(controls.expanded)
            assertFalse(controls.modal)
            assertTrue(before.last().engine!!.isReleased)
            assertEquals(before.take(2), controls.pictures(owner, primary, null))
            expectOnlyAudio("Two")
            controls.leave(onTune)
        }
        ui.runOnIdle { playback.advanceUntilIdle() }
        ui.runOnIdle {
            val after = controls.pictures(owner, primary, null)
            assertEquals(before.map { it.channel }, after.map { it.channel })
            assertEquals(before.take(2), after.take(2))
            assertTrue(after.last().engine?.isReleased == false)
            assertTrue(controls.carousel)
            assertFalse(controls.modal)
            expectOnlyAudio("Two")
        }
    }

    @Test fun recordingTheExpandedPrimaryReturnsToTheSurvivingPicturesWithoutAnError() {
        press(KeyEvent.KEYCODE_DPAD_CENTER, held = true)
        ui.runOnIdle {
            assertTrue(controls.expanded)
            val original = primary
            assertTrue(controls.releaseForRecording(primary, primary.key, ::promote))
            assertFalse(controls.expanded)
            assertFalse(controls.modal)
            assertEquals(channels.slice(1..2), controls.pictures(owner, primary, null).map { it.channel })
            assertFalse(primary == original)
        }
    }

    @Test fun recordingTheHiddenPrimaryPreservesTheExpandedPictureAndBackDestination() {
        expandSecond()
        ui.runOnIdle {
            val selected = controls.pictures(owner, primary, null).single { it.selected }.engine
            assertTrue(controls.releaseForRecording(primary, primary.key, ::promote))
            assertSame(selected, owner)
            assertTrue(controls.expanded)
            assertFalse(controls.modal)
            controls.leave(onTune)
        }
        repeat(2) { ui.runOnIdle { playback.advanceUntilIdle() } }
        ui.runOnIdle {
            assertFalse(controls.expanded)
            assertFalse(controls.modal)
            controls.leave(onTune)
            assertEquals(channels.first(), primary)
        }
    }

    @Test fun aMutedPrimaryFailureKeepsTheExpandedPlayerAndTheOriginalDeadline() {
        expandSecond()
        val before = ui.runOnIdle { controls.pictures(owner, primary, null) }
        ui.mainClock.advanceTimeBy(14 * 60_000L)
        ui.runOnIdle {
            assertTrue(controls.losingPrimary(primary, ::promote, null))
            assertSame(before[1].engine, owner)
            assertSame(before[2].engine, session.extra?.player)
            assertTrue(before[0].engine!!.isReleased)
            assertTrue(controls.expanded)
            assertFalse(controls.modal)
            expectOnlyAudio("Two")
        }
        ui.mainClock.advanceTimeBy(61_000)
        ui.runOnIdle {
            assertTrue(controls.expanded)
            assertTrue(before[2].engine!!.isReleased)
            assertSame(before[1].engine, owner)
            assertTrue(owner.audioEnabled)
            controls.leave(onTune)
        }
        repeat(2) { ui.runOnIdle { playback.advanceUntilIdle() } }
        ui.runOnIdle {
            val after = controls.pictures(owner, primary, null)
            assertEquals(before.map { it.channel }, after.map { it.channel })
            assertSame(before[1].engine, after[1].engine)
            assertTrue(after.all { it.engine?.isReleased == false })
            expectOnlyAudio("Two")
        }
    }

    @Test fun restoringAfterTheLimitDropsKeepsTheFullScreenPrimaryAndReportsTheRefusal() {
        val original = owner
        press(KeyEvent.KEYCODE_DPAD_CENTER, held = true)
        ui.mainClock.advanceTimeBy(MULTIVIEW_BACKGROUND_MS + 500)
        ui.runOnIdle {
            assertTrue(session.slots.isEmpty())
            counts = XtreamConnections(2, 1)
            controls.leave(onTune)
        }
        repeat(2) { ui.runOnIdle { playback.advanceUntilIdle() } }
        ui.onNodeWithText(ui.activity.getString(org.siloserver.silo.tv.R.string.live_mv_full)).assertExists()
        ui.runOnIdle {
            assertTrue(controls.modal)
            controls.back()
            assertSame(original, owner)
            assertTrue(owner.audioEnabled)
            assertEquals(listOf("One", "Two"), controls.pictures(owner, primary, null).map { it.channel.name })
        }
    }

    @Test fun losingTheOnlyPlayerDuringReturnCancelsChecksBeforeNormalRecovery() {
        keepPlaying = false
        expandSecond()
        ui.runOnIdle { controls.leave(onTune) }
        ui.runOnIdle {
            assertEquals(channels.first().key, session.reserved)
            assertFalse(controls.losingPrimary(primary, onTune, null))
            playback.advanceUntilIdle()
        }
        ui.runOnIdle {
            assertFalse(controls.active)
            assertFalse(controls.modal)
            assertTrue(session.slots.isEmpty())
        }
    }

    @Test fun leavingLiveTvDuringReadmissionCancelsTheLineupAndAnyPendingConnections() {
        press(KeyEvent.KEYCODE_DPAD_CENTER, held = true)
        ui.mainClock.advanceTimeBy(MULTIVIEW_BACKGROUND_MS + 500)
        ui.runOnIdle { controls.leave(onTune) }
        ui.runOnIdle {
            assertEquals(channels[1].key, session.reserved)
            controls.dispose()
            playback.advanceUntilIdle()
        }
        ui.runOnIdle {
            assertFalse(controls.active)
            assertFalse(controls.expanded)
            assertFalse(controls.modal)
            assertTrue(session.slots.isEmpty())
        }
    }

    @Test fun returningFromCarouselOrStartingANewPairRestoresTheConfirmedInset() {
        startInset()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        click("Move small picture")
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        ui.runOnIdle {
            session.add(channels[2])
            playback.advanceUntilIdle()
        }
        ui.runOnIdle {
            assertTrue(controls.carousel)
            assertEquals(null, controls.inset)
            session.removeOne(channels[2].key)
        }
        ui.runOnIdle {
            assertFalse(controls.carousel)
            assertEquals(InsetCorner.BottomRight, controls.inset)
            controls.exit()
        }
        ui.runOnIdle {
            assertEquals(null, controls.inset)
            session.add(channels[3])
            playback.advanceUntilIdle()
        }
        ui.runOnIdle { assertEquals(InsetCorner.BottomRight, controls.inset) }
    }

    @Test fun addingAThirdChannelKeepsTheSelectedInsetLargeAndAudibleInCarousel() {
        startInset()
        press(KeyEvent.KEYCODE_DPAD_UP)
        expect("Two")
        renderOnOpen = false
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        click("Add channel")
        click("Three")
        ui.runOnIdle {
            assertTrue(controls.checkingAddition)
            assertEquals(InsetCorner.TopRight, controls.inset)
            playback.advanceUntilIdle()
            assertTrue(controls.carousel)
            val pictures = controls.pictures(owner, primary, null)
            assertTrue(pictures.last().loading)
            assertEquals("Two", pictures.single { it.selected }.channel.name)
            checkNotNull(session.slots.last().tile).onRenderedFirstFrame()
            assertEquals("Two", controls.pictures(owner, primary, null).single { it.selected }.channel.name)
        }
        ui.runOnIdle { expectOnlyAudio("Two") }
        expect("Two")
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        ui.mainClock.advanceTimeBy(300)
        expect("Three")
    }

    @Test fun checkingAndRefusingAThirdChannelKeepsTheCurrentInset() {
        startInset()
        val players = ui.runOnIdle { controls.pictures(owner, primary, null).map { it.engine } }
        counts = XtreamConnections(4, 4)
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        click("Add channel")
        click("Three")
        ui.runOnIdle {
            assertTrue(controls.checkingAddition)
            assertEquals(InsetCorner.TopRight, controls.inset)
            assertEquals(players, controls.pictures(owner, primary, null).map { it.engine })
            playback.advanceUntilIdle()
        }
        ui.runOnIdle {
            assertEquals(MultiviewProblem.Full, session.problem)
            controls.back()
            assertFalse(controls.checkingAddition)
            assertEquals(InsetCorner.TopRight, controls.inset)
            assertEquals(players, controls.pictures(owner, primary, null).map { it.engine })
            expectOnlyAudio("One")
        }
    }

    @Test fun freshControlsRestoreOnlyConfirmedMovesAndKeepTheCornerWhileSideBySide() {
        fun reopenPair(expected: TvMultiviewPair) {
            ui.runOnIdle {
                controls.dispose()
                controls = MultiviewControls(session, store)
                session.add(channels[1])
                playback.advanceUntilIdle()
                Snapshot.sendApplyNotifications()
            }
            // The playback scheduler doesn't run the new controller's Compose
            // effects. Wait for the menu action that appears after the read.
            ui.waitForIdle()
            press(KeyEvent.KEYCODE_DPAD_CENTER)
            val action = if (expected.pip) "Move small picture" else "Picture in picture"
            ui.waitUntil(5_000) { ui.onAllNodesWithText(action).fetchSemanticsNodes().isNotEmpty() }
            ui.runOnIdle { assertEquals(expected.corner.takeIf { expected.pip }, controls.inset) }
        }
        fun expectSaved(expected: TvMultiviewPair) {
            ui.waitUntil(5_000) {
                ui.waitForIdle()
                runBlocking { store.tvMultiviewPair() == expected }
            }
        }
        val saved = TvMultiviewPair(pip = true, corner = InsetCorner.BottomRight)
        runBlocking { store.saveTvMultiviewPair(saved) }
        reopenPair(saved)
        click("Move small picture")
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        val confirmed = saved.copy(corner = InsetCorner.BottomLeft)
        expectSaved(confirmed)

        press(KeyEvent.KEYCODE_DPAD_CENTER)
        click("Move small picture")
        press(KeyEvent.KEYCODE_DPAD_UP)
        ui.runOnIdle {
            assertEquals(InsetCorner.TopLeft, controls.inset)
            controls.back()
        }
        reopenPair(confirmed)
        click("Side by side")
        val sideBySide = confirmed.copy(pip = false)
        expectSaved(sideBySide)

        reopenPair(sideBySide)
        click("Picture in picture")
        ui.runOnIdle { assertEquals(confirmed.corner, controls.inset) }
        expectSaved(confirmed)
    }

    @Test fun movingTheInsetPreservesPlaybackAndBackCancelsOnlyTheMove() {
        startInset()
        fun players() = controls.pictures(owner, primary, null).map { checkNotNull(it.engine) }
        val initial = ui.runOnIdle { players() }
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        click("Move small picture")
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        ui.runOnIdle { assertEquals(InsetCorner.BottomRight, controls.inset) }
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        ui.runOnIdle {
            assertTrue(controls.modal)
            assertEquals(InsetCorner.BottomLeft, controls.inset)
            assertEquals(initial, players())
            expectOnlyAudio("One")
            controls.back()
            assertFalse(controls.modal)
            assertEquals(InsetCorner.TopRight, controls.inset)
            assertEquals(initial, players())
        }
        expect("One")
    }

    @Test fun confirmingTheInsetWithTapOrHoldKeepsSoundAndSwapKeepsTheCorner() {
        startInset()
        press(KeyEvent.KEYCODE_DPAD_UP)
        expect("Two")
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        click("Move small picture")
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        press(KeyEvent.KEYCODE_DPAD_CENTER, held = true)
        ui.runOnIdle {
            assertFalse(controls.modal)
            assertEquals(InsetCorner.TopLeft, controls.inset)
            expectOnlyAudio("Two")
        }
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        click("Move small picture")
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        ui.runOnIdle {
            assertFalse(controls.modal)
            assertEquals(InsetCorner.BottomLeft, controls.inset)
            expectOnlyAudio("Two")
        }
        press(KeyEvent.KEYCODE_DPAD_UP)
        expect("One")
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        expect("Two")
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        click("Swap positions")
        ui.runOnIdle {
            assertEquals(InsetCorner.BottomLeft, controls.inset)
            assertEquals(listOf("Two", "One"), controls.pictures(owner, primary, null).map { it.channel.name })
            expectOnlyAudio("Two")
            controls.exit()
            assertEquals(null, controls.inset)
        }
    }

    @Test fun losingTheSmallPictureDuringAMoveReturnsControlToTheRemainingPlayer() {
        startInset()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        click("Move small picture")
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        ui.runOnIdle {
            checkNotNull(session.extra).onPlaybackStateChanged(Player.STATE_ENDED)
            shadowOf(Looper.getMainLooper()).idle()
        }
        ui.runOnIdle {
            assertEquals(MultiviewProblem.Playback, session.problem)
            assertEquals(null, controls.inset)
            controls.back()
            assertFalse(controls.active)
            assertFalse(controls.modal)
            assertFalse(controls.handle(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER), primary, onTune))
            expectOnlyAudio("One")
        }
    }

    @Test fun heldDirectionsMoveOnceAndRapidChangesCancelIntermediateSound() {
        ui.mainClock.autoAdvance = false
        press(KeyEvent.KEYCODE_DPAD_RIGHT, held = true)
        ui.mainClock.advanceTimeBy(64)
        expect("Two", sound = "One")
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        // Past the first target's delay, before the new one commits.
        ui.mainClock.advanceTimeBy(112)
        expect("Three", sound = "One")
        ui.mainClock.advanceTimeBy(96)
        expect("Three")
        ui.runOnUiThread { expectOnlyAudio("Three") }
    }

    @Test fun revisitingTheSamePictureBetweenFramesRestartsTheSoundDelay() {
        ui.mainClock.autoAdvance = false
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        ui.mainClock.advanceTimeBy(112)
        // Two presses before the next frame end on Two again. Its first
        // pending handoff must not fire in the middle of the burst.
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        ui.mainClock.advanceTimeBy(80)
        expect("Two", sound = "One")
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        ui.mainClock.advanceTimeBy(300)
        expect("One")
        ui.runOnUiThread { expectOnlyAudio("One") }
    }

    @Test fun losingThePendingCenterSkipsItAndCancelsItsDelayedSwitch() {
        ui.mainClock.autoAdvance = false
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        ui.mainClock.advanceTimeBy(64)
        expect("Two", sound = "One")
        ui.runOnUiThread {
            checkNotNull(session.extra).onPlaybackStateChanged(Player.STATE_ENDED)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(MultiviewProblem.Playback, session.problem)
            assertFalse(controls.carousel)
        }
        ui.mainClock.advanceTimeBy(300)
        expect("Three")
    }

    private fun requestFourth() {
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        click("Add channel")
        click("Four")
    }

    private fun addFourth() {
        requestFourth()
        ui.runOnIdle { playback.runCurrent() }
        ui.waitForIdle()
        expect("Four")
    }

    @Test fun holdingOkOnTheFirstFrameCommitsSoundToTheNewCenterBeforeExpanding() {
        renderOnOpen = false
        requestFourth()
        ui.runOnIdle { playback.runCurrent() }
        // Freeze Compose between the first frame and the automatic sound switch.
        ui.mainClock.autoAdvance = false
        ui.runOnUiThread { checkNotNull(session.slots.last().tile).onRenderedFirstFrame() }
        expect("Four", sound = "One")
        press(KeyEvent.KEYCODE_DPAD_CENTER, held = true)
        ui.runOnUiThread {
            assertTrue(controls.expanded)
            expectOnlyAudio("Four")
            controls.leave(onTune)
        }
        ui.mainClock.advanceTimeBy(300)
        expect("Four")
    }

    @Test fun directionOnTheFirstFrameOverridesTheAutomaticCenter() {
        renderOnOpen = false
        requestFourth()
        ui.runOnIdle {
            playback.runCurrent()
            val loading = checkNotNull(session.slots.last().tile)
            val before = controls.pictures(owner, primary, null)
            assertTrue(before.last().loading)
            assertEquals("One", before.single { it.selected }.channel.name)
            // Press Right from Four before the new lineup's effect can run.
            // One was already audible. Four must never take the audio track.
            loading.onRenderedFirstFrame()
            assertEquals("Four", controls.pictures(owner, primary, null).single { it.selected }.channel.name)
            assertTrue(controls.handle(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT), primary, onTune))
            assertTrue(controls.handle(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_RIGHT), primary, onTune))
            assertEquals("One", controls.pictures(owner, primary, null).single { it.selected }.channel.name)
        }
        ui.mainClock.advanceTimeBy(300)
        expect("One")
        ui.runOnIdle { expectOnlyAudio("One") }
    }

    @Test fun losingTheOriginalKeepsAnAdmittedAdditionUntilItsFirstFrame() {
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        ui.mainClock.advanceTimeBy(300)
        expect("Two")
        renderOnOpen = false
        requestFourth()
        val (center, lower, loading) = ui.runOnIdle {
            playback.runCurrent()
            session.slots.map { checkNotNull(it.tile) }
        }
        ui.runOnIdle {
            assertFalse(loading.ready)
            expectOnlyAudio("Two")
            val original = owner
            assertTrue(controls.losingPrimary(primary, ::promote, null))
            assertTrue(original.isReleased)
            assertSame(center.player, owner)
            assertEquals(listOf(lower, loading), session.slots.map { it.tile })
            assertFalse(loading.player.isReleased)
        }
        ui.runOnIdle {
            assertTrue(controls.modal)
            expectOnlyAudio("Two")
            loading.onRenderedFirstFrame()
        }
        ui.runOnIdle {
            controls.back()
            assertTrue(controls.carousel)
            val pictures = controls.pictures(owner, primary, null)
            assertEquals(listOf("Two", "Three", "Four"), pictures.map { it.channel.name })
            assertEquals(listOf(owner, lower.player, loading.player), pictures.map { it.engine })
            expectOnlyAudio("Four")
        }
        expect("Four")
    }

    @Test fun losingTheOriginalCancelsAnAdditionThatHasNotOpened() {
        requestFourth()
        ui.runOnIdle {
            assertTrue(controls.checkingAddition)
            assertTrue(controls.losingPrimary(primary, ::promote, null))
            playback.advanceUntilIdle()
        }
        ui.runOnIdle {
            controls.back()
            assertFalse(controls.checkingAddition)
            assertFalse(controls.carousel)
            assertEquals(listOf("Three"), session.slots.map { it.channel.name })
            expectOnlyAudio("Two")
        }
        expect("Two")
    }

    @Test fun firstFrameDuringAnUnclaimedPromotionWaitsForAudioOwnership() {
        renderOnOpen = false
        requestFourth()
        val next = ui.runOnIdle {
            playback.runCurrent()
            val loading = checkNotNull(session.slots.last().tile)
            var requested: LiveChannel? = null
            assertTrue(controls.losingPrimary(primary, { requested = it }, null))
            loading.onRenderedFirstFrame()
            checkNotNull(requested)
        }
        // The old sound coordinator ignores selection until the claim.
        ui.runOnIdle {
            assertEquals("Two", next.name)
            promote(next)
        }
        ui.runOnIdle {
            controls.back()
            expectOnlyAudio("Four")
        }
        expect("Four")
    }

    @Test fun losingAnotherTileDuringReleaseStillCentersTheAcceptedReplacement() {
        addFourth()
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        ui.mainClock.advanceTimeBy(300)
        expect("Two")
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        click("Change channel")
        click("Five")
        ui.runOnIdle {
            playback.runCurrent()
            assertTrue(session.slots.single { it.channel.name == "Five" }.tile == null)
            val lower = checkNotNull(session.slots.single { it.channel.name == "Four" }.tile)
            lower.onPlaybackStateChanged(Player.STATE_ENDED)
            shadowOf(Looper.getMainLooper()).idle()
            Snapshot.sendApplyNotifications()
        }
        // Let the problem reach the panel before the release wait finishes.
        ui.runOnIdle {
            assertEquals(MultiviewProblem.Playback, session.problem)
            assertTrue(controls.carousel)
            playback.advanceUntilIdle()
        }
        ui.runOnIdle {
            assertFalse(controls.modal)
            assertTrue(controls.carousel)
            val pictures = controls.pictures(owner, primary, null)
            assertEquals(listOf("One", "Five", "Three"), pictures.map { it.channel.name })
            assertTrue(pictures.none { it.loading })
            expectOnlyAudio("Five")
        }
        expect("Five")
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        ui.mainClock.advanceTimeBy(300)
        expect("Three")
    }

    @Test fun losingTheOriginalDuringRotationPromotesThePendingCenterAndKeepsAllSurvivors() {
        addFourth()
        fun players() = controls.pictures(owner, primary, null).map { checkNotNull(it.engine) }
        val before = ui.runOnIdle { players() }
        ui.mainClock.autoAdvance = false
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        ui.mainClock.advanceTimeBy(64)
        expect("Three", sound = "Four")
        ui.runOnUiThread {
            assertTrue(controls.losingPrimary(primary, ::promote, null))
            assertTrue(before.first().isReleased)
            assertSame(before[2], owner)
            assertTrue(controls.modal)
            controls.back()
            Snapshot.sendApplyNotifications()
        }
        ui.mainClock.advanceTimeBy(300)
        expect("Three")
        ui.runOnUiThread {
            assertTrue(controls.carousel)
            assertEquals(before.drop(1), players())
        }
    }

    private fun replaceOriginal() {
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        click("Change channel")
        click("Four")
        ui.runOnIdle { playback.advanceUntilIdle() }
        ui.runOnIdle { assertEquals("Two", primary.name) }
    }

    @Test fun backExpandsTheOriginalsReplacementEvenAfterAnotherRotation() {
        replaceOriginal()
        expect("Four")
        val replacement = ui.runOnIdle { session.slots.single { it.channel.name == "Four" }.tile!!.player }
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        ui.mainClock.advanceTimeBy(300)
        expect("Three")
        ui.runOnIdle {
            expectOnlyAudio("Three")
            controls.leave { next ->
                // Closing Three must not briefly restore Two before Four takes over.
                assertFalse(owner.isReleased)
                assertFalse(owner.audioEnabled)
                promote(next)
            }
            assertSame(replacement, owner)
            assertTrue(owner.audioEnabled)
            assertFalse(controls.active)
        }
    }

    @Test fun backCannotReplaceAnUnclaimedTransferWhenRemovingTheSurrogatePrimary() {
        replaceOriginal()
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        ui.mainClock.advanceTimeBy(300)
        expect("Two")
        val requests = mutableListOf<String>()
        val peers = ui.runOnIdle {
            val pictures = controls.pictures(owner, primary, null)
            assertEquals(listOf("Four", "Two", "Three"), pictures.map { it.channel.name })
            // Hold the new tune between the panel's request and the player's claim.
            onTune = { requests += it.name }
            pictures.map { checkNotNull(it.engine) }.filterNot { it === owner }
        }
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        click("Remove channel")
        ui.runOnIdle {
            try {
                assertEquals(listOf("Three"), requests)
                controls.leave(onTune)
                assertEquals(listOf("Three"), requests)
                val next = channels[2]
                val during = controls.pictures(controls.incomingPlayer(next.key), next, null)
                assertEquals(peers, during.map { it.engine })
                assertEquals(next.key, during.single { it.selected }.channel.key)
                assertTrue(peers.none { it.isReleased })
                controls.dispose()
                assertTrue(peers.all { it.isReleased })
            } finally {
                // A regression overwriting the incoming tile could strand its player.
                peers.filterNot { it.isReleased }.forEach { it.release() }
            }
        }
    }

    @Test fun failedReplacementKeepsTheSurvivorOnBack() {
        counts = XtreamConnections(4, 4)
        replaceOriginal()
        ui.runOnIdle {
            assertEquals(MultiviewProblem.Full, session.problem)
            controls.back()
            controls.leave { error("Refused channel cannot become the primary") }
            assertFalse(controls.active)
            assertFalse(owner.isReleased)
        }
    }
}
