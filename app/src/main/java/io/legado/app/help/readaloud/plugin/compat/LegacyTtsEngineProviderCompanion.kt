@file:JvmName("TtsEngineProvider\$-CC")
@file:Suppress("UNUSED_PARAMETER", "FunctionName")
package io.legado.tts.plugin.api

// Host-only ABI bridge for API-21 D8 plugins. The binary name and descriptors
// are part of previously compiled plugin bytecode; never publish in the SDK AAR.
// Default-body helpers deliberately bypass virtual dispatch: older plugin
// implementations call these helpers from their forwarding methods.
import java.io.File

fun `$default$supportsEngine`(receiver: TtsEngineProvider, engineCode: String): Boolean = receiver.descriptor.engineCode.equals(engineCode, ignoreCase = true)
fun `$default$builtInSpeakers`(receiver: TtsEngineProvider): List<TtsSpeakerDescriptor> = emptyList()
fun `$default$validatePack`(receiver: TtsEngineProvider, packDir: File): Boolean = true
fun `$default$cancel`(receiver: TtsEngineProvider, requestId: String) = Unit
fun `$default$release`(receiver: TtsEngineProvider) = Unit
fun `access$supportsEngine$jd`(receiver: TtsEngineProvider, engineCode: String): Boolean = `$default$supportsEngine`(receiver, engineCode)
fun `access$builtInSpeakers$jd`(receiver: TtsEngineProvider): List<TtsSpeakerDescriptor> = `$default$builtInSpeakers`(receiver)
fun `access$validatePack$jd`(receiver: TtsEngineProvider, packDir: File): Boolean = `$default$validatePack`(receiver, packDir)
fun `access$cancel$jd`(receiver: TtsEngineProvider, requestId: String) = `$default$cancel`(receiver, requestId)
fun `access$release$jd`(receiver: TtsEngineProvider) = `$default$release`(receiver)
