package io.legado.app.help.readaloud.plugin

import android.app.Application
import io.legado.app.data.entities.ReadAloudSpeakerGroupItem
import io.legado.app.data.entities.TtsVoicePackEngine
import io.legado.app.data.entities.TtsVoicePackSpeaker
import io.legado.app.help.readaloud.speech.SpeechRoute
import io.legado.app.help.readaloud.speech.SpeechVoiceCatalogRepository
import io.legado.app.help.readaloud.speech.SpeechVoiceGroupRepository
import io.legado.app.help.readaloud.speech.TtsEngineMetadataStore
import io.legado.tts.plugin.api.TtsAudioData
import io.legado.tts.plugin.api.TtsCancellationSignal
import io.legado.tts.plugin.api.TtsEngineDescriptor
import io.legado.tts.plugin.api.TtsEngineMode
import io.legado.tts.plugin.api.TtsEngineProvider
import io.legado.tts.plugin.api.TtsSpeakerDescriptor
import io.legado.tts.plugin.api.TtsSynthesisRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class TtsPluginCatalogAndRoutingTest {

    private lateinit var storage: TtsEngineMetadataStore.InMemoryStorage

    @Before
    fun setUp() {
        storage = TtsEngineMetadataStore.InMemoryStorage()
        TtsEngineMetadataStore.resetForTest(storage)
    }

    @Test
    fun speechRouteRoundTripsPluginType() {
        val route = SpeechRoute(
            engineType = SpeechRoute.ENGINE_PLUGIN,
            engineValue = "demo_engine",
            speakerName = "晓明",
            toneID = "xiaoming",
            emotionName = "开心",
            emotionTag = "happy",
            source = SpeechRoute.SOURCE_MANUAL
        )
        val parsed = SpeechRoute.fromTtsEngineValue(route.toJson())
        assertEquals(SpeechRoute.ENGINE_PLUGIN, parsed.engineType)
        assertEquals("demo_engine", parsed.engineValue)
        assertEquals("xiaoming", parsed.toneID)
        assertEquals("happy", parsed.emotionTag)
    }

    @Test
    fun pluginGroupsReportMissingPluginWarningAndStyles() {
        val engine = TtsVoicePackEngine(engineCode = "demo_pack", name = "示例语音包", isOffline = false)
        val speaker = TtsVoicePackSpeaker(
            id = "demo_pack:v1",
            engineCode = "demo_pack",
            code = "v1",
            name = "语音一",
            stylesJson = """[{"code":"warm","name":"温暖","paramKey":"style"}]"""
        )

        val unloaded = SpeechVoiceCatalogRepository.pluginGroups(
            dynamicView = { null },
            engines = listOf(engine),
            speakers = listOf(speaker),
            providers = emptyList()
        )
        assertEquals(1, unloaded.size)
        assertTrue(unloaded[0].warning.isNotBlank())
        assertEquals(1, unloaded[0].emotions.size)
        assertEquals("warm", unloaded[0].emotions[0].emotionTag)

        val fakeProvider = fakeProvider("demo_pack", "示例插件")
        val loaded = SpeechVoiceCatalogRepository.pluginGroups(
            dynamicView = { null },
            engines = listOf(engine),
            speakers = listOf(speaker),
            providers = listOf(fakeProvider)
        )
        assertEquals("", loaded[0].warning)
        assertEquals(SpeechRoute.ENGINE_PLUGIN, loaded[0].engineType)
    }

    @Test
    fun pluginRouteIdentityIgnoresDisplayRename() {
        val a = ReadAloudSpeakerGroupItem(
            engineType = SpeechRoute.ENGINE_PLUGIN,
            engineValue = "demo_pack",
            toneID = "v1",
            speakerName = "旧名"
        )
        val b = a.copy(speakerName = "新名")
        assertEquals(SpeechVoiceGroupRepository.itemKey(a), SpeechVoiceGroupRepository.itemKey(b))
    }

    @Test
    fun detectsPerSpeakerStylesAndPopulatesMetadata() {
        val engine = TtsVoicePackEngine(engineCode = "StyleEngine", name = "风格引擎", isOffline = false)
        val sp1 = TtsVoicePackSpeaker(
            id = "StyleEngine:s1",
            engineCode = "StyleEngine",
            code = "s1",
            name = "播音女声",
            desc = "清亮播音",
            avatarPath = "/tmp/s1.png",
            tagsJson = """["女声","zh-CN"]""",
            stylesJson = """[{"code":"news","name":"新闻","paramKey":"style"}]"""
        )
        val sp2 = TtsVoicePackSpeaker(
            id = "StyleEngine:s2",
            engineCode = "StyleEngine",
            code = "s2",
            name = "普通男声",
            stylesJson = "[]"
        )
        val fakeProvider = fakeProvider("styleengine", "风格插件")
        val mixedGroups = SpeechVoiceCatalogRepository.pluginGroups(
            dynamicView = { null },
            engines = listOf(engine),
            speakers = listOf(sp1, sp2),
            providers = listOf(fakeProvider)
        )
        assertEquals(1, mixedGroups.size)
        assertTrue(mixedGroups[0].hasPerSpeakerStyles)
        assertEquals("清亮播音", mixedGroups[0].options[0].description)
        assertEquals("/tmp/s1.png", mixedGroups[0].options[0].avatarPath)
        assertEquals(listOf("女声", "zh-CN"), mixedGroups[0].options[0].tags)
        assertEquals(1, mixedGroups[0].options[0].styles.size)
        assertEquals("", mixedGroups[0].warning)

        val uniformGroups = SpeechVoiceCatalogRepository.pluginGroups(
            dynamicView = { null },
            engines = listOf(engine),
            speakers = listOf(sp1, sp2.copy(stylesJson = sp1.stylesJson)),
            providers = listOf(fakeProvider)
        )
        assertFalse(uniformGroups[0].hasPerSpeakerStyles)
    }

    @Test
    fun disablingSingleSubEngineHidesItAndBlocksAliasesWithoutAffectingSiblings() {
        val pkg = "com.example.multiplugin"
        val pA = fakeProvider("engine_a", "引擎A", builtIn = listOf(TtsSpeakerDescriptor("a", "A")))
        val pB = fakeProvider("engine_b", "引擎B", aliases = setOf("engine_b_alias"))
        val pC = fakeProvider("engine_c", "引擎C", builtIn = listOf(TtsSpeakerDescriptor("c", "C")))

        val packB = TtsVoicePackEngine(engineCode = "engine_b", name = "语音包B", sourcePluginId = pkg)
        val spB = TtsVoicePackSpeaker(id = "engine_b:v1", engineCode = "engine_b", code = "v1", name = "音色B1")

        // Disable B only (canonical code).
        TtsEngineMetadataStore.setPluginEngineDisabled(pkg, "engine_b", disabled = true)

        fun disabledCheck(code: String): Boolean {
            val canonical = when {
                code.equals("engine_b", ignoreCase = true) || code.equals("engine_b_alias", ignoreCase = true) -> "engine_b"
                else -> code
            }
            return TtsEngineMetadataStore.isPluginEngineDisabled(pkg, canonical)
        }

        // Pure providers + voice-pack engine: normal catalog omits B and alias, keeps A and C.
        val active = SpeechVoiceCatalogRepository.pluginGroups(
            dynamicView = { null },
            engines = listOf(packB),
            speakers = listOf(spB),
            providers = listOf(pA, pB, pC),
            includeDisabled = false,
            disabledCheck = ::disabledCheck
        )
        assertEquals(listOf("engine_a", "engine_c"), active.map { it.engineValue })

        // Alias lookup also evaluates as disabled.
        assertTrue(disabledCheck("ENGINE_B_ALIAS"))
        assertTrue(disabledCheck("ENGINE_B"))
        assertFalse(disabledCheck("engine_a"))
        assertFalse(disabledCheck("engine_c"))

        // Management view (includeDisabled = true) still sees B with warning label.
        val all = SpeechVoiceCatalogRepository.pluginGroups(
            dynamicView = { null },
            engines = listOf(packB),
            speakers = listOf(spB),
            providers = listOf(pA, pB, pC),
            includeDisabled = true,
            disabledCheck = ::disabledCheck
        )
        assertEquals(3, all.size)
        assertEquals("已在插件管理中停用", all.first { it.engineValue == "engine_b" }.warning)

        // Same engine code in another package is NOT affected.
        assertFalse(TtsEngineMetadataStore.isPluginEngineDisabled("com.other.plugin", "engine_b"))

        // Persists across reload.
        TtsEngineMetadataStore.useStorageForTest(storage)
        assertTrue(TtsEngineMetadataStore.isPluginEngineDisabled(pkg, "engine_b"))

        // Re-enable restores B.
        TtsEngineMetadataStore.setPluginEngineDisabled(pkg, "engine_b", disabled = false)
        val restored = SpeechVoiceCatalogRepository.pluginGroups(
            dynamicView = { null },
            engines = listOf(packB),
            speakers = listOf(spB),
            providers = listOf(pA, pB, pC),
            includeDisabled = false,
            disabledCheck = ::disabledCheck
        )
        assertEquals(3, restored.size)
    }

    @Test
    fun customInstanceUsesCustomDisplayNameWithAndWithoutDynamicSpeakersAndGeneratesPrefixedCode() {
        val openaiProvider = fakeProvider(
            code = "cloud_openai",
            name = "OpenAI 兼容语音",
            prefixes = setOf("cloud_openai_", "openai_"),
            builtIn = listOf(TtsSpeakerDescriptor(code = "alloy", name = "Alloy"))
        )
        val noPrefixProvider = fakeProvider(code = "fixed_only", name = "固定单实例")
        val routerProvider = fakeProvider(
            code = "multitts_router",
            name = "路由兜底",
            prefixes = setOf("multitts_router_")
        )

        assertEquals("cloud_openai_", TtsPluginManager.instancePrefixFor(openaiProvider))
        assertEquals(null, TtsPluginManager.instancePrefixFor(noPrefixProvider))
        assertEquals(null, TtsPluginManager.instancePrefixFor(routerProvider))

        val code1 = TtsPluginManager.nextInstanceCode(openaiProvider, setOf("cloud_openai_a1b2c3")) { "A1B2-C3" }
        assertEquals(null, code1) // collision on every repeat with same suffix

        val seq = ArrayDeque(listOf("a1b2c3", "d4e5f6"))
        val uniqueCode = TtsPluginManager.nextInstanceCode(openaiProvider, setOf("cloud_openai_a1b2c3")) {
            seq.removeFirst()
        }
        assertEquals("cloud_openai_d4e5f6", uniqueCode)
        assertTrue(openaiProvider.supportsEngine(uniqueCode!!))

        // Before dynamic speaker refresh (falls back to builtInSpeakers): MUST show custom instance name.
        val instanceBeforeRefresh = TtsVoicePackEngine(
            engineCode = uniqueCode,
            name = "硅基流动",
            engineType = TtsPluginManager.ENGINE_TYPE_PLUGIN_INSTANCE,
            isOffline = false
        )
        val beforeGroups = SpeechVoiceCatalogRepository.pluginGroups(
            dynamicView = { null },
            engines = listOf(instanceBeforeRefresh),
            speakers = emptyList(),
            providers = listOf(openaiProvider)
        )
        val beforeOpt = beforeGroups.first { it.engineValue == uniqueCode }.options.first()
        assertEquals("硅基流动", beforeOpt.engineName)
        assertEquals("alloy", beforeOpt.toneID)

        // A configured source with no actual speaker never produces a synthetic default.
        val emptyProvider = fakeProvider(
            code = "cloud_openai",
            name = "OpenAI 兼容语音",
            prefixes = setOf("cloud_openai_")
        )
        val fallbackGroups = SpeechVoiceCatalogRepository.pluginGroups(
            dynamicView = { null },
            engines = listOf(instanceBeforeRefresh),
            speakers = emptyList(),
            providers = listOf(emptyProvider)
        )
        assertTrue(fallbackGroups.none { it.engineValue == uniqueCode })
        assertTrue(fallbackGroups.flatMap { it.options }.none { it.key.endsWith(":default") })

        // After dynamic speaker refresh + rename: MUST show renamed custom name.
        val renamedInstance = instanceBeforeRefresh.copy(name = "硅基流动-主力")
        val dynamicSpeaker = TtsVoicePackSpeaker(
            id = "$uniqueCode:v1",
            engineCode = uniqueCode,
            code = "v1",
            name = "克隆女声"
        )
        val afterGroups = SpeechVoiceCatalogRepository.pluginGroups(
            dynamicView = { null },
            engines = listOf(renamedInstance),
            speakers = listOf(dynamicSpeaker),
            providers = listOf(openaiProvider)
        )
        val afterOpt = afterGroups.first { it.engineValue == uniqueCode }.options.first()
        assertEquals("硅基流动-主力", afterOpt.engineName)
        assertEquals("v1", afterOpt.toneID)
    }

    @Test
    fun dynamicVoiceDirectoryExposesOnlyProvedConcreteVoices() {
        val engine = TtsVoicePackEngine("fixture_dynamic", name = "音源")
        val provider = fakeProvider(engine.engineCode, "音源", builtIn =
            listOf(TtsSpeakerDescriptor("builtin", "默认描述")))
        val saved = TtsVoicePackSpeaker(id = "old", engineCode = engine.engineCode, code = "old", name = "旧配音")
        val current = saved.copy(id = "new", code = "new", name = "新配音")
        fun groups(proved: Set<String>) = SpeechVoiceCatalogRepository.pluginGroups(
            engines = listOf(engine), speakers = listOf(saved, current), providers = listOf(provider),
            dynamicView = { TtsPluginManager.DynamicCatalogView(proved, emptySet(), "fixture") }
        )
        assertTrue(groups(emptySet()).isEmpty())
        assertEquals(listOf("new"), groups(setOf("new")).single().options.map { it.toneID })
        assertEquals("old", saved.code)
    }

    private fun fakeProvider(
        code: String,
        name: String,
        aliases: Set<String> = emptySet(),
        prefixes: Set<String> = emptySet(),
        builtIn: List<TtsSpeakerDescriptor> = emptyList()
    ) = object : TtsEngineProvider {
        override val descriptor = TtsEngineDescriptor(
            engineCode = code,
            displayName = name,
            mode = TtsEngineMode.ONLINE
        )

        override fun supportsEngine(engineCode: String): Boolean {
            val lower = engineCode.lowercase()
            return lower == code.lowercase() ||
                aliases.any { it.equals(engineCode, ignoreCase = true) } ||
                prefixes.any { lower.startsWith(it.lowercase()) }
        }

        override fun builtInSpeakers(): List<TtsSpeakerDescriptor> = builtIn

        override fun synthesize(request: TtsSynthesisRequest, cancellation: TtsCancellationSignal): TtsAudioData {
            return TtsAudioData.Pcm16Mono(24000, ByteArray(0))
        }
    }
}
