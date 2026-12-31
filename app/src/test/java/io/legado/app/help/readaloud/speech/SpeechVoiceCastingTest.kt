package io.legado.app.help.readaloud.speech

import android.app.Application
import io.legado.app.data.entities.BookCharacter
import io.legado.app.data.entities.HttpTTS
import io.legado.app.data.entities.ReadAloudSpeakerGroup
import io.legado.app.data.entities.TtsVoicePackEngine
import io.legado.app.data.entities.TtsVoicePackSpeaker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class SpeechVoiceCastingTest {

    @Test
    fun ageOnlyMatchCannotOverrideGenderOrUseADisabledGroup() {
        val character = character("female", "青年")
        val configured = listOf(
            group("青年男声", "male", "wrong-gender"),
            group("女声", "female", "disabled", enabled = false),
            group("旁白", "neutral", "neutral")
        )
        assertFalse(SpeechVoiceAssigner.selectRoute(character, configured).isConfigured)
        assertFalse(SpeechVoiceAssigner.selectRoute(character, emptyList()).isConfigured)
    }

    @Test
    fun legacyGenderUsesGroupNameNotEngineOrVoiceDisplayName() {
        val male = group("男声", "auto", "male-tone", speakerName = "男女双声 Edge")
        val female = group("女声", "auto", "female-tone", speakerName = "男女双声 Edge")
        assertEquals("male-tone", SpeechVoiceAssigner.selectRoute(character("male"), listOf(male, female)).toneID)
        assertEquals("female-tone", SpeechVoiceAssigner.selectRoute(character("female"), listOf(male, female)).toneID)
        assertFalse(SpeechVoiceAssigner.selectRoute(character("male"), listOf(group("男女混合", "auto", "mixed"))).isConfigured)
        assertEquals(null, SpeakerCastingGender.effective("auto", "青少年"))
    }

    @Test
    fun explicitGenderWinsOverGroupLabelAndOnlyThenAgeRanksEligibleGroups() {
        val genericFemale = group("备用声音", "female", "generic")
        val adultFemale = group("青年读法", "female", "matched")
        val adultMale = group("青年男声", "male", "wrong")
        assertEquals(
            "matched",
            SpeechVoiceAssigner.selectRoute(character("female", "青年"), listOf(genericFemale, adultMale, adultFemale)).toneID
        )
        assertEquals("generic", SpeechVoiceAssigner.selectRoute(character("female", "少女"), listOf(genericFemale)).toneID)
    }

    @Test
    fun unknownUsesOnlyNeutralAndDoesNotGuessFromNarrative() {
        val role = character("").copy(biography = "她和母亲一起读书")
        val female = group("女声", "female", "female-tone")
        val neutral = group("独立组", "neutral", "neutral-tone")
        assertFalse(SpeechVoiceAssigner.selectRoute(role, listOf(female)).isConfigured)
        assertEquals("neutral-tone", SpeechVoiceAssigner.selectRoute(role, listOf(female, neutral)).toneID)
        assertFalse(SpeechVoiceAssigner.selectRoute(character("female"), listOf(neutral)).isConfigured)
    }

    @Test
    fun sortingAndPickingIgnoreDisplayNameChanges() {
        val initial = listOf(group("男声", "male", "one"), group("男声", "male", "two"))
        val renamed = initial.reversed().map {
            it.copy(group = it.group.copy(name = "改名"), routes = it.routes.map { route -> route.copy(speakerName = "已改名") })
        }
        val character = character("male")
        assertEquals(
            SpeechVoiceAssigner.selectRoute(character, initial).toneID,
            SpeechVoiceAssigner.selectRoute(character, renamed).toneID
        )
    }

    @Test
    fun assignableCatalogExcludesDisabledPluginsAndArchivedHttpSources() {
        TtsEngineMetadataStore.resetForTest(TtsEngineMetadataStore.InMemoryStorage())
        val activeHttp = HttpTTS(id = 11L, name = "活跃源", url = "https://active.invalid")
        val archivedHttp = HttpTTS(id = 12L, name = "归档源", url = "https://archived.invalid")
        TtsEngineMetadataStore.archiveHttpSources(listOf(archivedHttp), explicitReason = "失效") {
            if (it == archivedHttp.id) archivedHttp else activeHttp
        }.getOrThrow()

        val httpSelectable = SpeechVoiceCatalogRepository.httpGroups(listOf(activeHttp, archivedHttp), includeArchived = false)
        assertEquals(listOf("http:11"), httpSelectable.map { it.key })
        assertEquals(2, SpeechVoiceCatalogRepository.httpGroups(listOf(activeHttp, archivedHttp), includeArchived = true).size)

        val enabledEngine = TtsVoicePackEngine(engineCode = "edge-ok", name = "Edge OK")
        val disabledEngine = TtsVoicePackEngine(engineCode = "edge-off", name = "Edge OFF")
        val speakers = listOf(
            TtsVoicePackSpeaker(id = "edge-ok:sp1", engineCode = "edge-ok", code = "sp1", name = "甲"),
            TtsVoicePackSpeaker(id = "edge-off:sp2", engineCode = "edge-off", code = "sp2", name = "乙")
        )
        val pluginSelectable = SpeechVoiceCatalogRepository.pluginGroups(
            dynamicView = { null },
            engines = listOf(enabledEngine, disabledEngine),
            speakers = speakers,
            providers = emptyList(),
            includeDisabled = false,
            disabledCheck = { it.equals("edge-off", ignoreCase = true) }
        )
        assertEquals(listOf("plugin:edge-ok"), pluginSelectable.map { it.key })
        val pluginAll = SpeechVoiceCatalogRepository.pluginGroups(
            dynamicView = { null },
            engines = listOf(enabledEngine, disabledEngine),
            speakers = speakers,
            providers = emptyList(),
            includeDisabled = true,
            disabledCheck = { it.equals("edge-off", ignoreCase = true) }
        )
        assertEquals(2, pluginAll.size)
        assertTrue(pluginAll.first { it.engineValue == "edge-off" }.warning.contains("停用"))
    }

    private fun character(gender: String, age: String = "") =
        BookCharacter(id = 4L, bookUrl = "test-book", name = "角色", gender = gender, attributes = "年龄：$age")

    private fun group(
        name: String,
        gender: String,
        toneID: String,
        enabled: Boolean = true,
        speakerName: String = toneID
    ) = ManagedSpeechVoiceGroup(
        group = ReadAloudSpeakerGroup(name = name, enabled = enabled, castingGender = gender),
        items = emptyList(),
        routes = listOf(
            SpeechRoute(engineType = SpeechRoute.ENGINE_HTTP, engineValue = "42", toneID = toneID, speakerName = speakerName)
        )
    )
}
