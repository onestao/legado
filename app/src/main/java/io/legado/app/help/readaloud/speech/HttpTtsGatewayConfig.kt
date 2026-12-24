package io.legado.app.help.readaloud.speech

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import io.legado.app.data.entities.HttpTTS
import io.legado.app.help.http.mediaHttpClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URI
import java.util.concurrent.TimeUnit

enum class HttpTtsGatewayPreset(
    val key: String,
    val label: String,
    val hint: String
) {
    OPENAI(
        key = "openai",
        label = "OpenAI 兼容",
        hint = "只需填服务地址与可选密钥，自动调用 /v1/audio/speech。适用于 OpenAI、SiliconFlow、AudioCpp、各类中转网关。"
    ),
    GET_QUERY(
        key = "get_query",
        label = "简单链接 (GET)",
        hint = "适用于通过 URL 查询参数直接返回音频的本地或在线服务（如 YanTtsServer /forward、CloneTTS /api/tts）。"
    ),
    POST_JSON(
        key = "post_json",
        label = "JSON 接口 (POST)",
        hint = "适用于以 JSON 请求体发送文本、音色、语速并返回音频流的自定义服务（如 GPT-SoVITS、CosyVoice、FishAudio 等）。"
    );

    companion object {
        fun fromKey(key: String?): HttpTtsGatewayPreset =
            entries.firstOrNull { it.key.equals(key?.trim(), ignoreCase = true) } ?: OPENAI
    }
}

enum class HttpTtsSpeedMode(
    val key: String,
    val label: String
) {
    MULTIPLIER("multiplier", "倍率（0.5–2.0）"),
    LEGADO_RAW("legado_raw", "原始值（5–50）"),
    NONE("none", "不传语速");

    companion object {
        fun fromKey(key: String?): HttpTtsSpeedMode =
            entries.firstOrNull { it.key.equals(key?.trim(), ignoreCase = true) } ?: MULTIPLIER
    }
}

data class GatewayKeyValue(
    val key: String = "",
    val value: String = ""
)

data class GatewaySpeakerEntry(
    val id: String,
    val name: String,
    val groupName: String = ""
)

/**
 * Visual, JSON-free gateway configuration compiled into a standard [HttpTTS] entity.
 */
