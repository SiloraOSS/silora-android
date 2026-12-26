package org.siloserver.silo.tv.dvr

import android.app.Application
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.siloserver.silo.model.server.AccountEntry

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class DvrRepositoryTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val profile = "profile-id"
    private val local = AccountEntry("local-id", "server-id", username = "private-name", profileId = profile)
    private val verified = local.copy(serverUserId = "verified-user")
    private val settings = DvrSettings(DvrDestination("content://fixture/drive"), DvrPadding(3, 10))
    private val program = DvrProgram(DvrChannel("source", 7, "Channel", "Lineup"), 1_000, 2_000, "Program")
    private val timer = DvrAiring(program, requireNotNull(settings.destination), 500, id = "scheduled")
    private val complete = timer.copy(id = "saved", status = DvrStatus.Completed)
    private val media = DvrRecording(complete.id, listOf(DvrPart("part", 1880, 5000, 1_000)))
    private val library = DvrLibrary(settings, listOf(timer, complete), listOf(DvrRule(program, 500))).index(media)
    private fun database() = SQLiteDatabase.openDatabase(context.noBackupFilesDir.resolve("tv-dvr.db").path,
        null, SQLiteDatabase.OPEN_READWRITE)

    @Test fun existingVerifiedAndLegacyHeaderKeysRemainReadableAndContainOnlyDigests() {
        val owner = DvrOwner.of(verified, profile)
        assertEquals("fad871a7c725f8327b52bce24d24e7f7bff60da8bbbed9aa9f7d65e296d72daf", owner.key)
        DvrRepository(context).use { it.change(owner) { library } }
        database().use { db ->
            val old = DvrOwner(owner.server, owner.account, owner.key)
            db.execSQL("UPDATE library SET identity=?", arrayOf(Json.encodeToString(old)))
        }
        DvrRepository(context).use { repo ->
            val found = repo.resolve(verified, profile)
            assertEquals(owner, found)
            assertEquals(library, repo.read(found))
        }
        database().use { db ->
            db.rawQuery("SELECT identity FROM library", null).use { cursor ->
                assertTrue(cursor.moveToFirst())
                val fields = Json.parseToJsonElement(cursor.getString(0)).jsonObject
                assertTrue(fields.values.all { it.jsonPrimitive.content.matches(Regex("[0-9a-f]{64}")) })
            }
        }
    }

    @Test fun verifiedBackfillPreservesObserverTimersAndMediaEvenWhenAnOldWriterPublishes() {
        val original = DvrOwner.of(local, profile)
        DvrRepository(context).use { repo ->
            val flow = repo.observe(original)
            repo.change(original) { library }
            repo.bindAccounts(listOf(verified))
            val owner = repo.resolve(verified, profile)
            assertEquals(original, owner)
            assertSame(flow, repo.observe(owner))
            assertTrue(owner.matches(verified, profile))
            assertFalse(owner.matches(verified.copy(serverUserId = "someone-else"), profile))
            assertEquals(library, flow.value)
            repo.change(original) { it.replace(timer.copy(status = DvrStatus.Starting)) }
            repo.bindAccounts(listOf(verified.copy(username = "renamed")))
            assertEquals(DvrStatus.Starting, repo.read(owner).airing(timer.id)?.status)
        }
        DvrRepository(context).use { repo ->
            val stored = repo.owners().single()
            assertEquals(original, stored)
            assertTrue(stored.belongsTo(verified.copy(localAccountId = "new-login")))
            assertFalse(stored.belongsTo(verified.copy(serverUserId = "changed-user")))
            assertEquals(DvrStatus.Starting, repo.read(stored).airing(timer.id)?.status)
            assertEquals(media, repo.read(stored).recordings[complete.id])
        }
    }

    @Test fun backfillBetweenAttachAndTheFirstWriteKeepsTheBinding() {
        DvrRepository(context).use { repo ->
            val pending = repo.resolve(local, profile)
            repo.bindAccounts(listOf(verified))
            assertTrue(repo.owners().isEmpty())
            repo.change(pending) { library }
        }
        DvrRepository(context).use { repo ->
            val stored = repo.owners().single()
            assertTrue(stored.matches(verified.copy(localAccountId = "returning"), profile))
            assertEquals(library, repo.read(stored))
        }
    }

    @Test fun aNewLoginWithTheSameVerifiedUserRecoversFilesWithoutRearmingTimers() {
        val returned = verified.copy(localAccountId = "new-login")
        val interrupted = timer.copy(id = "interrupted", fixed = true, issue = DvrIssue.Drive)
        val active = timer.copy(id = "active", status = DvrStatus.Recording)
        DvrRepository(context).use { repo ->
            val owner = repo.resolve(local, profile)
            repo.change(owner) {
                library.replace(interrupted).index(media.copy(id = interrupted.id))
                    .replace(active).index(media.copy(id = active.id))
            }
            repo.bindAccounts(listOf(verified))
        }
        // Simulate a process that missed the intermediate signed-out registry.
        DvrRepository(context).use { repo ->
            val previous = repo.owners().single()
            repo.bindAccounts(listOf(returned))
            val owner = repo.resolve(returned, profile)
            val recovered = repo.read(owner)
            assertEquals(DvrSettings(), recovered.settings)
            assertTrue(recovered.rules.isEmpty())
            assertTrue(recovered.airings.all { it.finished })
            assertEquals(complete, recovered.airing(complete.id))
            assertEquals(DvrStatus.Partial, recovered.airing(interrupted.id)?.status)
            assertEquals(DvrStatus.Partial, recovered.airing(active.id)?.status)
            assertEquals(media, recovered.recordings[complete.id])
            assertEquals(setOf("content://fixture/drive"), repo.retainedTrees())
            val stale = assertFailsWith<DvrFailure> { repo.change(previous) { library } }
            assertEquals(DvrIssue.Authorization, stale.issue)
            assertEquals(recovered, repo.read(owner))
            repo.change(owner) { it.copy(settings = settings).replace(timer) }
        }
        DvrRepository(context).use { repo ->
            val current = repo.resolve(returned, profile)
            assertEquals(timer, repo.read(current).airing(timer.id))
            assertEquals(settings, repo.read(current).settings)
        }
    }

    @Test fun delayedPairingIdentityRecoversEarlierVerifiedHistoryIntoTheLiveSchedule() {
        val paired = local.copy(localAccountId = "new-pairing")
        val confirmed = paired.copy(serverUserId = verified.serverUserId)
        val prior = DvrOwner.of(verified, profile)
        val current = DvrOwner.of(paired, profile)
        val earlier = library.copy(airings = listOf(timer.copy(id = "previous"), complete))
        val live = library.copy(airings = listOf(timer), recordings = emptyMap())
        DvrRepository(context).use { repo ->
            repo.change(prior) { earlier }
            val owner = repo.resolve(paired, profile)
            val watch = repo.observe(owner)
            repo.change(owner) { live }
            assertEquals(live, watch.value)
            repo.bindAccounts(listOf(confirmed))
            val linked = repo.resolve(confirmed, profile)
            assertEquals(current, linked)
            assertNotEquals(prior, linked)
            assertEquals(listOf(linked), repo.owners())
            assertSame(watch, repo.observe(linked))
            assertEquals(live.replace(complete).index(media), watch.value)
            assertFailsWith<DvrFailure> { repo.change(prior) { earlier } }
            repo.bindAccounts(listOf(confirmed))
            assertEquals(live.replace(complete).index(media), watch.value)
        }
        DvrRepository(context).use { repo ->
            val restored = repo.resolve(confirmed, profile)
            assertEquals(current, restored)
            assertEquals(live.replace(complete).index(media), repo.read(restored))
        }
    }

    @Test fun otherUsersServersAndProfilesWithTheSameFileIdStaySeparate() {
        val otherUser = verified.copy(serverUserId = "different")
        val otherServer = verified.copy(serverId = "another-server")
        DvrRepository(context).use { repo ->
            val first = repo.resolve(local, profile)
            repo.change(first) { library }
            repo.bindAccounts(listOf(verified))
            val others = listOf(repo.resolve(otherUser, profile), repo.resolve(otherServer, profile),
                repo.resolve(verified, "different-profile"), repo.resolve(local.copy(localAccountId = "unknown"), profile))
            for ((index, other) in others.withIndex()) {
                assertNotEquals(first, other)
                assertEquals(DvrLibrary(), repo.read(other))
                repo.change(other) { library.index(media.copy(resumeMs = index + 1L)) }
            }
            assertEquals(5, repo.owners().distinct().size)
            assertEquals(media, repo.read(first).recordings[complete.id])
            assertFailsWith<IllegalStateException> { repo.resolve(local, profile) }
            assertEquals(library, repo.read(first))
        }
    }

    @Test fun multiMegabyteScheduleAndMediaSurviveUtf8SlicesAndSeparateCheckpoints() {
        val owner = DvrOwner.of(verified, profile)
        val longText = "早☃-".repeat(330_000)
        val large = complete.copy(program = program.copy(description = longText))
        val suffix = "道".repeat(160)
        val parts = List(4500) { DvrPart("part-$it-$suffix", 1880, 1000, 1_000L + it) }
        val index = media.copy(parts = parts)
        val saved = library.replace(large).index(index)
        DvrRepository(context).use { repo -> repo.change(owner) { saved } }
        database().use { db ->
            for (query in listOf("SELECT length(schedule) FROM library", "SELECT length(payload) FROM media")) {
                db.rawQuery(query, null).use { row ->
                    assertTrue(row.moveToFirst())
                    assertTrue(row.getInt(0) > 2 * 1024 * 1024)
                }
            }
        }
        DvrRepository(context).use { repo ->
            assertEquals(saved, repo.read(owner))
            repo.change(owner) { it.index(index.copy(resumeMs = 1234)) }
        }
        DvrRepository(context).use { repo ->
            assertEquals(saved.index(index.copy(resumeMs = 1234)), repo.read(owner))
            repo.change(owner) { DvrSchedule.dismiss(it, complete.id) }
        }
        DvrRepository(context).use { repo ->
            val result = repo.read(owner)
            assertTrue(result.recordings.isEmpty())
            assertTrue(result.airing(complete.id)!!.hidden)
            assertEquals(settings, result.settings)
            assertEquals(timer, result.airing(timer.id))
        }
    }
}
