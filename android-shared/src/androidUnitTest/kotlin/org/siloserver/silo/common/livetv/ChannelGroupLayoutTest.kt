package org.siloserver.silo.common.livetv

import kotlin.test.Test
import kotlin.test.assertEquals

class ChannelGroupLayoutTest {
    @Test fun refreshPreservesHiddenAndRenamedGroupsAndAppendsNewOnes() {
        val custom = ChannelGroupLayout(setOf("group-2"), listOf("group-3", "group-2", "group-1"))
        val updated = listOf(LiveGroup("2", "Renamed"), LiveGroup("4", "New"), LiveGroup("1", "One"))
        val rows = custom.arrange(updated) { "group-${it.id}" }
        assertEquals(listOf("Renamed", "One", "New"), rows.map { it.name })
        val moved = custom.reordered(listOf("group-1", "group-2", "group-4"))
        assertEquals(listOf("group-3", "group-1", "group-2", "group-4"), moved.order)
        assertEquals(custom.hidden, moved.hidden)
        assertEquals(moved.order, moved.toggle("group-2").order)
        assertEquals(setOf("group-2"), moved.copy(order = emptyList()).hidden)
    }
}