data class HttpTtsGatewayConfig(
    val preset: HttpTtsGatewayPreset = HttpTtsGatewayPreset.OPENAI,
    val name: String = "",
    val endpoint: String = "",
    val apiKey: String = "",
    val authHeaderName: String = "Authorization",
    val authHeaderPrefix: String = "Bearer ",
    val model: String = "tts-1",
    val responseFormat: String = "mp3",
    val textParam: String = "text",
    val voiceParam: String = "voice",
    val speedParam: String = "speed",
    val modelParam: String = "",
    val speedMode: HttpTtsSpeedMode = HttpTtsSpeedMode.MULTIPLIER,
    val defaultVoice: String = "",
    val voiceListUrl: String = "",
    val voiceListPath: String = "",
    val voiceIdField: String = "",
    val voiceNameField: String = "",
    val voiceGroupField: String = "",
    val speakers: List<GatewaySpeakerEntry> = emptyList(),
    val extraParams: List<GatewayKeyValue> = emptyList(),
    val extraHeaders: List<GatewayKeyValue> = emptyList(),
    val synthesisThreadCount: Int = 1
) {
    fun toJson(): String {
        val root = JSONObject()
        root.put("version", 1)
        root.put("preset", preset.key)
        root.put("name", name)
        root.put("endpoint", endpoint)
        root.put("apiKey", apiKey)
        root.put("authHeaderName", authHeaderName)
        root.put("authHeaderPrefix", authHeaderPrefix)
        root.put("model", model)
        root.put("responseFormat", responseFormat)
        root.put("textParam", textParam)
        root.put("voiceParam", voiceParam)
        root.put("speedParam", speedParam)
        root.put("modelParam", modelParam)
        root.put("speedMode", speedMode.key)
        root.put("defaultVoice", defaultVoice)
        root.put("voiceListUrl", voiceListUrl)
        root.put("voiceListPath", voiceListPath)
        root.put("voiceIdField", voiceIdField)
        root.put("voiceNameField", voiceNameField)
        root.put("voiceGroupField", voiceGroupField)
        root.put("synthesisThreadCount", synthesisThreadCount.coerceIn(1, 8))
        val speakersArr = JSONArray()
        speakers.forEach { sp ->
            speakersArr.put(
                JSONObject()
                    .put("id", sp.id)
                    .put("name", sp.name)
                    .put("groupName", sp.groupName)
            )
        }
        root.put("speakers", speakersArr)
        root.put("extraParams", encodePairs(extraParams))
        root.put("extraHeaders", encodePairs(extraHeaders))
        return root.toString()
    }

    companion object {
        private fun encodePairs(pairs: List<GatewayKeyValue>): JSONArray {
            val arr = JSONArray()
            pairs.forEach { p ->
                arr.put(JSONObject().put("key", p.key).put("value", p.value))
            }
            return arr
        }

        private fun decodePairs(arr: JSONArray?): List<GatewayKeyValue> {
            if (arr == null) return emptyList()
            val out = ArrayList<GatewayKeyValue>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                out += GatewayKeyValue(
                    key = obj.optString("key", ""),
                    value = obj.optString("value", "")
                )
            }
            return out
        }

        fun fromJson(raw: String?): HttpTtsGatewayConfig? {
            if (raw.isNullOrBlank()) return null
            return runCatching {
                val root = JSONObject(raw)
                val speakersArr = root.optJSONArray("speakers")
                val speakers = if (speakersArr == null) {
                    emptyList()
                } else {
                    buildList {
                        for (i in 0 until speakersArr.length()) {
                            val obj = speakersArr.optJSONObject(i) ?: continue
                            val id = obj.optString("id", "").trim()
                            if (id.isEmpty()) continue
                            val name = obj.optString("name", "").trim().ifEmpty { id }
                            add(
                                GatewaySpeakerEntry(
                                    id = id,
                                    name = name,
                                    groupName = obj.optString("groupName", "").trim()
                                )
                            )
                        }
                    }
                }
                HttpTtsGatewayConfig(
                    preset = HttpTtsGatewayPreset.fromKey(root.optString("preset", "openai")),
                    name = root.optString("name", ""),
                    endpoint = root.optString("endpoint", ""),
                    apiKey = root.optString("apiKey", ""),
                    authHeaderName = root.optString("authHeaderName", "Authorization"),
                    authHeaderPrefix = root.optString("authHeaderPrefix", "Bearer "),
                    model = root.optString("model", "tts-1"),
                    responseFormat = root.optString("responseFormat", "mp3"),
                    textParam = root.optString("textParam", "text"),
                    voiceParam = root.optString("voiceParam", "voice"),
                    speedParam = root.optString("speedParam", "speed"),
                    modelParam = root.optString("modelParam", ""),
                    speedMode = HttpTtsSpeedMode.fromKey(root.optString("speedMode", "multiplier")),
                    defaultVoice = root.optString("defaultVoice", ""),
                    voiceListUrl = root.optString("voiceListUrl", ""),
                    voiceListPath = root.optString("voiceListPath", ""),
                    voiceIdField = root.optString("voiceIdField", ""),
                    voiceNameField = root.optString("voiceNameField", ""),
                    voiceGroupField = root.optString("voiceGroupField", ""),
                    speakers = speakers,
                    extraParams = decodePairs(root.optJSONArray("extraParams")),
                    extraHeaders = decodePairs(root.optJSONArray("extraHeaders")),
                    synthesisThreadCount = root.optInt("synthesisThreadCount", 1).coerceIn(1, 8)
                )
            }.getOrNull()
        }
    }
}

/**
 * Compiles a visual [HttpTtsGatewayConfig] into a standard [HttpTTS] source with safe JS escaping.
 */
object HttpTtsGatewayCompiler {

    fun normalizeOpenAiSpeechUrl(raw: String): String {
        val trimmed = raw.trim().trimEnd('/')
        if (trimmed.isEmpty()) return ""
        val lower = trimmed.lowercase()
        if (lower.endsWith("/audio/speech")) return trimmed
        if (lower.endsWith("/v1")) return "$trimmed/audio/speech"
        val parsed = runCatching { URI(trimmed) }.getOrNull()
        val path = parsed?.path.orEmpty().trimEnd('/')
        return if (path.isEmpty()) "$trimmed/v1/audio/speech" else trimmed
    }

