package org.siloserver.silo.common.livetv

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

class EpgSourceTest {
    private val builtIn = EpgSource.PROVIDER
    private val address = "https://guide.example/region.xml?key=private%2Btoken"
    private val feed = checkNotNull(EpgSource.external(" Local ", " $address "))

    @Test fun oldPlaylistsUseProviderAndNewSettingsPreservePriorityAndDisabledFeeds() {
        assertEquals(listOf(builtIn), EpgSource.decode(null))
        assertEquals("Local", feed.name)
        assertEquals(address, feed.url)
        assertFalse(feed.toString().contains("private"))
        val extra = checkNotNull(EpgSource.external("Other", "http://example.org/data.gz"))
        assertNotEquals(feed.id, extra.id)
        val changed = listOf(feed, builtIn.copy(enabled = false), extra.copy(enabled = false))
        assertEquals(changed, EpgSource.decode(EpgSource.encode(changed)))
    }

    @Test fun malformedSettingsAndUnsafeIdsAreRejectedWithoutExposingSecrets() {
        for (url in listOf("ftp://host/a", "/relative", "https://name:secret@host/x", "https://host/#a",
            "file:///tmp/guide", "https://host/key\nx", "https://host\\feed")) {
            assertNull(EpgSource.external("Feed", url))
        }
        assertNull(EpgSource.external(" ", address))
        for (id in listOf("xtream", "provider", "../feed", "one/two", "")) {
            assertFailsWith<IllegalArgumentException> { EpgSource.encode(listOf(builtIn, feed.copy(id = id))) }
        }
        assertFailsWith<IllegalArgumentException> { EpgSource.encode(listOf(feed)) }
        assertFailsWith<IllegalArgumentException> { EpgSource.encode(listOf(builtIn, feed, feed)) }
        val raw = EpgSource.encode(listOf(builtIn, feed))
        for (invalid in listOf("[]", raw.dropLast(1), raw.replace(feed.id, "../feed"), raw.replace("true", "maybe"))) {
            val failure = assertFailsWith<IllegalArgumentException> { EpgSource.decode(invalid) }
            assertFalse(failure.stackTraceToString().contains("private"))
        }
    }
}
