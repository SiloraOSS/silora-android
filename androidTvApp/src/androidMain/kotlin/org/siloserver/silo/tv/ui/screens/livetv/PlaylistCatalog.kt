package org.siloserver.silo.tv.ui.screens.livetv

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import org.siloserver.silo.common.store.LiveTvLineupFiles

/** All metadata required to build an EPG without requesting the channel list again. */
internal data class PlaylistCatalog(val groups: List<LiveGroup>, val lineup: GuideLineup)

private const val CATALOG_VERSION = 0x54564301 // TVC, version 1
private const val MAX_ENTRIES = 100_000

private fun validateCatalog(valid: Boolean) {
    if (!valid) throw IOException("Invalid channel catalog")
}

private fun DataOutputStream.writeCount(count: Int) {
    validateCatalog(count in 0..MAX_ENTRIES)
    writeInt(count)
}

private fun DataInputStream.readCount() = readInt().also { validateCatalog(it in 0..MAX_ENTRIES) }

internal fun LiveTvLineupFiles.writePlaylistCatalog(key: String, catalog: PlaylistCatalog): Boolean {
    val (groups, lineup) = catalog
    if (lineup.channels.isEmpty()) return false
    return writeCatalog(key) { out ->
        out.writeInt(CATALOG_VERSION)
        out.writeCount(groups.size)
        for (group in groups) {
            out.writeUTF(group.id)
            out.writeUTF(group.name)
            validateCatalog(out.size() <= LiveTvLineupFiles.MAX_CATALOG_BYTES)
        }
        out.writeCount(lineup.channels.size)
        for (row in lineup.channels) {
            validateCatalog(row.id > 0 && row.name.isNotBlank() && row.archiveDays >= 0)
            out.writeLong(row.id)
            out.writeUTF(row.name)
            out.writeInt(row.archiveDays)
            out.writeBoolean(row.groupId != null)
            row.groupId?.let(out::writeUTF)
            validateCatalog(out.size() <= LiveTvLineupFiles.MAX_CATALOG_BYTES)
        }
        // Xtream may include guide IDs for unnamed streams. Preserve the
        // independent mappings and keep signed artwork URLs in memory only.
        out.writeCount(lineup.guideIds.size)
        for ((id, guideId) in lineup.guideIds) {
            out.writeLong(id)
            out.writeUTF(guideId)
            validateCatalog(out.size() <= LiveTvLineupFiles.MAX_CATALOG_BYTES)
        }
        out.writeCount(lineup.logos.values.count { it.reusable })
        for ((id, logo) in lineup.logos) {
            if (!logo.reusable) continue
            out.writeLong(id)
            out.writeUTF(logo.url)
            validateCatalog(out.size() <= LiveTvLineupFiles.MAX_CATALOG_BYTES)
        }
    }
}

internal fun LiveTvLineupFiles.readPlaylistCatalog(key: String): PlaylistCatalog? = readCatalog(key) { input ->
    validateCatalog(input.readInt() == CATALOG_VERSION)
    val groups = List(input.readCount()) { LiveGroup(input.readUTF(), input.readUTF()) }
    val channels = List(input.readCount()) {
        val id = input.readLong()
        val name = input.readUTF()
        val days = input.readInt()
        val group = if (input.readBoolean()) input.readUTF() else null
        LiveChannel(id, name, archiveDays = days, groupId = group)
    }
    validateCatalog(channels.isNotEmpty())
    val ids = buildMap { repeat(input.readCount()) { put(input.readLong(), input.readUTF()) } }
    val logos = buildMap { repeat(input.readCount()) { put(input.readLong(), ChannelLogo(input.readUTF())) } }
    PlaylistCatalog(groups, GuideLineup(ids, logos, channels))
}
