package io.legado.app.help.readaloud.plugin.file

import io.legado.tts.plugin.api.TtsConfigInputType
import io.legado.tts.plugin.api.TtsConfigOption
import io.legado.tts.plugin.api.TtsEngineMode
import io.legado.tts.plugin.api.TtsVoiceStyle
import okhttp3.HttpUrl
import java.net.URI
import java.util.Collections
import java.util.Locale

internal fun <T> freezeList(src: Collection<T>): List<T> =
    Collections.unmodifiableList(ArrayList(src))

internal fun <K, V> freezeMap(src: Map<K, V>): Map<K, V> =
    Collections.unmodifiableMap(LinkedHashMap(src))

internal fun <T> freezeSet(src: Collection<T>): Set<T> =
    Collections.unmodifiableSet(LinkedHashSet(src))

enum class PackageContainerKind {
    SINGLE_JSON,
    LTP_ARCHIVE
}

enum class FileTtsHttpMethod {
    GET,
    POST
}

/**
 * Canonical network origin identity compared strictly as `(scheme, canonicalHost, effectivePort)`.
 * Never compare hand-concatenated host/port strings.
 */
data class FileTtsOrigin(
    val scheme: String,
    val canonicalHost: String,
    val effectivePort: Int
) {
    init {
        require(scheme == "https") { "Only https scheme is supported" }
        require(canonicalHost.isNotBlank()) { "canonicalHost must not be blank" }
        require(effectivePort in 1..65535) { "effectivePort out of range: $effectivePort" }
    }

    /** RFC-compliant ASCII URI (brackets IPv6 literals and omits default port 443). */
    val displayUri: String
        get() = URI(
            scheme,
            null,
            canonicalHost,
            if (effectivePort == 443) -1 else effectivePort,
            null,
            null,
            null
        ).toASCIIString()

    override fun toString(): String = displayUri

    companion object {
        fun fromHttpUrl(url: HttpUrl): FileTtsOrigin = FileTtsOrigin(
            scheme = url.scheme.lowercase(Locale.ROOT),
            canonicalHost = url.host.lowercase(Locale.ROOT),
            effectivePort = url.port
        )
    }
}

data class FileTtsAllowedTarget(
    val scheme: String,
    val host: String,
    val port: Int,
    val origin: String
) {
    val targetOrigin: FileTtsOrigin
        get() = FileTtsOrigin(scheme.lowercase(Locale.ROOT), host.lowercase(Locale.ROOT), port)
}

class FileTtsConfigFieldSpec(
    val key: String,
    val label: String,
    val type: TtsConfigInputType,
    val hint: String = "",
    val description: String = "",
    val defaultValue: String = "",
    val required: Boolean = false,
    options: List<TtsConfigOption> = emptyList()
) {
    val options: List<TtsConfigOption> = freezeList(options)

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is FileTtsConfigFieldSpec) return false
        return key == other.key &&
            label == other.label &&
            type == other.type &&
            hint == other.hint &&
            description == other.description &&
            defaultValue == other.defaultValue &&
            required == other.required &&
            options == other.options
    }

    override fun hashCode(): Int {
        var result = key.hashCode()
        result = 31 * result + label.hashCode()
        result = 31 * result + type.hashCode()
        result = 31 * result + hint.hashCode()
        result = 31 * result + description.hashCode()
        result = 31 * result + defaultValue.hashCode()
        result = 31 * result + required.hashCode()
        result = 31 * result + options.hashCode()
        return result
    }

    override fun toString(): String =
        "FileTtsConfigFieldSpec(key=$key, label=$label, type=$type, required=$required)"
}

