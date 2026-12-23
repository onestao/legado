package io.legado.app.help.readaloud.speech

import android.app.Application
import io.legado.app.ui.book.read.config.validateAndDeduplicateSpeakerSelection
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
class SpeakerPickerAndFoldStateTest {

    private lateinit var storage: TtsEngineMetadataStore.InMemoryStorage

    @Before
    fun setUp() {
        storage = TtsEngineMetadataStore.InMemoryStorage()
        TtsEngineMetadataStore.resetForTest(storage)
    }

    @Test
    fun sameSpeakerNameAcrossDifferentEnginesAreNotMergedAndDefaultVoiceIsSelectable() {
        val e1Voice = SpeechVoiceOption(
            key = "http:1:v1",
            engineType = SpeechRoute.ENGINE_HTTP,
            engineValue = "1",
            engineName = "引擎一",
            speakerName = "小美",
            toneID = "xiaomei",
            explicitSpeaker = true
        )
        val e2Voice = SpeechVoiceOption(
            key = "http:2:v1",
            engineType = SpeechRoute.ENGINE_HTTP,
            engineValue = "2",
            engineName = "引擎二",
            speakerName = "小美",
            toneID = "xiaomei",
            explicitSpeaker = true
        )
        val defaultVoice = SpeechVoiceOption(
            key = "http:3:default",
            engineType = SpeechRoute.ENGINE_HTTP,
            engineValue = "3",
            engineName = "普通源",
            speakerName = "普通源",
            toneID = "",
            explicitSpeaker = false
        )
        val available = listOf(e1Voice, e2Voice, defaultVoice)
            .map(SpeechVoiceGroupRepository::optionKey)
            .toSet()

        val result = validateAndDeduplicateSpeakerSelection(
            selectedOptions = listOf(e1Voice, e2Voice, e1Voice, defaultVoice),
            availableKeys = available
        ).getOrThrow()
        assertEquals(3, result.size)
    }

    @Test
    fun speakerCommitFailsAtomicallyIfAnySelectedEngineBecameUnavailable() {
        val ok = SpeechVoiceOption("a", SpeechRoute.ENGINE_HTTP, "1", "E1", "A", "t1", explicitSpeaker = true)
        val disabled = SpeechVoiceOption("b", SpeechRoute.ENGINE_PLUGIN, "p1", "P1", "B", "t2", explicitSpeaker = true)
        val available = setOf(SpeechVoiceGroupRepository.optionKey(ok))

        val result = validateAndDeduplicateSpeakerSelection(listOf(ok, disabled), available)
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("未添加"))
    }

    @Test
    fun foldStateDefaultsToCollapsedPersistsByIdAndCleansOnDelete() {
        assertTrue(TtsEngineMetadataStore.expandedSpeakerGroupIds().isEmpty())
        assertFalse(TtsEngineMetadataStore.isSpeakerGroupExpanded(10L))

        TtsEngineMetadataStore.setSpeakerGroupExpanded(10L, true)
        TtsEngineMetadataStore.setSpeakerGroupExpanded(12L, true)
        assertEquals(setOf(10L, 12L), TtsEngineMetadataStore.expandedSpeakerGroupIds())

        // Reload simulates rotation / app restart / group rename (keyed by group.id).
        TtsEngineMetadataStore.useStorageForTest(storage)
        assertTrue(TtsEngineMetadataStore.isSpeakerGroupExpanded(10L))
        assertTrue(TtsEngineMetadataStore.isSpeakerGroupExpanded(12L))
        assertFalse(TtsEngineMetadataStore.isSpeakerGroupExpanded(11L))

        // Delete cleans only that group's state.
        TtsEngineMetadataStore.onSpeakerGroupDeleted(10L)
        assertEquals(setOf(12L), TtsEngineMetadataStore.expandedSpeakerGroupIds())

        // Expand all / collapse all.
        val allIds = (1L..20L).toList()
        TtsEngineMetadataStore.setAllSpeakerGroupsExpanded(allIds, true)
        assertEquals(20, TtsEngineMetadataStore.expandedSpeakerGroupIds().size)
        TtsEngineMetadataStore.setAllSpeakerGroupsExpanded(allIds, false)
        assertTrue(TtsEngineMetadataStore.expandedSpeakerGroupIds().isEmpty())
    }
}
