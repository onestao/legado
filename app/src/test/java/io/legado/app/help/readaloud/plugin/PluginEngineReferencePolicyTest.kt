package io.legado.app.help.readaloud.plugin

import io.legado.app.help.readaloud.speech.SpeechRoute
import org.junit.Assert.*
import org.junit.Test

class PluginEngineReferencePolicyTest {
    private fun plugin(id: String, name: String = "同名") =
        SpeechRoute(engineType = SpeechRoute.ENGINE_PLUGIN, engineValue = id, speakerName = name)

    @Test
    fun matchesThePluginIdAcrossBooksWithoutMatchingSameNamesOrOtherTypes() {
        val firstBookRoutes = listOf(plugin("VOICE-1"), plugin("VOICE-2"))
        val secondBookRoutes = listOf(plugin("voice-1"), SpeechRoute(engineType = "http", engineValue = "voice-1"))
        val refs = PluginEngineReferencePolicy.inspect(
            "voice-1", (firstBookRoutes + secondBookRoutes).asSequence(), sequenceOf(plugin("voice-2")),
            sequenceOf(PluginEngineReferencePolicy.GroupMember("plugin", "voice-1", history = false),
                PluginEngineReferencePolicy.GroupMember("plugin", "voice-1", history = true)),
            plugin("voice-1"), plugin("voice-2"), plugin("voice-1")
        )
        assertEquals(2, refs.characters)
        assertEquals(0, refs.books)
        assertEquals(1, refs.groupMembers)
        assertTrue(refs.globalDefault)
        assertFalse(refs.currentBook)
        assertTrue(refs.activePlayback)
    }

    @Test
    fun existingBindingsBlockMutationEvenWhenAnEngineCannotCurrentlyPlay() {
        val saved = listOf(plugin("old-pack").copy(toneID = "previous-tone"))
        var mutations = 0
        val error = try {
            PluginEngineReferencePolicy.deleteIfUnreferenced({
                PluginEngineReferencePolicy.inspect("old-pack", saved.asSequence(), emptySequence(),
                    emptySequence(), SpeechRoute(), SpeechRoute(), null)
            }) { mutations++ }
            fail("Referenced resource was allowed to change")
            null
        } catch (e: PluginEngineInUseException) { e }
        assertEquals(0, mutations)
        assertEquals(1, error?.references?.characters)
        assertEquals("previous-tone", saved.single().toneID)
    }

    @Test
    fun unreferencedDeletionActionRunsOnceWithoutRewritingHistoricalEntries() {
        val history = listOf(PluginEngineReferencePolicy.GroupMember("plugin", "old-pack", history = true))
        var mutations = 0
        val transaction = {
            PluginEngineReferencePolicy.deleteIfUnreferenced({
                PluginEngineReferencePolicy.inspect("old-pack", emptySequence(), emptySequence(),
                    history.asSequence(), SpeechRoute(), SpeechRoute(), null)
            }) { ++mutations }
        }
        assertEquals(0, mutations) // cancel leaves callback uninvoked
        assertEquals(1, transaction())
        assertEquals(1, history.size)
    }
}