class FileTtsSpeakerSpec(
    val id: String,
    val name: String,
    val param: String = "",
    val groupName: String = "",
    val gender: Int = 0,
    val locale: String = "zh-CN",
    val sampleRate: Int = 24_000,
    val defaultSpeed: Float = 1.0f,
    val defaultPitch: Float = 1.0f,
    val defaultVolume: Float = 1.0f,
    val description: String = "",
    tags: List<String> = emptyList(),
    styles: List<TtsVoiceStyle> = emptyList()
) {
    val tags: List<String> = freezeList(tags)
    val styles: List<TtsVoiceStyle> = freezeList(styles)

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is FileTtsSpeakerSpec) return false
        return id == other.id &&
            name == other.name &&
            param == other.param &&
            groupName == other.groupName &&
            gender == other.gender &&
            locale == other.locale &&
            sampleRate == other.sampleRate &&
            defaultSpeed == other.defaultSpeed &&
            defaultPitch == other.defaultPitch &&
            defaultVolume == other.defaultVolume &&
            description == other.description &&
            tags == other.tags &&
            styles == other.styles
    }

    override fun hashCode(): Int {
        var result = id.hashCode()
        result = 31 * result + name.hashCode()
        result = 31 * result + param.hashCode()
        result = 31 * result + groupName.hashCode()
        result = 31 * result + gender
        result = 31 * result + locale.hashCode()
        result = 31 * result + sampleRate
        result = 31 * result + defaultSpeed.hashCode()
        result = 31 * result + defaultPitch.hashCode()
        result = 31 * result + defaultVolume.hashCode()
        result = 31 * result + description.hashCode()
        result = 31 * result + tags.hashCode()
        result = 31 * result + styles.hashCode()
        return result
    }

    override fun toString(): String =
        "FileTtsSpeakerSpec(id=$id, name=$name, locale=$locale, sampleRate=$sampleRate)"
}

sealed class TemplateVarRef {
    data object RequestText : TemplateVarRef()
    data object RequestSpeed : TemplateVarRef()
    data object RequestPitch : TemplateVarRef()
    data object RequestVolume : TemplateVarRef()
    data object RequestLocale : TemplateVarRef()
    data object RequestEmotion : TemplateVarRef()
    data object SpeakerId : TemplateVarRef()
    data object SpeakerParam : TemplateVarRef()
    data object SpeakerName : TemplateVarRef()
    data object SpeakerLocale : TemplateVarRef()
    data class Config(val key: String, val fieldType: TtsConfigInputType) : TemplateVarRef()
}

sealed class TemplateSegment {
    data class Literal(val text: String) : TemplateSegment()
    data class Variable(val ref: TemplateVarRef) : TemplateSegment()
}

class CompiledTemplate(
    val raw: String,
    segments: List<TemplateSegment>
) {
    val segments: List<TemplateSegment> = freezeList(segments)

    /**
     * Returns the single variable reference when the entire template is exactly one `{{...}}` placeholder.
     */
    fun singleVariableOrNull(): TemplateVarRef? =
        if (segments.size == 1 && segments[0] is TemplateSegment.Variable) {
            (segments[0] as TemplateSegment.Variable).ref
        } else {
            null
        }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is CompiledTemplate) return false
        return raw == other.raw && segments == other.segments
    }

    override fun hashCode(): Int = 31 * raw.hashCode() + segments.hashCode()

    override fun toString(): String = "CompiledTemplate(raw=$raw)"
}

sealed class JsonTemplateNode {
    data object NullNode : JsonTemplateNode()
    data class BoolNode(val value: Boolean) : JsonTemplateNode()
    data class NumberNode(val raw: String) : JsonTemplateNode()
    data class StringNode(val template: CompiledTemplate) : JsonTemplateNode()

    class ArrayNode(items: List<JsonTemplateNode>) : JsonTemplateNode() {
        val items: List<JsonTemplateNode> = freezeList(items)

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is ArrayNode) return false
            return items == other.items
        }

        override fun hashCode(): Int = items.hashCode()
        override fun toString(): String = "ArrayNode(size=${items.size})"
    }

    class ObjectNode(entries: Map<String, JsonTemplateNode>) : JsonTemplateNode() {
        val entries: Map<String, JsonTemplateNode> = freezeMap(entries)

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is ObjectNode) return false
            return entries == other.entries
        }

        override fun hashCode(): Int = entries.hashCode()
        override fun toString(): String = "ObjectNode(keys=${entries.keys})"
    }
}

