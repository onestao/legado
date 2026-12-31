package io.legado.app.help.readaloud.plugin.file

import java.security.MessageDigest

/**
 * Origin channel for a file-based TTS plugin.
 * Combined with `pluginId`, `engineLocalId`, and `speakerLocalId` to guarantee stable identities.
 */
enum class FilePluginSource(val code: String) {
    LOCAL("local"),
    IMPORTED("imported"),
    DEV("dev"),
    SAMPLE("sample");

    companion object {
        fun fromCode(code: String): FilePluginSource? =
            entries.firstOrNull { it.code == code }
    }
}

/**
 * Stable identity for a file plugin (`file:<source>:<pluginId>`).
 * Never uses filename, display name, version, or content hash as identity.
 */
data class FilePluginId(
    val source: FilePluginSource,
    val pluginId: String
) {
    init {
        FileTtsIdentity.validatePluginId(pluginId)
    }

    val canonicalKey: String = "file:${source.code}:$pluginId"

    override fun toString(): String = canonicalKey
}

/**
 * Stable identity for a single engine inside a file plugin (`file:<source>:<pluginId>/<localId>`).
 */
data class FileEngineId(
    val plugin: FilePluginId,
    val localId: String
) {
    init {
        FileTtsIdentity.validateEngineLocalId(localId)
    }

    val canonicalEngineCode: String = "${plugin.canonicalKey}/$localId"

    override fun toString(): String = canonicalEngineCode
}

/**
 * Stable identity for a static speaker (`file:<source>:<pluginId>/<localId>#<speakerId>`).
 */
data class FileSpeakerId(
    val engine: FileEngineId,
    val speakerLocalId: String
) {
    init {
        FileTtsIdentity.validateSpeakerId(speakerLocalId)
    }

    val canonicalSpeakerCode: String = "${engine.canonicalEngineCode}#$speakerLocalId"

    override fun toString(): String = canonicalSpeakerCode
}

object FileTtsIdentity {
    private val PLUGIN_ID_REGEX = Regex("^[a-z][a-z0-9._-]{2,95}$")
    private val ENGINE_LOCAL_ID_REGEX = Regex("^[a-z0-9][a-z0-9._-]{0,63}$")
    private val SPEAKER_ID_REGEX = Regex("^[a-zA-Z0-9._-]{1,128}$")

    private val RESERVED_PACKAGE_PREFIXES = listOf(
        "io.legado.plugin.",
        "io.legado.app"
    )

    fun validatePluginId(pluginId: String): String {
        if (!PLUGIN_ID_REGEX.matches(pluginId)) {
            throw FileTtsPluginException(
                "无效的 pluginId '$pluginId'：仅允许小写字母开头及 [a-z0-9._-]，长度 3..96"
            )
        }
        if (pluginId.contains("..") || pluginId.endsWith('.')) {
            throw FileTtsPluginException("pluginId '$pluginId' 不允许包含 '..' 或以 '.' 结尾")
        }
        if (RESERVED_PACKAGE_PREFIXES.any { pluginId.startsWith(it) }) {
            throw FileTtsPluginException(
                "pluginId '$pluginId' 不得伪造 Android 宿主或伴生 APK 包名前缀"
            )
        }
        return pluginId
    }

    fun validateEngineLocalId(localId: String): String {
        if (!ENGINE_LOCAL_ID_REGEX.matches(localId)) {
            throw FileTtsPluginException(
                "无效的 engine.id '$localId'：仅允许 [a-z0-9._-] 且首字符为字母或数字，长度 1..64"
            )
        }
        if (localId.contains("..") || localId.endsWith('.')) {
            throw FileTtsPluginException("engine.id '$localId' 不允许包含 '..' 或以 '.' 结尾")
        }
        return localId
    }

    fun validateSpeakerId(speakerId: String): String {
        if (!SPEAKER_ID_REGEX.matches(speakerId)) {
            throw FileTtsPluginException(
                "无效的 speaker.id '$speakerId'：仅允许 [a-zA-Z0-9._-]，长度 1..128"
            )
        }
        if (speakerId.contains("..") || speakerId.endsWith('.')) {
            throw FileTtsPluginException("speaker.id '$speakerId' 不允许包含 '..' 或以 '.' 结尾")
        }
        return speakerId
    }

    fun parseEngineCode(raw: String): FileEngineId? {
        if (!raw.startsWith("file:")) return null
        val rest = raw.removePrefix("file:")
        val colon = rest.indexOf(':')
        val slash = rest.indexOf('/')
        if (colon <= 0 || slash <= colon + 1 || slash >= rest.lastIndex) return null
        if (rest.indexOf('#') >= 0) return null
        val source = FilePluginSource.fromCode(rest.substring(0, colon)) ?: return null
        val pluginId = rest.substring(colon + 1, slash)
        val engineLocalId = rest.substring(slash + 1)
        return runCatching {
            FileEngineId(FilePluginId(source, pluginId), engineLocalId)
        }.getOrNull()
    }

    fun parseSpeakerCode(raw: String): FileSpeakerId? {
        val hash = raw.indexOf('#')
        if (hash <= 0 || hash >= raw.lastIndex) return null
        val enginePart = raw.substring(0, hash)
        val speakerPart = raw.substring(hash + 1)
        val engineId = parseEngineCode(enginePart) ?: return null
        return runCatching {
            FileSpeakerId(engineId, speakerPart)
        }.getOrNull()
    }

    fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val sb = StringBuilder(digest.size * 2)
        for (b in digest) {
            val v = b.toInt() and 0xFF
            sb.append(HEX_CHARS[v ushr 4])
            sb.append(HEX_CHARS[v and 0x0F])
        }
        return sb.toString()
    }

    private const val HEX_CHARS = "0123456789abcdef"
}
