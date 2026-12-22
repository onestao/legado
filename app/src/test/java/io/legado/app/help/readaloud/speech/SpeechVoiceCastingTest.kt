package io.legado.app.help.readaloud.speech

import io.legado.app.data.entities.BookCharacter
import io.legado.app.data.entities.ReadAloudSpeakerGroup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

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