class FileTtsRequestSpec(
    val method: FileTtsHttpMethod,
    val url: String,
    val normalizedHost: String,
    val normalizedPort: Int,
    val connectTimeoutMs: Int,
    val readTimeoutMs: Int,
    headers: Map<String, CompiledTemplate>,
    query: Map<String, CompiledTemplate>,
    val jsonBody: JsonTemplateNode?
) {
    val headers: Map<String, CompiledTemplate> = freezeMap(headers)
    val query: Map<String, CompiledTemplate> = freezeMap(query)
    val targetOrigin: FileTtsOrigin = FileTtsOrigin(
        scheme = "https",
        canonicalHost = normalizedHost.lowercase(Locale.ROOT),
        effectivePort = normalizedPort
    )
    val normalizedOrigin: String = targetOrigin.displayUri

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is FileTtsRequestSpec) return false
        return method == other.method &&
            url == other.url &&
            normalizedHost == other.normalizedHost &&
            normalizedPort == other.normalizedPort &&
            connectTimeoutMs == other.connectTimeoutMs &&
            readTimeoutMs == other.readTimeoutMs &&
            headers == other.headers &&
            query == other.query &&
            jsonBody == other.jsonBody
    }

    override fun hashCode(): Int {
        var result = method.hashCode()
        result = 31 * result + url.hashCode()
        result = 31 * result + normalizedHost.hashCode()
        result = 31 * result + normalizedPort
        result = 31 * result + connectTimeoutMs
        result = 31 * result + readTimeoutMs
        result = 31 * result + headers.hashCode()
        result = 31 * result + query.hashCode()
        result = 31 * result + (jsonBody?.hashCode() ?: 0)
        return result
    }

    override fun toString(): String =
        "FileTtsRequestSpec(method=$method, origin=$normalizedOrigin, headerNames=${headers.keys}, queryKeys=${query.keys})"
}

data class FileTtsResponseSpec(
    val mimeType: String,
    val maxBytes: Int
)

data class FileTtsEngineSpec(
    val localId: String,
    val displayName: String,
    val mode: TtsEngineMode,
    val maxConcurrency: Int,
    val description: String
)

class FileTtsPluginManifest(
    val schemaVersion: String,
    val runtime: String,
    val pluginId: String,
    val name: String,
    val version: String,
    val description: String,
    capabilities: Set<String>,
    val engine: FileTtsEngineSpec,
    allowedTargets: List<FileTtsAllowedTarget>,
    configFields: List<FileTtsConfigFieldSpec>,
    speakers: List<FileTtsSpeakerSpec>,
    val request: FileTtsRequestSpec,
    val response: FileTtsResponseSpec
) {
    val capabilities: Set<String> = freezeSet(capabilities)
    val allowedTargets: List<FileTtsAllowedTarget> = freezeList(allowedTargets)
    val configFields: List<FileTtsConfigFieldSpec> = freezeList(configFields)
    val speakers: List<FileTtsSpeakerSpec> = freezeList(speakers)

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is FileTtsPluginManifest) return false
        return schemaVersion == other.schemaVersion &&
            runtime == other.runtime &&
            pluginId == other.pluginId &&
            name == other.name &&
            version == other.version &&
            description == other.description &&
            capabilities == other.capabilities &&
            engine == other.engine &&
            allowedTargets == other.allowedTargets &&
            configFields == other.configFields &&
            speakers == other.speakers &&
            request == other.request &&
            response == other.response
    }

    override fun hashCode(): Int {
        var result = schemaVersion.hashCode()
        result = 31 * result + runtime.hashCode()
        result = 31 * result + pluginId.hashCode()
        result = 31 * result + name.hashCode()
        result = 31 * result + version.hashCode()
        result = 31 * result + description.hashCode()
        result = 31 * result + capabilities.hashCode()
        result = 31 * result + engine.hashCode()
        result = 31 * result + allowedTargets.hashCode()
        result = 31 * result + configFields.hashCode()
        result = 31 * result + speakers.hashCode()
        result = 31 * result + request.hashCode()
        result = 31 * result + response.hashCode()
        return result
    }

    override fun toString(): String =
        "FileTtsPluginManifest(pluginId=$pluginId, version=$version, engine=${engine.localId}, origin=${request.normalizedOrigin})"
}

