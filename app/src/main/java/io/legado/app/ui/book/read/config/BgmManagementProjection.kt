package io.legado.app.ui.book.read.config

import io.legado.app.data.entities.ReadAloudBgmGroup
import io.legado.app.data.entities.ReadAloudBgmTrack

internal sealed interface BgmAudioRow {
    data class GroupHeader(
        val group: ReadAloudBgmGroup, val count: Int, val selectedCount: Int, val expanded: Boolean
    ) : BgmAudioRow
    data class TrackItem(val track: ReadAloudBgmTrack, val groupName: String) : BgmAudioRow
}

internal data class BgmManagementPresentation(
    val assetType: String = ReadAloudBgmTrack.TYPE_BGM,
    val summary: String = "",
    val rows: List<BgmAudioRow> = emptyList(),
    val selectedIds: Set<Long> = emptySet(),
    val importing: Boolean = false
)

internal data class BgmProjectedRows(val rows: List<BgmAudioRow>, val expanded: Set<Long>)

/** The previous Activity row projection, with explicit scope filtering.
 * Expansion is computed once by the existing Activity, never by a second
 * Composable state model. Keep the original default-group rules and order. */
internal fun projectBgmRows(
    assetType: String,
    groups: List<ReadAloudBgmGroup>,
    tracks: List<ReadAloudBgmTrack>,
    expanded: Set<Long>,
    expansionInitialized: Boolean,
    selected: Set<Long>
): BgmProjectedRows {
    val scope = ReadAloudBgmTrack.normalizeAssetType(assetType)
    val scopedTracks = tracks.filter { it.normalizedAssetType() == scope }
    val byGroup = scopedTracks.groupBy { it.groupId }
    val rowGroups = (listOf(ReadAloudBgmGroup(id = 0, name = "默认分组",
        assetType = scope, sortOrder = Int.MIN_VALUE)) + groups.filter { it.assetType == scope })
        .distinctBy { it.id }
        .filter { it.id != 0L || byGroup.containsKey(0L) || scopedTracks.isEmpty() }
        .sortedWith(compareBy<ReadAloudBgmGroup> { it.sortOrder }.thenBy { it.id })
    val resolved = if (!expansionInitialized) {
        rowGroups.filterNot { it.id == 0L || it.name == "默认分组" }.map { it.id }.toSet()
    } else expanded.intersect(rowGroups.map { it.id }.toSet())
    val names = rowGroups.associate { it.id to it.displayName() }
    val rows = buildList {
        rowGroups.forEach { group ->
            val groupTracks = byGroup[group.id].orEmpty()
            val open = group.id in resolved
            add(BgmAudioRow.GroupHeader(group, groupTracks.size,
                groupTracks.count { it.id in selected }, open))
            if (open) groupTracks.forEach {
                add(BgmAudioRow.TrackItem(it, names[it.groupId] ?: "默认分组"))
            }
        }
    }
    return BgmProjectedRows(rows, resolved)
}

/** The ordered option index still maps directly to the original group ID.
 * Counts/ordinal distinguish existing duplicate names without relying on names
 * as identities. */
internal fun bgmGroupChoiceDescriptions(
    groups: List<ReadAloudBgmGroup>,
    tracks: List<ReadAloudBgmTrack>,
    assetLabel: String
): List<String> {
    val counts = tracks.groupingBy { it.groupId }.eachCount()
    val duplicates = groups.groupingBy { it.displayName() }.eachCount()
    val ordinal = mutableMapOf<String, Int>()
    return groups.map { group ->
        val name = group.displayName()
        val count = duplicates.getValue(name)
        val position = (ordinal[name] ?: 0) + 1
        ordinal[name] = position
        "${counts[group.id] ?: 0} 个$assetLabel" +
            if (count > 1) " · 同名分组 $position/$count" else ""
    }
}
