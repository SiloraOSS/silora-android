package org.siloserver.silo.tv.dvr

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.siloserver.silo.common.livetv.LiveTvStore
import org.siloserver.silo.common.player.ActivePlayerHolder
import org.siloserver.silo.common.profiles.ProfileAwayTracker
import org.siloserver.silo.common.profiles.ProfileLaunchBehavior
import org.siloserver.silo.common.profiles.ProfileLaunchPreferences
import org.siloserver.silo.model.server.CachedProfile
import org.siloserver.silo.network.AccountSignIn
import org.siloserver.silo.network.AndroidServerRegistry
import org.siloserver.silo.network.DefaultIdentityTransitionBarrier
import org.siloserver.silo.network.EncryptedTokenManagerImpl
import org.siloserver.silo.network.IdentityTransitionBarrier
import org.siloserver.silo.network.IdentityTransitionKind
import org.siloserver.silo.network.ServerRegistry
import org.siloserver.silo.network.TokenManager
import org.siloserver.silo.tv.data.preferences.LiveTvExperiment

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class DvrSessionsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val prefs = context.getSharedPreferences("dvr-login", Context.MODE_PRIVATE)
    private val barrier = DefaultIdentityTransitionBarrier()
    private val accounts = AndroidServerRegistry(prefs, barrier)
    private val tokens = EncryptedTokenManagerImpl(prefs, accounts, barrier)
    private val live = LiveTvExperiment(prefs).apply { setEnabled(true) }
    private val launchPrefs = ProfileLaunchPreferences(prefs)
    private val away = ProfileAwayTracker(launchPrefs, ActivePlayerHolder())
    private val repo = DvrRepository(context)
    private val app = koinApplication {
        modules(module {
            single<SharedPreferences> { prefs }
            single<IdentityTransitionBarrier> { barrier }
            single<ServerRegistry> { accounts }
            single<TokenManager> { tokens }
            single { live }
            single { away }
            single { launchPrefs }
        })
    }
    private val sessions = DvrSessions(app.koin, context, repo)
    private val profile = "profile"
    private val active get() = requireNotNull(accounts.activeAccount.value)

    @After fun finish() {
        repo.close()
        app.close()
    }

    private suspend fun signIn(user: String?, protected: Boolean = false) {
        val server = accounts.addOrUpdate("https://fixture.example")
        val local = tokens.replaceAccountSession(
            serverId = server, accessToken = "fixture-access", refreshToken = "fixture-refresh",
            expiresIn = 3600, profileId = profile, profileToken = if (protected) "fixture-proof" else null,
            account = AccountSignIn(serverUserId = user, username = "same-name"),
        )
        accounts.setCachedProfiles(local, listOf(CachedProfile(profile, "Viewer", hasPin = protected)))
    }

    private suspend fun foreground() = assertNotNull(
        LiveTvStore.open(prefs, context.filesDir, active, tokens, barrier, barrier.generation.value),
    )

    private suspend fun select(target: String?, proof: String? = null) {
        barrier.changing(IdentityTransitionKind.PROFILE_SWITCH) {
            tokens.setProfileIdentity(target, proof)
            accounts.setProfileId(active.serverId, target)
        }
    }

    private suspend fun withGuest(protected: Boolean = false) {
        accounts.setCachedProfiles(active.localAccountId, listOf(
            CachedProfile(profile, "Viewer", hasPin = protected), CachedProfile("guest", "Guest")))
        launchPrefs.setBehavior(ProfileLaunchBehavior.EveryTime)
    }

    @Test fun unprotectedColdStartNeedsTheCurrentAccountAndDoesNotReadTheDvrDatabase() = runBlocking {
        signIn("first")
        val owner = DvrOwner.of(active, profile)
        val database = context.noBackupFilesDir.resolve("tv-dvr.db")
        assertFalse(database.exists())
        assertTrue(sessions.current(owner))
        assertFalse(sessions.current(DvrOwner.of(active, "different-profile")))
        assertFalse(sessions.current(DvrOwner.of(active.copy(serverId = "different-server"), profile)))
        assertFalse(database.exists())
        assertNotNull(sessions.open(owner))
        live.setEnabled(false)
        assertNull(sessions.open(owner))
        live.setEnabled(true)
        signIn("second")
        assertFalse(sessions.current(owner))
        assertNull(sessions.open(owner))
    }

    @Test fun aLockedProfileWithoutPermissionDoesNotSpendAnIdleWakeAheadOfTheCurrentOne() = runBlocking {
        signIn("first", protected = true)
        val owner = DvrOwner.of(active, profile)
        val guest = DvrOwner.of(active, "guest")
        val other = DvrOwner.of(active.copy(serverId = "elsewhere"), profile)
        val all = listOf(other, guest, owner)
        assertTrue(sessions.forDispatch(all).isEmpty())
        assertEquals(owner, sessions.attach(foreground()))
        assertEquals(listOf(owner), sessions.forDispatch(all))
        withGuest(protected = true)
        assertEquals(listOf(guest, owner), sessions.forDispatch(all))
        launchPrefs.markBackgrounded()
        assertEquals(profile, active.profileId)
        assertEquals(listOf(guest), sessions.forDispatch(all))
        // The choice of alarm never grants the right to open the source.
        assertFalse(sessions.current(guest))
        assertNull(sessions.open(owner))
        assertNull(sessions.openForRecording(owner))
        launchPrefs.clearBackgroundedAt()
        select("guest")
        assertEquals(listOf(guest), sessions.forDispatch(all))
        select(profile, "fixture-proof")
        assertEquals(listOf(guest), sessions.forDispatch(all))
        assertEquals(owner, sessions.attach(foreground()))
        assertEquals(listOf(guest, owner), sessions.forDispatch(all))
    }

    @Test fun recordingSurvivesThePickerAndGuestSelectionWithoutChangingTheViewer() = runBlocking {
        signIn("first")
        withGuest()
        val owner = assertNotNull(sessions.attach(foreground()))
        val guest = DvrOwner.of(active, "guest")
        val both = listOf(guest, owner)
        away.requestSelection()
        select(null)
        assertFalse(sessions.current(owner))
        assertTrue(sessions.canRecord(owner))
        val picker = assertNotNull(sessions.openForRecording(owner))
        assertNull(sessions.attach(picker))
        assertNull(tokens.getProfileId())
        select("guest")
        away.onSelectionHandled()
        assertFalse(picker.identityCurrent)
        val viewer = foreground()
        assertEquals(guest, sessions.attach(viewer))
        launchPrefs.markBackgrounded()
        assertEquals(both, sessions.forDispatch(both))
        val background = assertNotNull(sessions.openForRecording(owner))
        assertNull(sessions.attach(background))
        assertNull(sessions.resolve(background))
        assertNull(sessions.open(owner))
        assertFalse(sessions.current(owner))
        assertTrue(viewer.identityCurrent)
        assertEquals("guest", tokens.getProfileId())
        assertEquals("guest", active.profileId)
        assertTrue(launchPrefs.requiresSelectionAfterBackground())
        withGuest(protected = true)
        assertFalse(sessions.canRecord(owner))
        assertEquals(listOf(guest), sessions.forDispatch(both))
        assertNull(sessions.openForRecording(owner))
        accounts.setCachedProfiles(active.localAccountId, listOf(CachedProfile("guest", "Guest")))
        assertNull(sessions.openForRecording(owner))
    }

    @Test fun lockedRecordingRequiresProofToEnableAndDoesNotGrantBrowsingEvenAfterRestart() = runBlocking {
        signIn("first", protected = true)
        withGuest(protected = true)
        val owner = DvrOwner.of(active, profile)
        assertFalse(sessions.canEnableLockedRecording(owner))
        assertNull(sessions.openForRecording(owner))
        assertEquals(owner, sessions.attach(foreground()))
        assertTrue(sessions.canEnableLockedRecording(owner))
        launchPrefs.markBackgrounded()
        assertFalse(sessions.canEnableLockedRecording(owner))
        assertNull(sessions.openForRecording(owner))
        launchPrefs.clearBackgroundedAt()
        select(profile)
        assertNull(sessions.attach(foreground()))
        assertFalse(sessions.current(owner))
        assertFalse(sessions.canRecord(owner))
        assertNull(sessions.openForRecording(owner))
        assertFalse(sessions.canEnableLockedRecording(owner))
        select(profile, "fixture-proof")
        assertEquals(owner, sessions.attach(foreground()))
        assertTrue(sessions.canEnableLockedRecording(owner))
        repo.change(owner) { it.copy(settings = DvrSettings(DvrDestination(), recordWhileLocked = true)) }
        select("guest")
        launchPrefs.markBackgrounded()
        assertFalse(sessions.current(owner))
        assertTrue(sessions.canRecord(owner))
        assertFalse(sessions.canEnableLockedRecording(owner))
        DvrRepository(context).use { restored ->
            val cold = DvrSessions(app.koin, context, restored)
            assertNotNull(cold.openForRecording(owner))
            assertEquals(listOf(owner), cold.forDispatch(restored.owners()))
            assertNull(cold.open(owner))
            assertFalse(cold.current(owner))
            assertEquals("guest", tokens.getProfileId())
            assertEquals("guest", active.profileId)
        }
        repo.change(owner) { it.copy(settings = it.settings.copy(recordWhileLocked = false)) }
        assertNull(sessions.openForRecording(owner))
        assertTrue(sessions.forDispatch(repo.owners()).isEmpty())
        repo.change(owner) { it.copy(settings = it.settings.copy(recordWhileLocked = true)) }
        tokens.signOutCurrentServer()
        assertFalse(sessions.canRecord(owner))
        assertNull(sessions.openForRecording(owner))
    }

    @Test fun addedPinInvalidatesAnUnprotectedVisitWithoutAProfileSwitch() = runBlocking {
        signIn("first")
        val owner = assertNotNull(sessions.attach(foreground()))
        assertTrue(sessions.canRecord(owner))
        withGuest(protected = true)
        assertFalse(sessions.current(owner))
        assertFalse(sessions.canRecord(owner))
        assertNull(sessions.attach(foreground()))
        assertFalse(sessions.canEnableLockedRecording(owner))
        assertTrue(sessions.forDispatch(listOf(owner)).isEmpty())
    }

    @Test fun successfulPickerSelectionRearmsOnHomeButAStaleCallbackCannot() = runBlocking {
        signIn("first", protected = true)
        withGuest(protected = true)
        val owner = DvrOwner.of(active, profile)
        repo.change(owner) { it.copy(settings = DvrSettings(DvrDestination())) }
        val earlier = sessions.generation
        select(profile, "fixture-proof")
        sessions.selected(earlier)
        assertFalse(sessions.canRecord(owner))
        away.requestSelection()
        sessions.selected(sessions.generation)
        assertFalse(sessions.canRecord(owner))
        away.onSelectionHandled()
        sessions.selected(sessions.generation)
        assertTrue(sessions.canRecord(owner))
        assertEquals(listOf(owner), sessions.forDispatch(repo.owners()))
        launchPrefs.setBehavior(ProfileLaunchBehavior.AfterOneHour)
        launchPrefs.markBackgrounded()
        assertTrue(sessions.canWakeAt(owner, dvrNow() + 60))
        assertFalse(sessions.canWakeAt(owner, dvrNow() + 3601))
        assertTrue(sessions.canWakeAt(DvrOwner.of(active, "guest"), dvrNow() + 3601))
        launchPrefs.setBehavior(ProfileLaunchBehavior.EveryTime)
        launchPrefs.markBackgrounded()
        sessions.selected(sessions.generation)
        assertFalse(sessions.canRecord(owner))
        assertTrue(sessions.forDispatch(repo.owners()).isEmpty())
    }

    @Test fun protectedIdentityNeedsForegroundProofAfterSelectionAndEveryTransition() = runBlocking {
        signIn("first", protected = true)
        val owner = DvrOwner.of(active, profile)
        val store = foreground()
        assertEquals(owner, sessions.resolve(store))
        assertNull(sessions.open(owner))
        assertEquals(owner, sessions.attach(store))
        assertNotNull(sessions.open(owner))
        away.requestSelection()
        assertNull(sessions.attach(store))
        away.onSelectionHandled()
        assertNull(sessions.open(owner))
        val current = foreground()
        assertEquals(owner, sessions.attach(current))
        barrier.changing(IdentityTransitionKind.PROFILE_SWITCH) { }
        assertNull(sessions.attach(current))
        assertNull(sessions.open(owner))
        assertEquals(owner, sessions.attach(foreground()))
        accounts.setCachedProfiles(active.localAccountId, listOf(CachedProfile("other", "Other")))
        assertNull(sessions.open(owner))
    }

    @Test fun coldRecordingWaitsForIdentityTransitionAndRechecksTheProfileBeforeReturning() = runBlocking {
        signIn("first")
        val owner = DvrOwner.of(active, profile)
        val release = CompletableDeferred<Unit>()
        val changing = launch(start = CoroutineStart.UNDISPATCHED) {
            barrier.changing(IdentityTransitionKind.PROFILE_SWITCH) { release.await() }
        }
        val open = async(start = CoroutineStart.UNDISPATCHED) { sessions.open(owner) }
        try {
            assertFalse(open.isCompleted)
            accounts.setCachedProfiles(active.localAccountId, listOf(CachedProfile("different", "Viewer")))
        } finally {
            release.complete(Unit)
        }
        changing.join()
        assertNull(open.await())
    }

    @Test fun verifiedBackfillDuringAProtectedVisitKeepsCurrentProofAndTheSameStore() = runBlocking {
        signIn(null, protected = true)
        val store = foreground()
        val owner = assertNotNull(sessions.attach(store))
        val pending = DvrAiring(DvrProgram(DvrChannel("local", 1, "Channel", "Source"), 100, 200, "Show"),
            DvrDestination(), 50)
        repo.change(owner) { it.replace(pending) }
        val generation = barrier.generation.value
        // AuthRepository.backfillAccountIdentities publishes verified /me
        // through this registry call, independently of a profile transition.
        accounts.setAccountIdentity(active.localAccountId, "verified", "renamed")
        assertTrue(sessions.current(owner))
        repo.bindAccounts(accounts.accounts.value)
        assertTrue(sessions.current(owner))
        assertEquals(generation, barrier.generation.value)
        assertNotNull(sessions.open(owner))
        assertEquals(owner, sessions.attach(store))
        assertEquals(pending, repo.read(owner).airings.single())
        val cold = DvrSessions(app.koin, context, repo)
        assertNull(cold.open(owner))
    }

    @Test fun aNewVerifiedLoginCannotUseAnOldGrantOrRestoreThePreviousSchedule() = runBlocking {
        signIn(null)
        val store = foreground()
        val owner = assertNotNull(sessions.attach(store))
        val timer = DvrAiring(DvrProgram(DvrChannel("local", 1, "Channel", "Source"), 100, 200, "Show"),
            DvrDestination(), 50)
        val saved = timer.copy(id = "kept", status = DvrStatus.Completed)
        repo.change(owner) { it.replace(timer).replace(saved) }
        accounts.setAccountIdentity(active.localAccountId, "verified", "same-name")
        repo.bindAccounts(accounts.accounts.value)
        tokens.signOutCurrentServer()
        assertNull(sessions.attach(store))
        assertNull(sessions.open(owner))
        signIn("another")
        val other = assertNotNull(sessions.attach(foreground()))
        assertTrue(repo.read(other).airings.isEmpty())
        tokens.signOutCurrentServer()
        signIn("verified")
        assertFalse(sessions.current(owner))
        val returned = assertNotNull(sessions.attach(foreground()))
        assertEquals(owner.key, returned.key)
        assertEquals(listOf(saved), repo.read(returned).airings)
        repo.change(returned) { it.replace(timer) }
        assertNull(sessions.resolve(store))
        assertEquals(timer, repo.read(returned).airing(timer.id))
        assertFalse(sessions.current(owner))
        assertTrue(sessions.current(returned))
    }
}
