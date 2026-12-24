package io.legado.app.ui.book.read.config

import android.app.Application
import io.legado.app.data.entities.HttpTTS
import io.legado.app.help.readaloud.speech.HttpTtsCustomGroup
import io.legado.app.help.readaloud.speech.HttpTtsProbeStatus
import io.legado.app.help.readaloud.speech.SpeechRoute
import io.legado.app.help.readaloud.speech.SpeechSpeedManager
import io.legado.app.help.readaloud.speech.SpeechVoiceEngineGroup
import io.legado.app.help.readaloud.speech.SpeechVoiceOption
import io.legado.app.help.readaloud.speech.TtsEngineMetadataStore
import io.legado.app.ui.main.my.MySettingsRowModel
import io.legado.app.ui.main.my.MySettingsSectionModel
import io.legado.app.ui.main.my.MyWebServiceUiState
import io.legado.app.ui.main.my.buildVisibleSections
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class SpeakEngineBatchManagementTest {

    private lateinit var storage: TtsEngineMetadataStore.InMemoryStorage

    @Before
    fun setUp() {
        storage = TtsEngineMetadataStore.InMemoryStorage()
        TtsEngineMetadataStore.resetForTest(storage)
    }

    @Test
    fun searchFindsEngineAndPublicVoiceLabelsButNotLoginUrl() {
        val group = SpeechVoiceEngineGroup(
            key = "http:56",
            title = "Next Edge",
            subtitle = "",
            engineType = SpeechRoute.ENGINE_HTTP,
            engineValue = "56",
            options = listOf(
                SpeechVoiceOption("voice-a", "http", "56", "Next Edge", "晓晓", "cmn-Xiao", groupName = "中文")
            ),
            loginUrl = "https://example.invalid?key=sensitive"
        )
        assertTrue(group.matchesEngineSearch("  eDgE  "))
        assertTrue(group.matchesEngineSearch("晓晓"))
        assertTrue(group.matchesEngineSearch("中文"))
        assertTrue(group.matchesEngineSearch("CMN-XIAO"))
        assertFalse(group.matchesEngineSearch("sensitive"))
    }

    @Test
    fun serviceProjectionFoldsOnlyHttpMembersAndRetainsExactCatalogRouteObjects() {
        fun group(type: String, id: String, title: String, voice: String) = SpeechVoiceEngineGroup(
            key = "$type:$id", title = title, subtitle = "", engineType = type, engineValue = id,
            options = listOf(SpeechVoiceOption("voice:$type:$id", type, id, title, voice, "tone:$voice")),
            loginKey = id
        )
        val first = group(SpeechRoute.ENGINE_HTTP, "101", "自定义一", "冰糖")
        val second = group(SpeechRoute.ENGINE_HTTP, "102", "另一个名称", "白桦")
        // A plugin may coincidentally have the same string login key as an HTTP database ID.
        val plugin = group(SpeechRoute.ENGINE_PLUGIN, "101", "离线音色", "甲")
        val standalone = group(SpeechRoute.ENGINE_HTTP, "103", "单独服务", "乙")
        val stale = group(SpeechRoute.ENGINE_HTTP, "104", "旧分组孤立音源", "丙")
        val service = HttpTtsCustomGroup("custom", "共享服务")
        val members = mapOf(101L to "custom", 102L to "custom", 104L to "deleted")
        val catalog = listOf(first, standalone, second, plugin, stale)

        val collapsed = buildHttpServiceEntries(catalog, catalog, listOf(service), members)
        val header = collapsed.first() as HttpServiceListEntry.Header
        assertEquals(2, header.totalSourceCount)
        assertEquals(2, header.totalVoiceCount)
        assertFalse(header.expanded)
        assertEquals(listOf(standalone, plugin, stale), collapsed.filterIsInstance<HttpServiceListEntry.Source>().map { it.group })

        val expanded = buildHttpServiceEntries(catalog, catalog, listOf(service), members, setOf(service.id))
        val children = expanded.filterIsInstance<HttpServiceListEntry.Source>().filter { it.nested }
        assertEquals(listOf(first, second), children.map { it.group })
        assertTrue(first === children[0].group)
        assertTrue(second === children[1].group)
        assertEquals(listOf("101", "102"), children.map { it.group.options.single().toRoute().engineValue })
        assertEquals(listOf("tone:冰糖", "tone:白桦"), children.map { it.group.options.single().toRoute().toneID })
        assertEquals(expanded.size, expanded.map { it.key }.distinct().size)

        val matching = catalog.filter { it.matchesHttpServiceSearch("白桦", members, mapOf(service.id to service)) }
        val searched = buildHttpServiceEntries(matching, catalog, listOf(service), members, revealMatches = true)
        val searchHeader = searched.first() as HttpServiceListEntry.Header
        assertTrue(searchHeader.expanded)
        assertTrue(searchHeader.forcedExpanded)
        assertEquals(2, searchHeader.totalSourceCount)
        assertEquals(listOf(second), searchHeader.members)
        assertEquals(second, searched.filterIsInstance<HttpServiceListEntry.Source>().single().group)
        assertEquals(listOf(first, second), catalog.filter {
            it.matchesHttpServiceSearch("共享服务", members, mapOf(service.id to service))
        })
    }

    @Test
    fun serviceSuggestionReviewShowsOnlyDisplayNamesOrStableIds() {
        val source = HttpTTS(id = 501, name = "☁️ 任意音色 zh-CN-XiaoxiaoNeural",
            url = "https://test.invalid/synth?token=private-query", header = "Authorization: private-header")
        assertEquals("☁️ 任意音色 zh-CN-XiaoxiaoNeural · #501", httpServiceReviewLabel(source))
        assertEquals("音源 #501", httpServiceReviewLabel(source.copy(name = "https://test.invalid?token=private-query")))
        assertEquals("音源 #501", httpServiceReviewLabel(source.copy(name = "Bearer private-header")))
        assertEquals("音源 #501", httpServiceReviewLabel(source.copy(name = "sk-example-private-token")))
    }

    @Test
    fun deletePreflightRequiresEverySelectedSourceToRemainUnchangedAndUnreferenced() {
        val first = HttpTTS(id = 10, name = "第一项")
        val second = HttpTTS(id = 20, name = "第二项")
        val selection = listOf(first, second)
        val rows = selection.associateBy { it.id }
        requireUnreferencedHttpTtsBatch(selection, setOf(99L), rows::get)
        assertTrue(runCatching {
            requireUnreferencedHttpTtsBatch(selection, setOf(20L), rows::get)
        }.exceptionOrNull()?.message.orEmpty().contains("未删除任何音源"))
        assertTrue(runCatching {
            requireUnreferencedHttpTtsBatch(selection, emptySet()) {
                if (it == second.id) second.copy(name = "确认后改名") else rows[it]
            }
        }.exceptionOrNull()?.message.orEmpty().contains("已变更"))
    }

    @Test
    fun customGroupValidationRejectsBlankReservedAndDuplicates() {
        assertTrue(TtsEngineMetadataStore.createHttpGroup("   ").isFailure)
        assertTrue(TtsEngineMetadataStore.createHttpGroup("全部").isFailure)
        assertTrue(TtsEngineMetadataStore.createHttpGroup("未分组").isFailure)
        assertTrue(TtsEngineMetadataStore.createHttpGroup("失效归档").isFailure)
        assertTrue(TtsEngineMetadataStore.createHttpGroup("失效发言人").isFailure)

        val created = TtsEngineMetadataStore.createHttpGroup("  常用男声  ").getOrThrow()
        assertEquals("常用男声", created.name)
        assertTrue(TtsEngineMetadataStore.createHttpGroup("常用男声").isFailure)
        assertTrue(TtsEngineMetadataStore.createHttpGroup("  常用男声 ").isFailure)
    }

    @Test
    fun batchMoveAcrossSearchesPersistsRenameAndDeletePreservesSourcesAndMetadata() {
        val s1 = HttpTTS(id = 101L, name = "甲源", url = "https://a.invalid")
        val s2 = HttpTTS(id = 102L, name = "乙源", url = "https://b.invalid")
        val s3 = HttpTTS(id = 103L, name = "丙源", url = "https://c.invalid")
        val live = mutableMapOf(101L to s1, 102L to s2, 103L to s3)

        val created = TtsEngineMetadataStore.moveHttpSourcesToNewGroup(
            expectedSources = listOf(s1, s2, s3),
            rawName = "主力音源",
            lookup = live::get
        ).getOrThrow()

        // Record speed & archive state on s2 to ensure deleteGroup preserves them.
        val r2 = SpeechRoute(engineType = SpeechRoute.ENGINE_HTTP, engineValue = "102")
        SpeechSpeedManager.setEngineCorrection(r2, 1.25f)
        TtsEngineMetadataStore.saveProbeResult(s2, r2, HttpTtsProbeStatus.AVAILABLE, "ok")

        assertEquals(created.id, TtsEngineMetadataStore.httpGroupIdOf(101L))
        assertEquals(created.id, TtsEngineMetadataStore.httpGroupIdOf(102L))
        assertEquals(created.id, TtsEngineMetadataStore.httpGroupIdOf(103L))

        val renamed = TtsEngineMetadataStore.renameHttpGroup(created.id, "主力v2").getOrThrow()
        assertEquals("主力v2", renamed.name)

        // Simulate restart by reloading from the same storage instance.
        TtsEngineMetadataStore.useStorageForTest(storage)
        assertEquals("主力v2", TtsEngineMetadataStore.httpCustomGroups().single().name)
        assertEquals(created.id, TtsEngineMetadataStore.httpGroupIdOf(103L))

        assertTrue(TtsEngineMetadataStore.deleteHttpGroup(created.id))
        assertTrue(TtsEngineMetadataStore.httpCustomGroups().isEmpty())
        assertNull(TtsEngineMetadataStore.httpGroupIdOf(101L))
        assertNull(TtsEngineMetadataStore.httpGroupIdOf(102L))
        assertEquals(1.25f, SpeechSpeedManager.resolve(r2).effectiveMultiplier, 0.001f)
        assertEquals(HttpTtsProbeStatus.AVAILABLE, TtsEngineMetadataStore.probeRecordFor(s2)?.status)
    }

    @Test
    fun batchMoveRollsBackWhenAnySelectedSourceDeletedBeforeCommit() {
        val s1 = HttpTTS(id = 201L, name = "音源一", url = "https://1.invalid")
        val s2 = HttpTTS(id = 202L, name = "音源二", url = "https://2.invalid")
        val live = mutableMapOf(201L to s1) // s2 deleted before commit

        val moveNew = TtsEngineMetadataStore.moveHttpSourcesToNewGroup(
            expectedSources = listOf(s1, s2),
            rawName = "不应创建",
            lookup = live::get
        )
        assertTrue(moveNew.isFailure)
        assertTrue(TtsEngineMetadataStore.httpCustomGroups().isEmpty())
        assertNull(TtsEngineMetadataStore.httpGroupIdOf(201L))

        val existing = TtsEngineMetadataStore.createHttpGroup("已有组").getOrThrow()
        val moveExisting = TtsEngineMetadataStore.moveHttpSourcesToGroup(
            expectedSources = listOf(s1, s2),
            targetGroupId = existing.id,
            lookup = live::get
        )
        assertTrue(moveExisting.isFailure)
        assertNull(TtsEngineMetadataStore.httpGroupIdOf(201L))
    }

    @Test
    fun deletingHttpSourceCleansMetadataAndFreshImportDoesNotInheritOldState() {
        val src = HttpTTS(id = 301L, name = "旧源", url = "https://old.invalid")
        val group = TtsEngineMetadataStore.createHttpGroup("分组A").getOrThrow()
        TtsEngineMetadataStore.moveHttpSourcesToGroup(listOf(src), group.id) { src }
        val route = SpeechRoute(engineType = SpeechRoute.ENGINE_HTTP, engineValue = "301", toneID = "v1")
        SpeechSpeedManager.setEngineCorrection(route, 0.85f)
        SpeechSpeedManager.setVoiceCorrection(route, 1.30f)
        TtsEngineMetadataStore.saveProbeResult(src, route, HttpTtsProbeStatus.AVAILABLE, "ok")

        // Request-affecting config edit marks probe stale while keeping group & speed.
        val edited = src.copy(url = "https://new.invalid")
        TtsEngineMetadataStore.markHttpProbeStaleIfConfigChanged(edited)
        assertTrue(TtsEngineMetadataStore.probeRecordFor(edited)?.stale == true)
        assertEquals(group.id, TtsEngineMetadataStore.httpGroupIdOf(301L))
        assertEquals(1.30f, SpeechSpeedManager.resolve(route).effectiveMultiplier, 0.001f)

        TtsEngineMetadataStore.onHttpTtsDeleted(listOf(301L))
        assertNull(TtsEngineMetadataStore.httpGroupIdOf(301L))
        assertNull(TtsEngineMetadataStore.probeRecordFor(src))
        assertEquals(1.00f, SpeechSpeedManager.resolve(route).effectiveMultiplier, 0.001f)
    }

    @Test
    fun mySettingsSearchMatchesReadAloudEngineAndTtsKeywords() {
        val sections = listOf(
            MySettingsSectionModel(
                title = "内容与规则",
                rows = listOf(
                    MySettingsRowModel(
                        key = "speakEngineManage",
                        title = "朗读引擎管理",
                        summary = "管理 TTS 引擎、试听音色与分组",
                        searchAliases = listOf("朗读", "引擎", "TTS", "语音")
                    )
                )
            )
        )
        val idle = MyWebServiceUiState(false, "")
        listOf("朗读", "引擎", "TTS", "tts").forEach { keyword ->
            val result = buildVisibleSections(sections, emptyList(), keyword, idle, idle, "跟随系统")
            assertEquals("Expected match for $keyword", 1, result.size)
            assertEquals("speakEngineManage", result.single().rows.single().row.key)
        }
    }
}