    fun openAiCandidateVoiceUrls(raw: String): List<String> {
        val trimmed = raw.trim().trimEnd('/')
        if (trimmed.isEmpty()) return emptyList()
        val lower = trimmed.lowercase()
        val candidates = LinkedHashSet<String>()
        when {
            lower.endsWith("/audio/speech") -> {
                val base = trimmed.dropLast("/audio/speech".length)
                candidates += "$base/audio/voices"
                candidates += "$base/voices"
            }
            lower.endsWith("/v1") -> {
                candidates += "$trimmed/audio/voices"
                candidates += "$trimmed/voices"
            }
            else -> {
                val parsed = runCatching { URI(trimmed) }.getOrNull()
                val path = parsed?.path.orEmpty().trimEnd('/')
                if (path.isEmpty()) {
                    candidates += "$trimmed/v1/audio/voices"
                    candidates += "$trimmed/v1/voices"
                    candidates += "$trimmed/voices"
                } else {
                    candidates += "$trimmed/voices"
                }
            }
        }
        return candidates.toList()
    }

    fun buildSpeakersJson(speakers: List<GatewaySpeakerEntry>): String {
        val deduped = LinkedHashMap<String, GatewaySpeakerEntry>()
        speakers.forEach { raw ->
            val id = raw.id.trim()
            if (id.isNotEmpty() && !deduped.containsKey(id)) {
                deduped[id] = GatewaySpeakerEntry(
                    id = id,
                    name = raw.name.trim().ifEmpty { id },
                    groupName = raw.groupName.trim()
                )
            }
        }
        if (deduped.isEmpty()) return ""
        val hasGroups = deduped.values.any { it.groupName.isNotEmpty() }
        val root = JSONArray()
        if (hasGroups) {
            val grouped = LinkedHashMap<String, MutableList<GatewaySpeakerEntry>>()
            deduped.values.forEach { sp ->
                val g = sp.groupName.ifEmpty { "默认" }
                grouped.getOrPut(g) { mutableListOf() }.add(sp)
            }
            grouped.forEach { (groupName, list) ->
                val items = JSONArray()
                list.forEach { sp ->
                    items.put(
                        JSONObject()
                            .put("speakerName", sp.name)
                            .put("toneID", sp.id)
                    )
                }
                root.put(
                    JSONObject()
                        .put("groupName", groupName)
                        .put("items", items)
                )
            }
        } else {
            deduped.values.forEach { sp ->
                root.put(
                    JSONObject()
                        .put("speakerName", sp.name)
                        .put("toneID", sp.id)
                )
            }
        }
        return root.toString()
    }

    fun buildHeadersMap(config: HttpTtsGatewayConfig, includeJsonContentType: Boolean): Map<String, String> {
        val headers = LinkedHashMap<String, String>()
        if (includeJsonContentType) {
            headers["Content-Type"] = "application/json; charset=utf-8"
        }
        config.extraHeaders.forEach { pair ->
            val k = pair.key.trim()
            if (k.isNotEmpty()) {
                headers[k] = pair.value
            }
        }
        val apiKey = config.apiKey.trim()
        val authName = config.authHeaderName.trim()
        if (apiKey.isNotEmpty() && authName.isNotEmpty()) {
            headers[authName] = "${config.authHeaderPrefix}$apiKey"
        }
        return headers
    }

    fun compile(config: HttpTtsGatewayConfig, existingId: Long? = null): HttpTTS {
        val name = config.name.trim()
        require(name.isNotEmpty()) { "请填写服务名称" }
        val rawEndpoint = config.endpoint.trim()
        require(rawEndpoint.startsWith("http://", ignoreCase = true) || rawEndpoint.startsWith("https://", ignoreCase = true)) {
            "服务地址必须以 http:// 或 https:// 开头"
        }
        val endpoint = if (config.preset == HttpTtsGatewayPreset.OPENAI) {
            normalizeOpenAiSpeechUrl(rawEndpoint)
        } else {
            rawEndpoint
        }
        val urlRule = when (config.preset) {
            HttpTtsGatewayPreset.OPENAI -> buildOpenAiRule(config, endpoint)
            HttpTtsGatewayPreset.GET_QUERY -> buildGetRule(config, endpoint)
            HttpTtsGatewayPreset.POST_JSON -> buildPostJsonRule(config, endpoint)
        }
        return HttpTTS(
            id = existingId ?: HttpTTS.nextId(),
            name = name,
            url = urlRule,
            contentType = null,
            concurrentRate = "0",
            synthesisThreadCount = config.synthesisThreadCount.coerceIn(1, 8),
            header = null,
            speakersJson = buildSpeakersJson(config.speakers),
            emotionsJson = "",
            lastUpdateTime = System.currentTimeMillis()
        )
    }

