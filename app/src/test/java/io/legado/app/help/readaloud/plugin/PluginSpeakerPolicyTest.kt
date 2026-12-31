package io.legado.app.help.readaloud.plugin

import android.app.Application
import io.legado.app.constant.PreferKey
import io.legado.app.data.entities.TtsVoicePackEngine
import io.legado.app.data.entities.TtsVoicePackSpeaker
import io.legado.app.help.readaloud.speech.*
import io.legado.tts.plugin.api.*
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class PluginSpeakerPolicyTest {
    private lateinit var storage: TtsEngineMetadataStore.InMemoryStorage
    private val store = TtsEngineMetadataStore

    @Before
    fun reset() {
        storage = TtsEngineMetadataStore.InMemoryStorage()
        store.resetForTest(storage)
    }

    private fun route(engine: String, code: String) = SpeechRoute(
        engineType = SpeechRoute.ENGINE_PLUGIN, engineValue = engine, toneID = code
    )

    @Test
    fun persistedPolicyUsesExactInstanceAndExactCaseSensitiveSpeaker() {
        assertTrue(store.setPluginSpeakerStatus("Engine-A", "Voice|1", PluginSpeakerStatus.DISABLED))
        assertTrue(store.setPluginSpeakerStatus("ENGINE-A", "voice|1", PluginSpeakerStatus.REMOVED))
        assertFalse(store.setPluginSpeakerStatus("engine-a", "Voice|1", PluginSpeakerStatus.DISABLED))
        assertEquals(PluginSpeakerStatus.DISABLED, store.pluginSpeakerStatus("engine-a", "Voice|1"))
        assertEquals(PluginSpeakerStatus.REMOVED, store.pluginSpeakerStatus("engine-a", "voice|1"))
        assertEquals(PluginSpeakerStatus.ENABLED, store.pluginSpeakerStatus("engine-a-2", "Voice|1"))
        val backedUp = requireNotNull(storage.getString(PreferKey.ttsPluginSpeakerPolicy))
        val restored = TtsEngineMetadataStore.InMemoryStorage()
        restored.putString(PreferKey.ttsPluginSpeakerPolicy, backedUp)
        store.useStorageForTest(restored)
        assertEquals(mapOf("Voice|1" to PluginSpeakerStatus.DISABLED, "voice|1" to PluginSpeakerStatus.REMOVED),
            store.pluginSpeakerStatuses("engine-a"))
        assertTrue(store.setPluginSpeakerStatus("engine-a", "voice|1", PluginSpeakerStatus.ENABLED))
        assertEquals(setOf("Voice|1"), store.pluginSpeakerStatuses("engine-a").keys)
    }

    @Test
    fun newBackupRecordsExplicitEmptyButLegacyMissingPreferencePreservesLocalPolicy() {
        store.setPluginSpeakerStatus("e", "v", PluginSpeakerStatus.DISABLED)
        val key = PreferKey.ttsPluginSpeakerPolicy
        val localPolicy = requireNotNull(storage.getString(key))
        val legacy = emptyMap<String, String>()
        // Restore merges present keys only: a legacy backup cannot clear a newer policy.
        storage.putStrings(legacy)
        assertEquals(PluginSpeakerStatus.DISABLED, store.pluginSpeakerStatus("e", "v"))

        val newEmpty = store.withPluginSpeakerPolicyBackupDefault(legacy)
        assertEquals("{}", newEmpty[key])
        storage.putString(key, requireNotNull(newEmpty[key]) as String)
        store.onHttpGroupingPreferencesRestored()
        assertEquals(PluginSpeakerStatus.ENABLED, store.pluginSpeakerStatus("e", "v"))

        val newNonEmpty = store.withPluginSpeakerPolicyBackupDefault(mapOf(key to localPolicy))
        assertEquals(localPolicy, newNonEmpty[key])
        storage.putString(key, requireNotNull(newNonEmpty[key]) as String)
        store.onHttpGroupingPreferencesRestored()
        assertEquals(PluginSpeakerStatus.DISABLED, store.pluginSpeakerStatus("e", "v"))
    }

    @Test
    fun suppressionsFilterAfterCatalogSelectionAndCanBeRestoredAfterRefresh() {
        val instances = listOf(TtsVoicePackEngine("instance-a", name = "A"), TtsVoicePackEngine("instance-b", name = "B"))
        val first = TtsVoicePackSpeaker(id = "a:voice1", engineCode = "instance-a", code = "voice1", name = "一")
        val second = TtsVoicePackSpeaker(id = "a:voice2", engineCode = "instance-a", code = "voice2", name = "二")
        val sibling = TtsVoicePackSpeaker(id = "b:voice1", engineCode = "instance-b", code = "voice1", name = "三")
        val rows = listOf(first, second, sibling)
        store.setPluginSpeakerStatus("instance-a", "voice1", PluginSpeakerStatus.DISABLED)
        store.setPluginSpeakerStatus("instance-a", "voice2", PluginSpeakerStatus.REMOVED)
        fun groups(catalog: List<TtsVoicePackSpeaker>, management: Boolean = false) =
            SpeechVoiceCatalogRepository.pluginGroups(instances, catalog, emptyList(),
                disabledCheck = { false }, includeSuppressedSpeakers = management, dynamicView = { null })
        val active = groups(rows)
        assertTrue(active.none { it.engineValue == "instance-a" })
        assertEquals(listOf("voice1"), active.first { it.engineValue == "instance-b" }.options.map { it.toneID })
        assertEquals(listOf("voice1", "voice2"), groups(rows, true).first { it.engineValue == "instance-a" }.options.map { it.toneID })
        // A dynamic provider refresh may temporarily remove the descriptor; policy
        // must survive and keep it out of the active list when it reappears.
        groups(listOf(first, sibling))
        assertEquals(PluginSpeakerStatus.REMOVED, store.pluginSpeakerStatus("instance-a", "voice2"))
        assertTrue(groups(rows).none { it.engineValue == "instance-a" })
        store.setPluginSpeakerStatus("instance-a", "voice2", PluginSpeakerStatus.ENABLED)
        assertEquals(listOf("voice2"), groups(rows).first { it.engineValue == "instance-a" }.options.map { it.toneID })
        assertEquals("二", second.name)
        assertEquals("a:voice2", second.id)
    }

    @Test
    fun providerOwnedCatalogSuppressionSurvivesWithoutDeletingProviderDescriptor() {
        val voices = listOf(TtsSpeakerDescriptor("one", "一"), TtsSpeakerDescriptor("two", "二"))
        val provider = object : TtsEngineProvider {
            override val descriptor = TtsEngineDescriptor("provider", "名称")
            override fun supportsEngine(engineCode: String) = engineCode.equals("provider", ignoreCase = true)
            override fun builtInSpeakers() = voices
            override fun synthesize(request: TtsSynthesisRequest, cancellation: TtsCancellationSignal): TtsAudioData =
                error("目录整理不得调用合成")
        }
        store.setPluginSpeakerStatus("provider", "one", PluginSpeakerStatus.DISABLED)
        store.setPluginSpeakerStatus("provider", "two", PluginSpeakerStatus.REMOVED)
        assertTrue(SpeechVoiceCatalogRepository.pluginGroups(emptyList(), emptyList(), listOf(provider),
            disabledCheck = { false }, dynamicView = { null }).isEmpty())
        val managed = SpeechVoiceCatalogRepository.pluginGroups(emptyList(), emptyList(), listOf(provider),
            disabledCheck = { false }, includeSuppressedSpeakers = true, dynamicView = { null })
        assertEquals(listOf("one","two"), managed.single().options.map { it.toneID })
        store.setPluginSpeakerStatus("provider", "two", PluginSpeakerStatus.ENABLED)
        assertEquals(listOf("two"), SpeechVoiceCatalogRepository.pluginGroups(emptyList(), emptyList(), listOf(provider),
            disabledCheck = { false }, dynamicView = { null }).single().options.map { it.toneID })
        assertEquals(2, provider.builtInSpeakers().size)
    }

    @Test
    fun disabledAllowsExplicitSampleOnlyRemovedNeverSynthesizesAndBlankDefaultsConservative() {
        store.setPluginSpeakerStatus("e", "v", PluginSpeakerStatus.DISABLED)
        assertEquals(PluginSpeakerStatus.DISABLED, store.pluginSpeakerPlaybackSuppression("e", "v"))
        assertNull(store.pluginSpeakerPlaybackSuppression("e", "v", explicitSample = true))
        assertNull(store.pluginSpeakerPlaybackSuppression("e", "V"))
        assertEquals(PluginSpeakerStatus.DISABLED, store.pluginSpeakerPlaybackSuppression("e", ""))
        assertNull(store.pluginSpeakerPlaybackSuppression("another", ""))
        val ambiguousDefault = SpeechRouteAvailability.evaluate(route("e", ""), emptyMap())
        assertEquals("默认音色不明确", ambiguousDefault.badgeLabel)
        assertTrue(ambiguousDefault.detail.contains("请选择具体可用发音人"))
        assertTrue(ambiguousDefault.isUserSuppressed)
        val disabled = SpeechRouteAvailability.evaluate(route("e","v"), emptyMap())
        assertFalse(disabled.playable)
        assertTrue(disabled.isUserSuppressed)
        assertEquals(RouteAvailabilityStatus.PLUGIN_SPEAKER_DISABLED, disabled.status)
        store.setPluginSpeakerStatus("e", "v", PluginSpeakerStatus.REMOVED)
        assertEquals(PluginSpeakerStatus.REMOVED, store.pluginSpeakerPlaybackSuppression("e","v",explicitSample=true))
        val removed = SpeechRouteAvailability.evaluate(route("e","v"), emptyMap())
        assertTrue(removed.isUserSuppressed)
        assertFalse(removed.playable)
        assertEquals(RouteAvailabilityStatus.PLUGIN_SPEAKER_REMOVED, removed.status)
        assertEquals("v", route("e","v").toneID)
    }

    @Test
    fun storedSuppressedRouteSurvivesDescriptorDisappearanceWithoutTreatingUnknownAsValid() {
        val group = SpeechVoiceEngineGroup(
            key = "plugin:e", title = "引擎", subtitle = "", engineType = SpeechRoute.ENGINE_PLUGIN,
            engineValue = "e", options = listOf(SpeechVoiceOption(
                key = "plugin:e:other", engineType = SpeechRoute.ENGINE_PLUGIN, engineValue = "e",
                engineName = "引擎", speakerName = "其他音色", toneID = "other", explicitSpeaker = true
            ))
        )
        val saved = route("e","missing")
        store.setPluginSpeakerStatus("e","missing",PluginSpeakerStatus.DISABLED)
        assertTrue(SpeechRouteSanitizer.isStructurallyValidPluginRoute(saved) { listOf(group) })
        assertFalse(SpeechRouteSanitizer.isStructurallyValidPluginRoute(route("e","unknown")) { listOf(group) })
        store.setPluginSpeakerStatus("e","missing",PluginSpeakerStatus.REMOVED)
        assertTrue(SpeechRouteSanitizer.isStructurallyValidPluginRoute(saved) { listOf(group) })
        assertEquals("missing",saved.toneID)
    }

    @Test
    fun policyCommitGateSerializesRemovalAndSubsequentAdmissionDecision() {
        val committed = CountDownLatch(1)
        val ready = CountDownLatch(1)
        val decision = AtomicReference<PluginSpeakerStatus?>()
        lateinit var competitor: Thread
        TtsPluginManager.withSpeakerPolicyCommit {
            competitor = Thread {
                ready.countDown()
                TtsPluginManager.withSpeakerPolicyCommit {
                    decision.set(store.pluginSpeakerPlaybackSuppression("e","v"))
                    committed.countDown()
                }
            }
            competitor.start()
            assertTrue(ready.await(2, TimeUnit.SECONDS))
            store.setPluginSpeakerStatus("e","v",PluginSpeakerStatus.REMOVED)
            // Competitor cannot complete its admission check while removal commits.
            assertEquals(1L, committed.count)
        }
        try {
            assertTrue(committed.await(2, TimeUnit.SECONDS))
            assertEquals(PluginSpeakerStatus.REMOVED, decision.get())
        } finally { competitor.join(2000) }
    }

    @Test
    fun removalReferencesAreExactOtherSpeakerAndHistoryNotBlockersUnresolvedDefaultBlocks() {
        val target = route("instance-a", "voice")
        val differentVoice = route("INSTANCE-A", "VOICE")
        val sibling = route("instance-b", "voice")
        val unresolved = route("instance-a", "")
        val groups = sequenceOf(
            PluginEngineReferencePolicy.GroupMember("plugin", "instance-a", false, "other"),
            PluginEngineReferencePolicy.GroupMember("plugin", "instance-a", true, "voice")
        )
        val noRefs = PluginEngineReferencePolicy.inspect("instance-a", sequenceOf(differentVoice,sibling),
            emptySequence(), groups, sibling, differentVoice, differentVoice, speakerCode = "voice")
        assertFalse(noRefs.hasReferences)
        val refs = PluginEngineReferencePolicy.inspect("instance-a", sequenceOf(target, differentVoice),
            sequenceOf(unresolved), sequenceOf(PluginEngineReferencePolicy.GroupMember("plugin", "instance-a", false, "voice")),
            target, unresolved, target, speakerCode = "voice")
        assertEquals(1, refs.characters)
        assertEquals(1, refs.books)
        assertEquals(1, refs.groupMembers)
        assertTrue(refs.globalDefault && refs.currentBook && refs.activePlayback)
        assertTrue(refs.hasReferences)
        assertEquals("voice", target.toneID)
    }
}
