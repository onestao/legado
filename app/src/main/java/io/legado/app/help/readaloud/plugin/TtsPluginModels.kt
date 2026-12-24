package io.legado.app.help.readaloud.plugin

enum class TtsPluginStatus {
    DISABLED,
    LOADED,
    CERT_MISMATCH,
    API_INCOMPATIBLE,
    LOAD_ERROR
}

data class InstalledTtsPluginInfo(
    val packageName: String,
    val displayName: String,
    val description: String,
    val versionName: String,
    val versionCode: Long,
    val apiVersion: Int,
    val factoryClass: String,
    val certSha256: String,
    val enabled: Boolean,
    val pinnedCertSha256: String,
    val status: TtsPluginStatus,
    val errorMessage: String = "",
    val loadedEngineCodes: List<String> = emptyList(),
    val configActivityClass: String = ""
)

data class ImportPackSummary(
    val importerName: String,
    val engineCount: Int,
    val speakerCount: Int,
    val engineNames: List<String>,
    val packWarnings: List<String> = emptyList()
)
