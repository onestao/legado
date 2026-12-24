@file:JvmName("TtsPluginHost\$-CC")
@file:Suppress("UNUSED_PARAMETER", "FunctionName")
package io.legado.tts.plugin.api

// Host-only ABI bridge for API-21 D8 plugins. The binary name and descriptors
// are part of previously compiled plugin bytecode; never publish in the SDK AAR.
// Default-body helpers deliberately bypass virtual dispatch: older plugin
// implementations call these helpers from their forwarding methods.
import java.io.File

fun `$default$getApiMinorVersion`(receiver: TtsPluginHost): Int = TtsPluginContract.API_MINOR_VERSION
fun `$default$getCapabilities`(receiver: TtsPluginHost): Set<String> = emptySet()
fun `$default$getPackDir`(receiver: TtsPluginHost, engineCode: String): File? = null
fun `access$getApiMinorVersion$jd`(receiver: TtsPluginHost): Int = `$default$getApiMinorVersion`(receiver)
fun `access$getCapabilities$jd`(receiver: TtsPluginHost): Set<String> = `$default$getCapabilities`(receiver)
fun `access$getPackDir$jd`(receiver: TtsPluginHost, engineCode: String): File? = `$default$getPackDir`(receiver, engineCode)
fun `log$default`(receiver: TtsPluginHost, level: Int, tag: String, message: String, throwable: Throwable?, mask: Int, marker: Any?) {
    legacyDefaultMarker(marker, "log")
    receiver.log(level, tag, message, if (mask and 8 != 0) null else throwable)
}