    private fun buildOpenAiRule(config: HttpTtsGatewayConfig, speechUrl: String): String {
        val model = config.model.trim().ifEmpty { "tts-1" }
        val format = config.responseFormat.trim().ifEmpty { "mp3" }
        val defaultVoice = config.defaultVoice.trim().ifEmpty {
            config.speakers.firstOrNull()?.id.orEmpty().ifEmpty { "alloy" }
        }
        val headersJson = JSONObject(buildHeadersMap(config, includeJsonContentType = true)).toString()
        val extraPairs = cleanPairs(config.extraParams)
        return buildString {
            append("@js:\n")
            append("var body = {\n")
            append("  model: ").append(JSONObject.quote(model)).append(",\n")
            append("  input: String(speakText || ''),\n")
            append("  voice: String(currentToneID || ").append(JSONObject.quote(defaultVoice)).append("),\n")
            append("  response_format: ").append(JSONObject.quote(format)).append("\n")
            append("};\n")
            appendSpeedAssignment("body", "speed", config.speedMode)
            appendExtraBodyAssignments("body", extraPairs)
            append("var opt = { method: 'POST', headers: ").append(headersJson).append(", body: JSON.stringify(body) };\n")
            append(JSONObject.quote(speechUrl)).append(" + ',' + JSON.stringify(opt);")
        }
    }

    private fun buildGetRule(config: HttpTtsGatewayConfig, endpoint: String): String {
        val textParam = config.textParam.trim()
        require(textParam.isNotEmpty()) { "请填写文本参数名" }
        val voiceParam = config.voiceParam.trim()
        val speedParam = config.speedParam.trim()
        val defaultVoice = config.defaultVoice.trim().ifEmpty { config.speakers.firstOrNull()?.id.orEmpty() }
        val headersMap = buildHeadersMap(config, includeJsonContentType = false)
        val extraPairs = cleanPairs(config.extraParams)
        return buildString {
            append("@js:\n")
            append("var base = ").append(JSONObject.quote(endpoint)).append(";\n")
            append("var parts = [];\n")
            append("parts.push(").append(JSONObject.quote(textParam)).append(" + '=' + encodeURIComponent(String(speakText || ''))); \n")
            if (voiceParam.isNotEmpty()) {
                append("var voiceVal = String(currentToneID || ").append(JSONObject.quote(defaultVoice)).append(");\n")
                append("if (voiceVal) parts.push(").append(JSONObject.quote(voiceParam)).append(" + '=' + encodeURIComponent(voiceVal));\n")
            }
            if (speedParam.isNotEmpty() && config.speedMode != HttpTtsSpeedMode.NONE) {
                append("var speedRaw = Number(speakSpeed || 10);\n")
                if (config.speedMode == HttpTtsSpeedMode.MULTIPLIER) {
                    append("var speedVal = Math.max(0.5, Math.min(2.0, Math.round(speedRaw / 10 * 100) / 100));\n")
                } else {
                    append("var speedVal = Math.max(5, Math.min(50, Math.round(speedRaw)));\n")
                }
                append("parts.push(").append(JSONObject.quote(speedParam)).append(" + '=' + encodeURIComponent(String(speedVal)));\n")
            }
            extraPairs.forEach { (k, v) ->
                append("parts.push(").append(JSONObject.quote(k)).append(" + '=' + encodeURIComponent(").append(JSONObject.quote(v)).append("));\n")
            }
            append("var lastChar = base.length > 0 ? base.charAt(base.length - 1) : '';\n")
            append("var sep = base.indexOf('?') >= 0 ? (lastChar === '?' || lastChar === '&' ? '' : '&') : '?';\n")
            append("var finalUrl = base + sep + parts.join('&');\n")
            if (headersMap.isNotEmpty()) {
                val headersJson = JSONObject(headersMap).toString()
                append("finalUrl + ',' + JSON.stringify({ method: 'GET', headers: ").append(headersJson).append(" });")
            } else {
                append("finalUrl;")
            }
        }
    }

