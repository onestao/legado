package io.legado.app.help.readaloud.plugin

import io.legado.app.data.entities.TtsVoicePackEngine
import java.io.File

/** Exact local resource identity shared by availability and every synthesis transport. */
internal object PluginRouteResources {
    fun failure(
        requestedCode: String,
        canonicalCode: String,
        engine: TtsVoicePackEngine?,
        packDir: File?,
        providerOffline: Boolean,
        validatePack: (File) -> Boolean
    ): String? {
        if (requestedCode.isBlank() ||
            (engine == null && !requestedCode.equals(canonicalCode, ignoreCase = true)) ||
            (engine != null && !engine.engineCode.equals(requestedCode, ignoreCase = true))) {
            return "本机缺少该插件实例或语音包配置：$requestedCode（请恢复原引擎 ID 或手动重新选择）"
        }
        val requiresPack = engine?.isOffline == true || providerOffline
        if (packDir == null) return if (requiresPack) "离线语音包缺失：$requestedCode" else null
        if (!packDir.isDirectory || !runCatching { validatePack(packDir) }.getOrDefault(false)) {
            return "语音包缺失或校验未通过：$requestedCode"
        }
        return null
    }
}
