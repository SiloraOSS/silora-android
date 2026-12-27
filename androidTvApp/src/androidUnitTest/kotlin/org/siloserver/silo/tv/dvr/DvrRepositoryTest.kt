package org.siloserver.silo.tv.dvr

import android.app.Application
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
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

    private fun DvrRepository.hydrated(owner: DvrOwner): DvrLibrary {
        val visible = read(owner)
        return visible.copy(recordings = visible.recordings.mapValues { (id, _) -> checkNotNull(media(owner, id)) })
    }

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
            assertEquals(library, repo.hydrated(found))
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
            assertEquals(library.index(media.compact()), flow.value)
            assertEquals(library, repo.hydrated(owner))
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
            assertEquals(media, repo.media(stored, complete.id))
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
            assertEquals(library, repo.hydrated(stored))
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
            assertEquals(media, repo.media(owner, complete.id))
            assertTrue(recovered.recordings.values.all { it.summary != null && it.parts.isEmpty() })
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
            assertEquals(live.replace(complete).index(media.compact()), watch.value)
            assertEquals(live.replace(complete).index(media), repo.hydrated(linked))
            assertFailsWith<DvrFailure> { repo.change(prior) { earlier } }
            repo.bindAccounts(listOf(confirmed))
            assertEquals(live.replace(complete).index(media.compact()), watch.value)
            assertEquals(live.replace(complete).index(media), repo.hydrated(linked))
        }
        DvrRepository(context).use { repo ->
            val restored = repo.resolve(confirmed, profile)
            assertEquals(current, restored)
            assertEquals(live.replace(complete).index(media), repo.hydrated(restored))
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
            assertEquals(media, repo.media(first, complete.id))
            assertFailsWith<IllegalStateException> { repo.resolve(local, profile) }
            assertEquals(library, repo.hydrated(first))
        }
    }

    @Test fun versionOneUpgradeLoadsInterruptedWorkButDefersHistoryUntilFirstVisit() = runBlocking {
        val owner = DvrOwner.of(verified, profile)
        val active = timer.copy(status = DvrStatus.Recording)
        val growing = media.copy(id = active.id)
        val saved = media.copy(gaps = listOf(DvrGap(1002, 1003)), resumeMs = 1350, firstWrite = 1000, lastWrite = 1006)
        val original = library.replace(active).index(saved).index(growing)
        SQLiteDatabase.openOrCreateDatabase(context.noBackupFilesDir.resolve("tv-dvr.db"), null).use { db ->
            db.execSQL("CREATE TABLE library(owner TEXT PRIMARY KEY, identity TEXT NOT NULL, schedule BLOB NOT NULL)")
            db.execSQL("CREATE TABLE media(owner TEXT NOT NULL, id TEXT NOT NULL, payload BLOB NOT NULL, PRIMARY KEY(owner,id))")
            db.execSQL("INSERT INTO library VALUES(?,?,?)", arrayOf(owner.key, Json.encodeToString(owner),
                Json.encodeToString(original.copy(recordings = emptyMap())).toByteArray()))
            for (item in listOf(saved, growing)) {
                db.execSQL("INSERT INTO media VALUES(?,?,?)", arrayOf(owner.key, item.id, Json.encodeToString(item).toByteArray()))
            }
            db.version = 1
        }
        val finished = active.copy(status = DvrStatus.Partial)
        DvrRepository(context).use { repo ->
            val observed = repo.observe(owner)
            val legacy = observed.value.recordings.getValue(saved.id)
            assertEquals(-1, legacy.summary?.partCount)
            assertFalse(legacy.hasParts)
            assertFalse(legacy.playable)
            assertEquals(growing, observed.value.recordings[active.id])
            assertEquals(active, observed.value.airing(active.id))
            repo.change(owner) { it.replace(finished) }
            assertEquals(growing.compact(), observed.value.recordings[active.id])
        }
        DvrRepository(context).use { repo ->
            val observed = repo.observe(owner)
            assertEquals(-1, observed.value.recordings.getValue(saved.id).summary?.partCount)
            assertEquals(growing.compact(), observed.value.recordings[active.id])
            repo.backfill(owner)
            assertEquals(DvrTotals(1, 5000, 1880, true), observed.value.recordings.getValue(saved.id).summary)
            assertEquals(original.replace(finished), repo.hydrated(owner))
        }
        DvrRepository(context).use { repo ->
            assertEquals(saved.compact(), repo.read(owner).recordings[saved.id])
            assertEquals(original.replace(finished), repo.hydrated(owner))
        }
    }

    @Test fun aBookmarkOrDamagedPlaybackPrefixCannotRewriteTheOriginalIndex() {
        val owner = DvrOwner.of(verified, profile)
        val extra = DvrPart("extra", 188, 1000, 1005)
        val saved = media.copy(parts = media.parts + extra, firstWrite = 1000, lastWrite = 1006)
        DvrRepository(context).use { repo ->
            repo.change(owner) { library.index(saved) }
            val summary = repo.read(owner).recordings.getValue(saved.id)
            assertTrue(summary.hasParts && summary.playable)
            assertEquals(DvrTotals(2, 6000, 2068, false), summary.summary)
            assertTrue(summary.parts.isEmpty() && summary.gaps.isEmpty())
            repo.change(owner) { it.index(summary.copy(resumeMs = 2500)) }
            for (partial in listOf(summary.copy(lastWrite = 1001), saved.copy(parts = media.parts),
                    saved.copy(parts = saved.parts.reversed()), summary.copy(summary = null))) {
                assertFailsWith<IllegalArgumentException> {
                    repo.change(owner) { it.replace(timer.copy(status = DvrStatus.Skipped)).index(partial) }
                }
            }
            assertEquals(saved.copy(resumeMs = 2500), repo.media(owner, complete.id))
        }
        database().use { db ->
            db.rawQuery("SELECT payload FROM media", null).use { row ->
                assertTrue(row.moveToFirst())
                assertContentEquals(Json.encodeToString(saved).toByteArray(), row.getBlob(0))
            }
        }
        val recovered = saved.copy(parts = saved.parts + extra.copy(location = "tail", start = 1006), lastWrite = 1007)
        DvrRepository(context).use { repo ->
            assertEquals(timer, repo.read(owner).airing(timer.id))
            assertEquals(saved.copy(resumeMs = 2500), repo.media(owner, complete.id))
            repo.change(owner) { it.index(recovered) }
        }
        DvrRepository(context).use { repo ->
            assertEquals(recovered.copy(resumeMs = 2500), repo.media(owner, complete.id))
            repo.change(owner) { DvrSchedule.dismiss(it, complete.id) }
        }
        database().use { db ->
            db.rawQuery("SELECT id FROM media_summary", null).use { assertFalse(it.moveToFirst()) }
        }
    }

    @Test fun coldAlarmAndRepeatedLibraryVisitsRetainNoHistoricalExtents() {
        val owner = DvrOwner.of(verified, profile)
        val parts = List(1024) { DvrPart("file", 1880, 4000, 1000 + 4L * it, offset = 1880L * it) }
        val history = List(40) { complete.copy(id = "episode-$it") }
        val recordings = history.associate { it.id to media.copy(id = it.id, parts = parts) }
        DvrRepository(context).use { repo ->
            repo.change(owner) { library.copy(airings = history + timer, recordings = recordings) }
        }
        // Reading even one unrelated payload here would break the cold alarm.
        database().use { db ->
            db.execSQL("UPDATE media SET payload=? WHERE id=?", arrayOf("bad".toByteArray(), history.first().id))
        }
        DvrRepository(context).use { repo ->
            val observed = repo.observe(owner)
            assertEquals(timer, observed.value.airing(timer.id))
            assertEquals(40 * 1024, observed.value.recordings.values.sumOf { checkNotNull(it.summary).partCount })
            for (row in history.takeLast(3)) assertEquals(recordings[row.id], repo.media(owner, row.id))
            assertFailsWith<IllegalArgumentException> { repo.media(owner, history.first().id) }
            assertTrue(observed.value.recordings.values.all { it.parts.isEmpty() && it.playable })
            repo.change(owner) { it.replace(timer.copy(status = DvrStatus.Scheduled)) }
            assertEquals(DvrStatus.Scheduled, observed.value.airing(timer.id)?.status)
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
            assertEquals(saved, repo.hydrated(owner))
            assertEquals(index.compact(), repo.read(owner).recordings[complete.id])
            repo.change(owner) { it.index(index.copy(resumeMs = 1234)) }
        }
        DvrRepository(context).use { repo ->
            assertEquals(saved.index(index.copy(resumeMs = 1234)), repo.hydrated(owner))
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