    private fun buildPostJsonRule(config: HttpTtsGatewayConfig, endpoint: String): String {
        val textParam = config.textParam.trim()
        require(textParam.isNotEmpty()) { "请填写文本字段名" }
        val voiceParam = config.voiceParam.trim()
        val speedParam = config.speedParam.trim()
        val modelParam = config.modelParam.trim()
        val model = config.model.trim()
        val defaultVoice = config.defaultVoice.trim().ifEmpty { config.speakers.firstOrNull()?.id.orEmpty() }
        val headersJson = JSONObject(buildHeadersMap(config, includeJsonContentType = true)).toString()
        val extraPairs = cleanPairs(config.extraParams)
        return buildString {
            append("@js:\n")
            append("var body = {};\n")
            append("body[").append(JSONObject.quote(textParam)).append("] = String(speakText || '');\n")
            if (voiceParam.isNotEmpty()) {
                append("var voiceVal = String(currentToneID || ").append(JSONObject.quote(defaultVoice)).append(");\n")
                append("if (voiceVal) body[").append(JSONObject.quote(voiceParam)).append("] = voiceVal;\n")
            }
            if (modelParam.isNotEmpty() && model.isNotEmpty()) {
                append("body[").append(JSONObject.quote(modelParam)).append("] = ").append(JSONObject.quote(model)).append(";\n")
            }
            if (speedParam.isNotEmpty()) {
                appendSpeedAssignment("body", speedParam, config.speedMode)
            }
            appendExtraBodyAssignments("body", extraPairs)
            append("var opt = { method: 'POST', headers: ").append(headersJson).append(", body: JSON.stringify(body) };\n")
            append(JSONObject.quote(endpoint)).append(" + ',' + JSON.stringify(opt);")
        }
    }

    private fun StringBuilder.appendSpeedAssignment(objName: String, key: String, mode: HttpTtsSpeedMode) {
        when (mode) {
            HttpTtsSpeedMode.NONE -> return
            HttpTtsSpeedMode.MULTIPLIER -> {
                append(objName).append("[").append(JSONObject.quote(key)).append("] = ")
                append("Math.max(0.5, Math.min(2.0, Math.round(Number(speakSpeed || 10) / 10 * 100) / 100));\n")
            }
            HttpTtsSpeedMode.LEGADO_RAW -> {
                append(objName).append("[").append(JSONObject.quote(key)).append("] = ")
                append("Math.max(5, Math.min(50, Math.round(Number(speakSpeed || 10))));\n")
            }
        }
    }

    private fun StringBuilder.appendExtraBodyAssignments(objName: String, pairs: List<Pair<String, String>>) {
        pairs.forEach { (k, v) ->
            val literal = when {
                v.equals("true", ignoreCase = true) -> "true"
                v.equals("false", ignoreCase = true) -> "false"
                v.toDoubleOrNull() != null && v.trim() == v -> v.trim()
                else -> JSONObject.quote(v)
            }
            append(objName).append("[").append(JSONObject.quote(k)).append("] = ").append(literal).append(";\n")
        }
    }

    private fun cleanPairs(pairs: List<GatewayKeyValue>): List<Pair<String, String>> =
        pairs.mapNotNull { p ->
            val k = p.key.trim()
            if (k.isEmpty()) null else k to p.value
        }
}

/**
 * Generic, vendor-agnostic voice list fetcher & manual line parser.
 */
object HttpTtsGatewayVoiceFetcher {

    private const val MAX_VOICES = 2_000
    private const val MAX_RESPONSE_BYTES = 4 * 1024 * 1024

    private val LIST_PATH_CANDIDATES = listOf(
        "voices", "speakers", "data", "models", "items", "list", "result", "voice_list", "voiceList"
    )
    private val ID_FIELDS = listOf(
        "id", "code", "voice", "voice_id", "voiceId", "toneID", "toneId",
        "alias", "shortName", "ShortName", "key", "name"
    )
    private val NAME_FIELDS = listOf(
        "name", "speakerName", "label", "title", "displayName", "display_name",
        "localName", "LocalName", "cnName", "id"
    )
    private val GROUP_FIELDS = listOf(
        "group", "groupName", "group_name", "category", "type", "engine",
        "backend", "locale", "lang", "language", "gender"
    )

