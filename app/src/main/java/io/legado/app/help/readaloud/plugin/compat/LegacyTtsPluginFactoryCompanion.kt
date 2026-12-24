@file:JvmName("TtsPluginFactory\$-CC")
@file:Suppress("UNUSED_PARAMETER", "FunctionName")
package io.legado.tts.plugin.api

// Host-only ABI bridge for API-21 D8 plugins. The binary name and descriptors
// are part of previously compiled plugin bytecode; never publish in the SDK AAR.
// Default-body helpers deliberately bypass virtual dispatch: older plugin
// implementations call these helpers from their forwarding methods.
fun `$default$getApiVersion`(receiver: TtsPluginFactory): Int = TtsPluginContract.API_VERSION
fun `$default$createPackImporters`(receiver: TtsPluginFactory, host: TtsPluginHost): List<TtsVoicePackImporter> = emptyList()
fun `access$getApiVersion$jd`(receiver: TtsPluginFactory): Int = `$default$getApiVersion`(receiver)
fun `access$createPackImporters$jd`(receiver: TtsPluginFactory, host: TtsPluginHost): List<TtsVoicePackImporter> = `$default$createPackImporters`(receiver, host)
