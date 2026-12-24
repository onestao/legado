package io.legado.app.ui.book.read.config

import io.legado.app.data.entities.TtsVoicePackEngine
import org.junit.Assert.assertEquals
import org.junit.Test

class AudioExtensionKindTest {
    @Test fun configurationPathAloneDoesNotMakeAVoicePack() {
        val engine = TtsVoicePackEngine("engine", engineType="plugin", packPath="/configuration", sourcePluginId="plugin.owner")
        assertEquals(AudioExtensionKind.ENGINE_CONFIG, audioExtensionKind(engine, setOf("import.id")))
        assertEquals(AudioExtensionKind.INSTANCE, audioExtensionKind(engine.copy(engineType="plugin_instance"), setOf("import.id")))
        assertEquals(AudioExtensionKind.IMPORTED_PACK, audioExtensionKind(engine.copy(sourcePluginId="import.id"), setOf("import.id")))
        assertEquals(AudioExtensionKind.IMPORTED_PACK, audioExtensionKind(engine.copy(sourcePluginId="builtin.multitts", packPath=""), emptySet()))
    }
}
