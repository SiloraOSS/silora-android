package org.siloserver.silo.common.livetv

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

class LiveTvBackupEpgTest {
    private val feed = checkNotNull(EpgSource.external("Sports", "https://guide.example/feed?key=private-token"))
    private val sources = listOf(feed, EpgSource.PROVIDER.copy(enabled = false))
    private val assignments = mapOf(11L to EpgAssignment(41, "sports", "Sports"), 12L to EpgAssignment(42, null, "News"))
    private val policy = PlaylistUpdatePolicy(48, 16, channelsOnStart = true, guideDays = 7, pastDays = 3)
    private val encoded = Json.encodeToString(BackupEpg.from(sources, assignments, policy))

    @Test fun preservesSourcePriorityAndAssignmentsWithAndWithoutXmlIds() {
        val restored = Json.decodeFromString<BackupEpg>(encoded)
        restored.validate()
        assertEquals(sources, restored.sources())
        assertEquals(assignments, restored.assignments())
        assertEquals(policy, restored.policy())
        assertFalse("private-token" in restored.toString())
    }

    @Test fun rejectsUnsafeFeedsAmbiguousAssignmentsAndInvalidSchedulesWithoutLeakingUrls() {
        for (invalid in listOf(
            encoded.replace(feed.id, "../outside"),
            encoded.replace(feed.id, "provider"),
            encoded.replace("https://", "file://"),
            encoded.replace("\"target\":12", "\"target\":11"),
            encoded.replace("\"streamId\":41", "\"streamId\":0"),
            encoded.replace("\"guideHours\":16", "\"guideHours\":48"),
            encoded.replace("\"pastDays\":3", "\"pastDays\":-1"),
        )) {
            assertNotEquals(encoded, invalid)
            val restored = Json.decodeFromString<BackupEpg>(invalid)
            val failure = assertFailsWith<IllegalArgumentException> { restored.validate() }
            assertFalse("private-token" in failure.stackTraceToString())
        }
    }
}
