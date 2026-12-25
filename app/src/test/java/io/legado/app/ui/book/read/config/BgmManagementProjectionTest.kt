package io.legado.app.ui.book.read.config

import io.legado.app.data.entities.ReadAloudBgmGroup
import io.legado.app.data.entities.ReadAloudBgmTrack
import org.junit.Assert.*
import org.junit.Test

class BgmManagementProjectionTest {
    private val bgm = ReadAloudBgmTrack.TYPE_BGM
    private val sfx = ReadAloudBgmTrack.TYPE_SFX
    private val groups = listOf(
        ReadAloudBgmGroup(id=13, name="自然配乐", sortOrder=2),
        ReadAloudBgmGroup(id=21, name="环境音效", assetType=sfx, sortOrder=1),
        ReadAloudBgmGroup(id=11, name="备用配乐", sortOrder=1)
    )
    private val tracks = listOf(
        ReadAloudBgmTrack(id=101, groupId=13, name="晨间配乐"),
        ReadAloudBgmTrack(id=102, groupId=13, name="微风配乐"),
        ReadAloudBgmTrack(id=201, groupId=21, name="开门音效", assetType=sfx),
        ReadAloudBgmTrack(id=103, groupId=0, name="默认配乐")
    )

    @Test fun independentScopeSwitchUsesActualSfxAndFreshExpansion() {
        val first=projectBgmRows(bgm,groups,tracks,emptySet(),false,setOf(101))
        assertEquals(listOf(0L,11L,13L),
            first.rows.filterIsInstance<BgmAudioRow.GroupHeader>().map { it.group.id })
        assertEquals(listOf(101L,102L),first.rows.filterIsInstance<BgmAudioRow.TrackItem>().map{it.track.id})
        assertEquals(setOf(11L,13L),first.expanded)
        assertEquals(1,first.rows.filterIsInstance<BgmAudioRow.GroupHeader>().last().selectedCount)
        // A new scope starts with its own expansion and no old selection.
        val second=projectBgmRows(sfx,groups,tracks,emptySet(),false,emptySet())
        assertEquals(listOf(21L),second.rows.filterIsInstance<BgmAudioRow.GroupHeader>().map{it.group.id})
        assertEquals(listOf(201L),second.rows.filterIsInstance<BgmAudioRow.TrackItem>().map{it.track.id})
        assertEquals(setOf(21L),second.expanded)
        assertEquals(0,second.rows.filterIsInstance<BgmAudioRow.GroupHeader>().single().selectedCount)
        assertEquals("环境音效",second.rows.filterIsInstance<BgmAudioRow.TrackItem>().single().groupName)
    }

    @Test fun defaultGroupExplicitExpansionAndRemovedGroupRetention() {
        val result=projectBgmRows(bgm,groups,tracks,setOf(0L,13L,999L),true,setOf(103,102))
        assertEquals(setOf(0L,13L),result.expanded)
        assertEquals(listOf(103L,101L,102L),result.rows.filterIsInstance<BgmAudioRow.TrackItem>().map{it.track.id})
        assertEquals(listOf(1,0,1),result.rows.filterIsInstance<BgmAudioRow.GroupHeader>().map{it.selectedCount})
        val empty=projectBgmRows(sfx,emptyList(),emptyList(),emptySet(),false,emptySet())
        assertEquals(0L,empty.rows.filterIsInstance<BgmAudioRow.GroupHeader>().single().group.id)
        assertTrue(empty.rows.filterIsInstance<BgmAudioRow.TrackItem>().isEmpty())
    }

    @Test fun sameNameLargeChoiceUsesOrderedOriginalIdsAndDistinctDescriptions() {
        val options = listOf(ReadAloudBgmGroup(id=500,name="同名目标")) +
            (1..67).map { ReadAloudBgmGroup(id=it.toLong(),name="测试分组 $it") } +
            ReadAloudBgmGroup(id=501,name="同名目标")
        val descriptions=bgmGroupChoiceDescriptions(options,
            listOf(ReadAloudBgmTrack(id=1,groupId=500)),"配乐")
        assertEquals(69,descriptions.size)
        assertEquals("1 个配乐 · 同名分组 1/2",descriptions.first())
        assertEquals("0 个配乐 · 同名分组 2/2",descriptions.last())
        assertEquals(501L,options[descriptions.indexOf(descriptions.last())].id)
    }
}