data class LoadedManifestPackage(
    val source: FilePluginSource,
    val containerKind: PackageContainerKind,
    val pluginId: FilePluginId,
    val engineId: FileEngineId,
    val manifest: FileTtsPluginManifest,
    val contentSha256: String
)

/**
 * Immutable security authorization grant pinned when a file TTS plugin is first registered.
 * Hot reloads must stay strictly within this grant; any expansion, target switch, or credential
 * contract change is rejected and requires explicit re-authorization (deferred to G3).
 */
class FileTtsSecurityGrant private constructor(
    allowedTargetOrigins: Set<FileTtsOrigin>,
    val target: FileTtsOrigin,
    secretKeys: Set<String>,
    secretHeaderBindings: Map<String, Set<String>>
) {
    val allowedTargetOrigins: Set<FileTtsOrigin> = freezeSet(allowedTargetOrigins)
    val allowedOrigins: Set<String> = freezeSet(this.allowedTargetOrigins.map { it.displayUri })
    val targetOrigin: String = target.displayUri
    val secretKeys: Set<String> = freezeSet(secretKeys)
    val secretHeaderBindings: Map<String, Set<String>> = freezeMap(
        secretHeaderBindings.mapValues { freezeSet(it.value) }
    )

    fun verifyReloadCompatible(next: FileTtsPluginManifest) {
        val nextAllowed = next.allowedTargets.mapTo(LinkedHashSet()) { it.targetOrigin }
        val expanded = nextAllowed - allowedTargetOrigins
        if (expanded.isNotEmpty()) {
            throw FileTtsPluginException(
                "热重载尝试扩大网络授权范围（${expanded.joinToString(", ") { it.displayUri }}），需重新授权，已保留旧版本"
            )
        }
        val nextTarget = next.request.targetOrigin
        if (nextTarget != target) {
            throw FileTtsPluginException(
                "热重载尝试切换请求目标 origin（${target.displayUri} -> ${nextTarget.displayUri}），需重新授权，已保留旧版本"
            )
        }
        val nextSecrets = next.configFields
            .filter { it.type == TtsConfigInputType.SECRET }
            .mapTo(LinkedHashSet()) { it.key }
        if (nextSecrets != secretKeys) {
            val removedOrDowngraded = secretKeys - nextSecrets
            val added = nextSecrets - secretKeys
            val parts = ArrayList<String>(2)
            if (removedOrDowngraded.isNotEmpty()) {
                parts.add("移除/降级 ${removedOrDowngraded.joinToString(", ")}")
            }
            if (added.isNotEmpty()) {
                parts.add("新增 ${added.joinToString(", ")}")
            }
            throw FileTtsPluginException(
                "热重载变更了凭据配置项（${parts.joinToString("；")}），需重新授权，已保留旧版本"
            )
        }
        val nextBindings = collectSecretHeaderBindings(next, nextSecrets)
        for (key in secretKeys) {
            val prevHeaders = secretHeaderBindings[key].orEmpty()
            val newHeaders = nextBindings[key].orEmpty()
            if (prevHeaders != newHeaders) {
                throw FileTtsPluginException(
                    "热重载变更了凭据 '$key' 绑定的请求头（$prevHeaders -> $newHeaders），需重新授权，已保留旧版本"
                )
            }
        }
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is FileTtsSecurityGrant) return false
        return allowedTargetOrigins == other.allowedTargetOrigins &&
            target == other.target &&
            secretKeys == other.secretKeys &&
            secretHeaderBindings == other.secretHeaderBindings
    }

    override fun hashCode(): Int {
        var result = allowedTargetOrigins.hashCode()
        result = 31 * result + target.hashCode()
        result = 31 * result + secretKeys.hashCode()
        result = 31 * result + secretHeaderBindings.hashCode()
        return result
    }

    override fun toString(): String =
        "FileTtsSecurityGrant(target=$target, allowedTargetOrigins=$allowedTargetOrigins, secretKeys=$secretKeys)"

    companion object {
        fun fromManifest(manifest: FileTtsPluginManifest): FileTtsSecurityGrant {
            val allowed = manifest.allowedTargets.mapTo(LinkedHashSet()) { it.targetOrigin }
            val secrets = manifest.configFields
                .filter { it.type == TtsConfigInputType.SECRET }
                .mapTo(LinkedHashSet()) { it.key }
            val bindings = collectSecretHeaderBindings(manifest, secrets)
            return FileTtsSecurityGrant(
                allowedTargetOrigins = allowed,
                target = manifest.request.targetOrigin,
                secretKeys = secrets,
                secretHeaderBindings = bindings
            )
        }

        internal fun fromPersisted(
            allowedTargetOrigins: Set<FileTtsOrigin>,
            target: FileTtsOrigin,
            secretKeys: Set<String>,
            secretHeaderBindings: Map<String, Set<String>>
        ): FileTtsSecurityGrant {
            if (allowedTargetOrigins.isEmpty()) {
                throw FileTtsPluginException("持久化安全授权缺少 allowedTargetOrigins")
            }
            if (target !in allowedTargetOrigins) {
                throw FileTtsPluginException("持久化安全授权的 target 不在 allowedTargetOrigins 内")
            }
            val normalizedBindings = LinkedHashMap<String, Set<String>>(secretKeys.size)
            for (key in secretKeys) {
                val headers = secretHeaderBindings[key].orEmpty()
                    .map { it.lowercase(Locale.ROOT) }
                    .toCollection(LinkedHashSet())
                normalizedBindings[key] = headers
            }
            for (key in secretHeaderBindings.keys) {
                if (key !in secretKeys) {
                    throw FileTtsPluginException("持久化安全授权包含未声明的凭据绑定键：'$key'")
                }
            }
            return FileTtsSecurityGrant(
                allowedTargetOrigins = allowedTargetOrigins,
                target = target,
                secretKeys = secretKeys,
                secretHeaderBindings = normalizedBindings
            )
        }

        private fun collectSecretHeaderBindings(
            manifest: FileTtsPluginManifest,
            secretKeys: Set<String>
        ): Map<String, Set<String>> {
            val map = LinkedHashMap<String, MutableSet<String>>(secretKeys.size)
            for (key in secretKeys) {
                map[key] = LinkedHashSet()
            }
            for ((headerName, template) in manifest.request.headers) {
                val lowerHeader = headerName.lowercase()
                for (segment in template.segments) {
                    if (segment is TemplateSegment.Variable) {
                        val ref = segment.ref
                        if (ref is TemplateVarRef.Config && ref.key in secretKeys) {
                            map.getOrPut(ref.key) { LinkedHashSet() }.add(lowerHeader)
                        }
                    }
                }
            }
            return map
        }
    }
}