    fun parseManualLines(raw: String): List<GatewaySpeakerEntry> {
        val deduped = LinkedHashMap<String, GatewaySpeakerEntry>()
        raw.lineSequence().forEach { line ->
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) return@forEach
            val (mainPart, groupPart) = if ('|' in trimmed) {
                trimmed.substringBefore('|').trim() to trimmed.substringAfter('|').trim()
            } else {
                trimmed to ""
            }
            val sepIdx = mainPart.indexOf('=').takeIf { it >= 0 }
                ?: mainPart.indexOf('：').takeIf { it >= 0 }
                ?: mainPart.indexOf('\t').takeIf { it >= 0 }
                ?: mainPart.indexOf(',').takeIf { it >= 0 }
            val (id, name) = if (sepIdx != null) {
                val left = mainPart.substring(0, sepIdx).trim()
                val right = mainPart.substring(sepIdx + 1).trim().ifEmpty { left }
                left to right
            } else {
                mainPart to mainPart
            }
            if (id.isNotEmpty() && !deduped.containsKey(id)) {
                deduped[id] = GatewaySpeakerEntry(id = id, name = name, groupName = groupPart)
            }
        }
        return deduped.values.take(MAX_VOICES)
    }

    fun parseVoicesFromJson(
        jsonText: String,
        listPath: String = "",
        idField: String = "",
        nameField: String = "",
        groupField: String = ""
    ): List<GatewaySpeakerEntry> {
        val root = runCatching { JsonParser.parseString(jsonText) }.getOrElse {
            throw IOException("音色列表返回的不是有效 JSON", it)
        }
        val target = if (listPath.trim().isNotEmpty()) {
            resolvePath(root, listPath.trim())
                ?: throw IOException("未在返回 JSON 中找到路径「${listPath.trim()}」")
        } else {
            autoLocateVoiceNode(root)
                ?: throw IOException("未能自动识别音色列表，可在「字段映射」中填写列表路径")
        }

        val idKeys = idField.trim().takeIf { it.isNotEmpty() }?.let(::listOf) ?: ID_FIELDS
        val nameKeys = nameField.trim().takeIf { it.isNotEmpty() }?.let(::listOf) ?: NAME_FIELDS
        val groupKeys = groupField.trim().takeIf { it.isNotEmpty() }?.let(::listOf) ?: GROUP_FIELDS

        val deduped = LinkedHashMap<String, GatewaySpeakerEntry>()
        when {
            target.isJsonArray -> collectFromArray(target.asJsonArray, idKeys, nameKeys, groupKeys, deduped)
            target.isJsonObject -> collectFromObject(target.asJsonObject, nameKeys, groupKeys, deduped)
        }
        return deduped.values.take(MAX_VOICES)
    }

    suspend fun fetchVoices(config: HttpTtsGatewayConfig): List<GatewaySpeakerEntry> = withContext(Dispatchers.IO) {
        val explicitUrl = config.voiceListUrl.trim()
        val urls = if (explicitUrl.isNotEmpty()) {
            listOf(explicitUrl)
        } else if (config.preset == HttpTtsGatewayPreset.OPENAI && config.endpoint.isNotBlank()) {
            HttpTtsGatewayCompiler.openAiCandidateVoiceUrls(config.endpoint)
        } else {
            emptyList()
        }
        if (urls.isEmpty()) {
            throw IOException("请先填写「音色列表地址」")
        }
        val headers = HttpTtsGatewayCompiler.buildHeadersMap(config, includeJsonContentType = false)
        val client = mediaHttpClient.newBuilder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()

        var lastError: Throwable? = null
        for (url in urls) {
            try {
                val request = Request.Builder().url(url).apply {
                    headers.forEach { (k, v) -> addHeader(k, v) }
                }.get().build()
                val bodyText = client.newCall(request).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        throw IOException("拉取音色失败 (HTTP ${resp.code})")
                    }
                    readBoundedUtf8(resp.body.byteStream(), MAX_RESPONSE_BYTES)
                }
                val parsed = parseVoicesFromJson(
                    jsonText = bodyText,
                    listPath = config.voiceListPath,
                    idField = config.voiceIdField,
                    nameField = config.voiceNameField,
                    groupField = config.voiceGroupField
                )
                if (parsed.isNotEmpty()) {
                    return@withContext parsed
                }
                lastError = IOException("接口返回成功，但未解析出任何音色")
            } catch (t: Throwable) {
                lastError = t
            }
        }
        throw lastError ?: IOException("拉取音色失败")
    }

    private fun resolvePath(root: JsonElement, path: String): JsonElement? {
        var cur: JsonElement = root
        path.split('.').map(String::trim).filter(String::isNotEmpty).forEach { seg ->
            cur = when {
                cur.isJsonObject -> cur.asJsonObject.get(seg) ?: return null
                cur.isJsonArray -> {
                    val idx = seg.toIntOrNull() ?: return null
                    val arr = cur.asJsonArray
                    if (idx in 0 until arr.size()) arr[idx] else return null
                }
                else -> return null
            }
        }
        return cur
    }

    private fun autoLocateVoiceNode(root: JsonElement): JsonElement? {
        if (root.isJsonArray) return root
        if (!root.isJsonObject) return null
        val obj = root.asJsonObject
        for (key in LIST_PATH_CANDIDATES) {
            val child = obj.get(key) ?: continue
            if (child.isJsonArray) return child
            if (child.isJsonObject) {
                val nested = child.asJsonObject
                for (nestedKey in LIST_PATH_CANDIDATES) {
                    val grandChild = nested.get(nestedKey) ?: continue
                    if (grandChild.isJsonArray) return grandChild
                }
                if (nested.size() > 0 && nested.entrySet().all { it.value.isJsonPrimitive || it.value.isJsonObject }) {
                    return nested
                }
            }
        }
        return null
    }

    private fun collectFromArray(
        arr: JsonArray,
        idKeys: List<String>,
        nameKeys: List<String>,
        groupKeys: List<String>,
        out: MutableMap<String, GatewaySpeakerEntry>
    ) {
        for (el in arr) {
            if (out.size >= MAX_VOICES) break
            when {
                el.isJsonPrimitive && el.asJsonPrimitive.isString -> {
                    val id = el.asString.trim()
                    if (id.isNotEmpty() && !out.containsKey(id)) {
                        out[id] = GatewaySpeakerEntry(id = id, name = id)
                    }
                }
                el.isJsonObject -> {
                    val obj = el.asJsonObject
                    val id = firstScalar(obj, idKeys).trim()
                    if (id.isEmpty() || out.containsKey(id)) continue
                    val name = firstScalar(obj, nameKeys).trim().ifEmpty { id }
                    val group = firstScalar(obj, groupKeys).trim()
                    out[id] = GatewaySpeakerEntry(id = id, name = name, groupName = group)
                }
            }
        }
    }

    private fun collectFromObject(
        obj: JsonObject,
        nameKeys: List<String>,
        groupKeys: List<String>,
        out: MutableMap<String, GatewaySpeakerEntry>
    ) {
        for ((rawKey, value) in obj.entrySet()) {
            if (out.size >= MAX_VOICES) break
            val id = rawKey.trim()
            if (id.isEmpty() || out.containsKey(id)) continue
            when {
                value.isJsonPrimitive && value.asJsonPrimitive.isString -> {
                    val name = value.asString.trim().ifEmpty { id }
                    out[id] = GatewaySpeakerEntry(id = id, name = name)
                }
                value.isJsonObject -> {
                    val sub = value.asJsonObject
                    val name = firstScalar(sub, nameKeys).trim().ifEmpty { id }
                    val group = firstScalar(sub, groupKeys).trim()
                    out[id] = GatewaySpeakerEntry(id = id, name = name, groupName = group)
                }
            }
        }
    }

    private fun firstScalar(obj: JsonObject, keys: List<String>): String {
        for (k in keys) {
            val el = obj.get(k) ?: continue
            if (el.isJsonPrimitive) {
                val s = el.asString
                if (s.isNotBlank()) return s
            }
        }
        return ""
    }

    private fun readBoundedUtf8(input: java.io.InputStream, maxBytes: Int): String {
        val buf = ByteArray(8 * 1024)
        val out = ByteArrayOutputStream()
        var total = 0
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > maxBytes) {
                throw IOException("音色列表响应过大")
            }
            out.write(buf, 0, n)
        }
        return out.toString(Charsets.UTF_8.name())
    }
}
