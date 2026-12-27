package io.legado.app.help.character

import android.app.Application
import io.legado.app.data.entities.BookCharacter
import io.legado.app.help.readaloud.speech.SpeechRoute
import io.legado.app.help.readaloud.speech.SpeechVoiceEngineGroup
import io.legado.app.help.readaloud.speech.SpeechVoiceOption
import io.legado.app.ui.book.read.config.visibleSpeechEngineGroups
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE)
class CharacterRolePresentationTest {
    @Test fun actualChapterRowsExcludeUnspokenAndDoNotRemapStaleIdentity() {
        val library = (1..12).map { BookCharacter(id = it.toLong(), name = "角色$it") }
        val rows = chapterRoleRows(library, listOf(
            ChapterRoleOccurrence(11, "角色11"), ChapterRoleOccurrence(12, "角色12"),
            ChapterRoleOccurrence(11, "角色11"), ChapterRoleOccurrence(99, "角色1"),
            ChapterRoleOccurrence(0, "未识别发言人")
        ), confirmed = true)
        assertEquals(listOf(11L, 12L, null, null), rows.map { it.character?.id })
        assertEquals(listOf(2, 1, 1, 1), rows.map { it.segmentCount })
        assertEquals(4, rows.map { it.key }.distinct().size)
        assertTrue(chapterRoleRows(library, emptyList(), confirmed = true).isEmpty())
        assertTrue(chapterRoleRows(library, listOf(ChapterRoleOccurrence(12, "角色12")),
            confirmed = false).all { it.segmentCount == 0 })
    }

    @Test fun voicePresentationDoesNotTreatManualDefaultAsUnboundOrBrokenAsUsable() {
        val route = SpeechRoute(engineType = SpeechRoute.ENGINE_HTTP, engineValue = "11", speakerName = "音色甲",
            toneID = "tone1", source = SpeechRoute.SOURCE_MANUAL)
        val library = listOf(
            BookCharacter(id = 1, speechRouteJson = route.toJson()),
            BookCharacter(id = 2, speechRouteJson = route.copy(emotionTag = "sad").toJson()),
            BookCharacter(id = 3, speechRouteJson = route.copy(engineValue = "12").toJson()),
            BookCharacter(id = 4),
            BookCharacter(id = 5, voiceBindingPolicy = BookCharacter.VOICE_BINDING_MANUAL_DEFAULT),
            BookCharacter(id = 6, speechRouteJson = "bad-json")
        )
        var resolutions = 0
        val resolved = characterVoicePresentations(library) {
            resolutions++
            VoiceRouteDisplay("本机音源", "已停用".takeIf { _ -> it.engineValue == "12" })
        }
        assertEquals(2, resolutions)
        assertTrue(resolved.getValue(1).shared && resolved.getValue(2).shared)
        assertEquals("手动绑定", resolved.getValue(1).status)
        assertEquals("已停用", resolved.getValue(3).status)
        assertFalse(resolved.getValue(3).shared)
        assertTrue(resolved.getValue(4).attention)
        assertEquals("手动保留默认", resolved.getValue(5).status)
        assertFalse(resolved.getValue(5).needsAttention)
        assertTrue(resolved.getValue(6).attention)
        val inherited = characterVoicePresentations(library, defaultRoute = route) {
            VoiceRouteDisplay("本机音源", null)
        }
        assertEquals("默认：音色甲", inherited.getValue(4).voice)
        assertEquals("本机音源", inherited.getValue(5).source)
        assertEquals("手动保留默认", inherited.getValue(5).status)
    }

    @Test fun librarySearchAndScopeKeepStableRoleIds() {
        val library = listOf(BookCharacter(id = 1, name = "主角", roleLevel = BookCharacter.ROLE_MAIN),
            BookCharacter(id = 2, name = "配角", roleLevel = BookCharacter.ROLE_IMPORTANT),
            BookCharacter(id = 3, name = "普通人"))
        val chapter = mapOf(3L to 5)
        val voices = mapOf(2L to CharacterVoicePresentation("海风", status = "已停用", attention = true))
        fun ids(filter: CharacterListFilter, query: String = "") =
            filteredCharacterRoles(library, chapter, voices, filter, query).map { it.id }
        assertEquals(listOf(3L, 1L, 2L), ids(CharacterListFilter.ALL))
        assertEquals(listOf(3L), ids(CharacterListFilter.CHAPTER))
        assertEquals(listOf(2L), ids(CharacterListFilter.VOICE))
        assertEquals(listOf(1L), ids(CharacterListFilter.MAIN))
        assertEquals(listOf(2L), ids(CharacterListFilter.IMPORTANT, "海风"))
        assertEquals(listOf(3L), ids(CharacterListFilter.NORMAL))
        assertTrue(ids(CharacterListFilter.CHAPTER, "海风").isEmpty())
        // Engine search keeps exact route identity and local supplied order;
        // same-named voices in two sources remain separate rows.
        fun group(key: String,title: String,subtitle: String,voice: String,tag: String) =
            SpeechVoiceEngineGroup(key,title,subtitle,SpeechRoute.ENGINE_HTTP,key,
                listOf(SpeechVoiceOption("voice:$key",SpeechRoute.ENGINE_HTTP,key,title,voice,
                    toneID="id-$key",tags=listOf(tag))))
        val engines=listOf(group("1","甲","本地","海风","标签甲"),
            group("2","乙","在线","海风","标签乙"),group("3","丙","备用","晨光","标签丙"))
        val current=SpeechRoute(engineType=SpeechRoute.ENGINE_HTTP,engineValue="2",toneID="id-2")
        fun engineKeys(query:String)=visibleSpeechEngineGroups(engines,current,query).map{it.key}
        assertEquals(listOf("2","1","3"),engineKeys(""))
        assertEquals(listOf("2","1"),engineKeys(" 海风 "))
        assertEquals(listOf("1"),engineKeys("本地"))
        assertEquals(listOf("3"),engineKeys("ID-3"))
        assertEquals(listOf("2"),engineKeys("标签乙"))
        assertTrue(engineKeys("不存在").isEmpty())
        assertEquals(listOf("1","2","3"),visibleSpeechEngineGroups(engines,SpeechRoute(),"").map{it.key})
        assertEquals(listOf("1","2","3"),engines.map{it.key})
    }
}