/**
 * Hard size budgets enforced during template rendering BEFORE allocating large buffers.
 */
class FileTtsRenderLimits(
    val maxTemplateExpandedBytes: Int = DEFAULT_MAX_TEMPLATE_EXPANDED_BYTES,
    val maxUrlBytes: Int = DEFAULT_MAX_URL_BYTES,
    val maxTotalHeaderBytes: Int = DEFAULT_MAX_TOTAL_HEADER_BYTES,
    val maxRequestBodyBytes: Int = DEFAULT_MAX_REQUEST_BODY_BYTES
) {
    init {
        require(maxTemplateExpandedBytes > 0) { "maxTemplateExpandedBytes must be positive" }
        require(maxUrlBytes > 0) { "maxUrlBytes must be positive" }
        require(maxTotalHeaderBytes > 0) { "maxTotalHeaderBytes must be positive" }
        require(maxRequestBodyBytes > 0) { "maxRequestBodyBytes must be positive" }
    }

    companion object {
        const val DEFAULT_MAX_TEMPLATE_EXPANDED_BYTES = 64 * 1024
        const val DEFAULT_MAX_URL_BYTES = 8 * 1024
        const val DEFAULT_MAX_TOTAL_HEADER_BYTES = 16 * 1024
        const val DEFAULT_MAX_REQUEST_BODY_BYTES = 128 * 1024
    }
}
