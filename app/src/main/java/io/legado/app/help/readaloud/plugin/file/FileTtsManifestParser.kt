package io.legado.app.help.readaloud.plugin.file

import io.legado.tts.plugin.api.TtsConfigInputType
import io.legado.tts.plugin.api.TtsConfigOption
import io.legado.tts.plugin.api.TtsEngineMode
import io.legado.tts.plugin.api.TtsSpeakerDescriptor
import io.legado.tts.plugin.api.TtsVoiceStyle
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Shared parser and validator for `legado.tts/v1` manifests used by both single `.json`
 * files and `.ltp` ZIP archives (`manifest.json` at root).
 */
object FileTtsManifestParser {
    const val SCHEMA_VERSION_V1 = "legado.tts/v1"
    const val RUNTIME_HTTP_TEMPLATE = "http-template"
    const val CAP_HTTP_SYNTHESIS = "http_synthesis"

    const val MIN_RESPONSE_BYTES = 1_024
    const val DEFAULT_RESPONSE_MAX_BYTES = 8 * 1024 * 1024
    const val HARD_RESPONSE_MAX_BYTES = 16 * 1024 * 1024

    const val DEFAULT_CONNECT_TIMEOUT_MS = 10_000
    const val DEFAULT_READ_TIMEOUT_MS = 30_000

    private val SUPPORTED_CAPABILITIES = setOf(CAP_HTTP_SYNTHESIS)
    private val CONFIG_KEY_REGEX = Regex("^[a-zA-Z][a-zA-Z0-9_.-]{0,63}$")
    private val HEADER_NAME_REGEX = Regex("^[!#$%&'*+.^_`|~0-9a-zA-Z-]+$")
    private val QUERY_KEY_REGEX = Regex("^[a-zA-Z0-9_.-]{1,64}$")

    private val FORBIDDEN_HEADERS = setOf(
        "host",
        "content-length",
        "transfer-encoding",
        "connection",
        "keep-alive",
        "proxy-authenticate",
        "proxy-authorization",
        "te",
        "trailer",
        "upgrade"
    )

    private val TOP_LEVEL_KEYS = setOf(
        "schemaVersion",
        "runtime",
        "pluginId",
        "name",
        "version",
        "description",
        "capabilities",
        "engine",
        "network",
        "configFields",
        "speakers",
        "request",
        "response"
    )
    private val ENGINE_KEYS = setOf("id", "displayName", "mode", "maxConcurrency", "description")
    private val NETWORK_KEYS = setOf("allowedTargets")
    private val CONFIG_FIELD_KEYS = setOf(
        "key", "label", "type", "hint", "description", "defaultValue", "required", "options"
    )
    private val OPTION_KEYS = setOf("value", "label")
    private val SPEAKER_KEYS = setOf(
        "id", "name", "param", "groupName", "gender", "locale", "sampleRate",
        "defaultSpeed", "defaultPitch", "defaultVolume", "description", "tags", "styles"
    )
    private val STYLE_KEYS = setOf("code", "name", "paramKey")
    private val REQUEST_KEYS = setOf(
        "method", "url", "connectTimeoutMs", "readTimeoutMs", "headers", "query", "jsonBody"
    )
    private val RESPONSE_KEYS = setOf("format", "maxBytes")

    fun parse(rawJson: String): FileTtsPluginManifest {
        val root = StrictJsonParser.parse(rawJson) as? StrictJsonValue.ObjectValue
            ?: throw FileTtsPluginException("清单根节点必须是 JSON 对象")
        rejectUnknownKeys(root, TOP_LEVEL_KEYS, "manifest")

        val schemaVersion = requireNonBlankString(root, "schemaVersion", "manifest")
        if (schemaVersion != SCHEMA_VERSION_V1) {
            throw FileTtsPluginException(
                "不支持的清单版本 '$schemaVersion'，仅支持 '$SCHEMA_VERSION_V1'"
            )
        }
        val runtime = requireNonBlankString(root, "runtime", "manifest")
        if (runtime != RUNTIME_HTTP_TEMPLATE) {
            throw FileTtsPluginException(
                "不支持或未实现的运行时 '$runtime'，G2 首版仅支持 '$RUNTIME_HTTP_TEMPLATE'（禁止脚本/原生加载）"
            )
        }
        val pluginId = FileTtsIdentity.validatePluginId(requireNonBlankString(root, "pluginId", "manifest"))
        val name = requireNonBlankString(root, "name", "manifest")
        val version = requireNonBlankString(root, "version", "manifest")
        val description = optionalString(root, "description", "manifest")

        val capabilities = parseCapabilities(root)
        val engine = parseEngine(requireObject(root, "engine", "manifest"))
        val allowedTargets = parseAllowedTargets(requireObject(root, "network", "manifest"))
        val configFields = parseConfigFields(root.entries["configFields"])
        val configByKey = configFields.associateBy { it.key }
        val speakers = parseSpeakers(requireArray(root, "speakers", "manifest"))
        val request = parseRequest(requireObject(root, "request", "manifest"), allowedTargets, configByKey)
        val response = parseResponse(requireObject(root, "response", "manifest"))

        return FileTtsPluginManifest(
            schemaVersion = schemaVersion,
            runtime = runtime,
            pluginId = pluginId,
            name = name,
            version = version,
            description = description,
            capabilities = capabilities,
            engine = engine,
            allowedTargets = allowedTargets,
            configFields = configFields,
            speakers = speakers,
            request = request,
            response = response
        )
    }

    private fun parseCapabilities(root: StrictJsonValue.ObjectValue): Set<String> {
        val raw = root.entries["capabilities"] ?: return setOf(CAP_HTTP_SYNTHESIS)
        val arr = raw as? StrictJsonValue.ArrayValue
            ?: throw FileTtsPluginException("manifest.capabilities 必须是字符串数组")
        val result = LinkedHashSet<String>()
        for (item in arr.items) {
            val s = (item as? StrictJsonValue.StringValue)?.value?.trim()
                ?: throw FileTtsPluginException("manifest.capabilities 仅允许非空字符串")
            if (s.isEmpty()) throw FileTtsPluginException("manifest.capabilities 不允许空字符串")
            if (s !in SUPPORTED_CAPABILITIES) {
                throw FileTtsPluginException(
                    "清单声明了未实现的能力 '$s'（当前仅支持: ${SUPPORTED_CAPABILITIES.joinToString(", ")}）"
                )
            }
            if (!result.add(s)) {
                throw FileTtsPluginException("manifest.capabilities 存在重复项 '$s'")
            }
        }
        if (result.isEmpty()) {
            throw FileTtsPluginException("manifest.capabilities 不能为空，至少需包含 '$CAP_HTTP_SYNTHESIS'")
        }
        return result
    }

    private fun parseEngine(obj: StrictJsonValue.ObjectValue): FileTtsEngineSpec {
        rejectUnknownKeys(obj, ENGINE_KEYS, "engine")
        val localId = FileTtsIdentity.validateEngineLocalId(requireNonBlankString(obj, "id", "engine"))
        val displayName = requireNonBlankString(obj, "displayName", "engine")
        val modeRaw = optionalString(obj, "mode", "engine").ifBlank { "online" }.lowercase()
        val mode = when (modeRaw) {
            "online" -> TtsEngineMode.ONLINE
            else -> throw FileTtsPluginException(
                "engine.mode '$modeRaw' 不受支持；http-template 首版仅支持 'online'"
            )
        }
        val maxConcurrency = optionalInt(obj, "maxConcurrency", "engine", defaultVal = 1)
        if (maxConcurrency !in 1..4) {
            throw FileTtsPluginException("engine.maxConcurrency ($maxConcurrency) 超出允许范围 1..4")
        }
        val description = optionalString(obj, "description", "engine")
        return FileTtsEngineSpec(localId, displayName, mode, maxConcurrency, description)
    }

    private fun parseAllowedTargets(obj: StrictJsonValue.ObjectValue): List<FileTtsAllowedTarget> {
        rejectUnknownKeys(obj, NETWORK_KEYS, "network")
        val arr = requireArray(obj, "allowedTargets", "network")
        if (arr.items.isEmpty()) {
            throw FileTtsPluginException("network.allowedTargets 不能为空")
        }
        val seenOrigins = HashSet<FileTtsOrigin>()
        val targets = ArrayList<FileTtsAllowedTarget>(arr.items.size)
        for ((idx, item) in arr.items.withIndex()) {
            val raw = (item as? StrictJsonValue.StringValue)?.value?.trim()
                ?: throw FileTtsPluginException("network.allowedTargets[$idx] 必须是字符串")
            if (raw.contains('\\') || raw.any { it.code < 0x20 || it.code == 0x7F }) {
                throw FileTtsPluginException("network.allowedTargets[$idx] 不允许反斜线或控制字符：'$raw'")
            }
            if (raw.contains("{{") || raw.contains("}}") || raw.contains('*')) {
                throw FileTtsPluginException("network.allowedTargets[$idx] 不允许占位符或通配符：'$raw'")
            }
            if (raw.contains('@') || raw.contains('#') || raw.contains('?')) {
                throw FileTtsPluginException("network.allowedTargets[$idx] 不允许 userinfo、query 或 fragment：'$raw'")
            }
            val parsed = raw.toHttpUrlOrNull()
                ?: throw FileTtsPluginException("network.allowedTargets[$idx] 不是有效 URL：'$raw'")
            if (parsed.scheme != "https") {
                throw FileTtsPluginException("network.allowedTargets[$idx] 仅允许 https 协议：'$raw'")
            }
            if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) {
                throw FileTtsPluginException("network.allowedTargets[$idx] 不允许包含 userinfo：'$raw'")
            }
            if (parsed.encodedPath != "/" || parsed.query != null || parsed.fragment != null) {
                throw FileTtsPluginException("network.allowedTargets[$idx] 仅允许 origin（https://host[:port]），不得包含路径/查询参数：'$raw'")
            }
            val originIdentity = FileTtsOrigin.fromHttpUrl(parsed)
            if (!seenOrigins.add(originIdentity)) {
                throw FileTtsPluginException("network.allowedTargets 存在重复目标：'${originIdentity.displayUri}'")
            }
            targets.add(
                FileTtsAllowedTarget(
                    scheme = originIdentity.scheme,
                    host = originIdentity.canonicalHost,
                    port = originIdentity.effectivePort,
                    origin = originIdentity.displayUri
                )
            )
        }
        return targets
    }

    private fun parseConfigFields(raw: StrictJsonValue?): List<FileTtsConfigFieldSpec> {
        if (raw == null || raw is StrictJsonValue.NullValue) return emptyList()
        val arr = raw as? StrictJsonValue.ArrayValue
            ?: throw FileTtsPluginException("configFields 必须是数组")
        val seenKeys = HashSet<String>()
        val result = ArrayList<FileTtsConfigFieldSpec>(arr.items.size)
        for ((idx, item) in arr.items.withIndex()) {
            val ctx = "configFields[$idx]"
            val obj = item as? StrictJsonValue.ObjectValue
                ?: throw FileTtsPluginException("$ctx 必须是对象")
            rejectUnknownKeys(obj, CONFIG_FIELD_KEYS, ctx)
            val key = requireNonBlankString(obj, "key", ctx)
            if (!CONFIG_KEY_REGEX.matches(key)) {
                throw FileTtsPluginException("$ctx.key '$key' 格式无效")
            }
            if (!seenKeys.add(key)) {
                throw FileTtsPluginException("configFields 存在重复配置键 '$key'")
            }
            val label = requireNonBlankString(obj, "label", ctx)
            val typeRaw = optionalString(obj, "type", ctx).ifBlank { "TEXT" }.uppercase()
            val type = when (typeRaw) {
                "TEXT" -> TtsConfigInputType.TEXT
                "SECRET" -> TtsConfigInputType.SECRET
                "MULTILINE" -> TtsConfigInputType.MULTILINE
                "NUMBER" -> TtsConfigInputType.NUMBER
                "BOOLEAN" -> TtsConfigInputType.BOOLEAN
                "SELECT" -> TtsConfigInputType.SELECT
                else -> throw FileTtsPluginException("$ctx.type '$typeRaw' 不受支持")
            }
            val hint = optionalString(obj, "hint", ctx)
            val description = optionalString(obj, "description", ctx)
            val defaultValue = optionalString(obj, "defaultValue", ctx)
            val required = optionalBoolean(obj, "required", ctx, false)
            if (type == TtsConfigInputType.SECRET && defaultValue.isNotEmpty()) {
                throw FileTtsPluginException("$ctx: SECRET 凭据字段 '$key' 不得在清单中写死 defaultValue")
            }
            val options = parseConfigOptions(obj.entries["options"], ctx)
            if (type == TtsConfigInputType.SELECT && options.isEmpty()) {
                throw FileTtsPluginException("$ctx: SELECT 字段 '$key' 必须提供非空 options")
            }
            result.add(FileTtsConfigFieldSpec(key, label, type, hint, description, defaultValue, required, options))
        }
        return result
    }

    private fun parseConfigOptions(raw: StrictJsonValue?, ctx: String): List<TtsConfigOption> {
        if (raw == null || raw is StrictJsonValue.NullValue) return emptyList()
        val arr = raw as? StrictJsonValue.ArrayValue
            ?: throw FileTtsPluginException("$ctx.options 必须是数组")
        val seen = HashSet<String>()
        val result = ArrayList<TtsConfigOption>(arr.items.size)
        for ((idx, item) in arr.items.withIndex()) {
            val optCtx = "$ctx.options[$idx]"
            val obj = item as? StrictJsonValue.ObjectValue
                ?: throw FileTtsPluginException("$optCtx 必须是对象")
            rejectUnknownKeys(obj, OPTION_KEYS, optCtx)
            val value = requireNonBlankString(obj, "value", optCtx)
            val label = optionalString(obj, "label", optCtx).ifBlank { value }
            if (!seen.add(value)) {
                throw FileTtsPluginException("$ctx.options 存在重复值 '$value'")
            }
            result.add(TtsConfigOption(value, label))
        }
        return result
    }

    private fun parseSpeakers(arr: StrictJsonValue.ArrayValue): List<FileTtsSpeakerSpec> {
        if (arr.items.isEmpty()) {
            throw FileTtsPluginException("speakers 不能为空")
        }
        val seenIds = HashSet<String>()
        val result = ArrayList<FileTtsSpeakerSpec>(arr.items.size)
        for ((idx, item) in arr.items.withIndex()) {
            val ctx = "speakers[$idx]"
            val obj = item as? StrictJsonValue.ObjectValue
                ?: throw FileTtsPluginException("$ctx 必须是对象")
            rejectUnknownKeys(obj, SPEAKER_KEYS, ctx)
            val id = FileTtsIdentity.validateSpeakerId(requireNonBlankString(obj, "id", ctx))
            if (!seenIds.add(id)) {
                throw FileTtsPluginException("speakers 存在重复音色 ID '$id'")
            }
            val name = requireNonBlankString(obj, "name", ctx)
            val param = optionalString(obj, "param", ctx)
            val groupName = optionalString(obj, "groupName", ctx)
            val gender = optionalInt(obj, "gender", ctx, TtsSpeakerDescriptor.GENDER_UNKNOWN)
            if (gender !in 0..3) {
                throw FileTtsPluginException("$ctx.gender ($gender) 超出范围 0..3")
            }
            val locale = optionalString(obj, "locale", ctx).ifBlank { "zh-CN" }
            val sampleRate = optionalInt(obj, "sampleRate", ctx, 24_000)
            if (sampleRate !in 8_000..192_000) {
                throw FileTtsPluginException("$ctx.sampleRate ($sampleRate) 超出范围 8000..192000")
            }
            val defaultSpeed = optionalFloat(obj, "defaultSpeed", ctx, 1.0f)
            if (defaultSpeed !in 0.25f..3.0f) {
                throw FileTtsPluginException("$ctx.defaultSpeed ($defaultSpeed) 超出允许范围 0.25..3.0")
            }
            val defaultPitch = optionalFloat(obj, "defaultPitch", ctx, 1.0f)
            if (defaultPitch !in 0.25f..3.0f) {
                throw FileTtsPluginException("$ctx.defaultPitch ($defaultPitch) 超出允许范围 0.25..3.0")
            }
            val defaultVolume = optionalFloat(obj, "defaultVolume", ctx, 1.0f)
            if (defaultVolume !in 0.1f..3.0f) {
                throw FileTtsPluginException("$ctx.defaultVolume ($defaultVolume) 超出允许范围 0.1..3.0")
            }
            val description = optionalString(obj, "description", ctx)
            val tags = parseStringArray(obj.entries["tags"], "$ctx.tags")
            val styles = parseStyles(obj.entries["styles"], "$ctx.styles")
            result.add(
                FileTtsSpeakerSpec(
                    id, name, param, groupName, gender, locale, sampleRate,
                    defaultSpeed, defaultPitch, defaultVolume, description, tags, styles
                )
            )
        }
        return result
    }

    private fun parseStyles(raw: StrictJsonValue?, ctx: String): List<TtsVoiceStyle> {
        if (raw == null || raw is StrictJsonValue.NullValue) return emptyList()
        val arr = raw as? StrictJsonValue.ArrayValue
            ?: throw FileTtsPluginException("$ctx 必须是数组")
        val seen = HashSet<String>()
        return arr.items.mapIndexed { idx, item ->
            val styleCtx = "$ctx[$idx]"
            val obj = item as? StrictJsonValue.ObjectValue
                ?: throw FileTtsPluginException("$styleCtx 必须是对象")
            rejectUnknownKeys(obj, STYLE_KEYS, styleCtx)
            val code = requireNonBlankString(obj, "code", styleCtx)
            val name = requireNonBlankString(obj, "name", styleCtx)
            val paramKey = optionalString(obj, "paramKey", styleCtx).ifBlank { "style" }
            if (!seen.add(code)) {
                throw FileTtsPluginException("$ctx 存在重复风格 code '$code'")
            }
            TtsVoiceStyle(code, name, paramKey)
        }
    }

    private fun parseRequest(
        obj: StrictJsonValue.ObjectValue,
        allowedTargets: List<FileTtsAllowedTarget>,
        configByKey: Map<String, FileTtsConfigFieldSpec>
    ): FileTtsRequestSpec {
        rejectUnknownKeys(obj, REQUEST_KEYS, "request")
        val methodRaw = requireNonBlankString(obj, "method", "request").uppercase()
        val method = when (methodRaw) {
            "GET" -> FileTtsHttpMethod.GET
            "POST" -> FileTtsHttpMethod.POST
            else -> throw FileTtsPluginException("request.method '$methodRaw' 不受支持，仅支持 GET / POST")
        }

        val urlRaw = requireNonBlankString(obj, "url", "request")
        if (urlRaw.contains('\\') || urlRaw.any { it.code < 0x20 || it.code == 0x7F }) {
            throw FileTtsPluginException("request.url 不允许反斜线或控制字符")
        }
        if (urlRaw.contains("{{") || urlRaw.contains("}}")) {
            throw FileTtsPluginException("request.url 必须为固定 HTTPS 地址，禁止使用模板占位符改写协议或主机")
        }
        if (urlRaw.contains('#')) {
            throw FileTtsPluginException("request.url 不允许包含 fragment (#)")
        }
        val parsedUrl = urlRaw.toHttpUrlOrNull()
            ?: throw FileTtsPluginException("request.url 不是有效 URL：'$urlRaw'")
        if (parsedUrl.scheme != "https") {
            throw FileTtsPluginException("request.url 仅允许 https 协议：'$urlRaw'")
        }
        if (parsedUrl.username.isNotEmpty() || parsedUrl.password.isNotEmpty() ||
            urlRaw.substringAfter("://").substringBefore('/').contains('@')
        ) {
            throw FileTtsPluginException("request.url 禁止包含 userinfo (@)")
        }
        val requestOrigin = FileTtsOrigin.fromHttpUrl(parsedUrl)
        val matchedTarget = allowedTargets.firstOrNull {
            it.targetOrigin == requestOrigin
        } ?: throw FileTtsPluginException(
            "request.url 目标 '${requestOrigin.displayUri}' 未在 network.allowedTargets 中授权"
        )
        if (parsedUrl.query != null) {
            throw FileTtsPluginException("request.url 请勿内嵌查询字符串，请改用结构化 request.query")
        }

        val connectTimeoutMs = optionalInt(obj, "connectTimeoutMs", "request", DEFAULT_CONNECT_TIMEOUT_MS)
        if (connectTimeoutMs !in 1_000..60_000) {
            throw FileTtsPluginException("request.connectTimeoutMs ($connectTimeoutMs) 超出允许范围 1000..60000")
        }
        val readTimeoutMs = optionalInt(obj, "readTimeoutMs", "request", DEFAULT_READ_TIMEOUT_MS)
        if (readTimeoutMs !in 1_000..120_000) {
            throw FileTtsPluginException("request.readTimeoutMs ($readTimeoutMs) 超出允许范围 1000..120000")
        }

        val headers = parseHeaders(obj.entries["headers"], configByKey)
        val query = parseQuery(obj.entries["query"], configByKey)
        val rawBody = obj.entries["jsonBody"]

        val jsonBody = when (method) {
            FileTtsHttpMethod.GET -> {
                if (rawBody != null && rawBody !is StrictJsonValue.NullValue) {
                    throw FileTtsPluginException("GET 请求不得声明 request.jsonBody")
                }
                null
            }
            FileTtsHttpMethod.POST -> {
                if (rawBody == null || rawBody is StrictJsonValue.NullValue) {
                    throw FileTtsPluginException("POST 请求必须声明结构化 request.jsonBody")
                }
                compileJsonNode(rawBody, configByKey, "request.jsonBody", allowSecrets = false)
            }
        }

        return FileTtsRequestSpec(
            method = method,
            url = parsedUrl.toString(),
            normalizedHost = matchedTarget.host,
            normalizedPort = matchedTarget.port,
            connectTimeoutMs = connectTimeoutMs,
            readTimeoutMs = readTimeoutMs,
            headers = headers,
            query = query,
            jsonBody = jsonBody
        )
    }

    private fun parseHeaders(
        raw: StrictJsonValue?,
        configByKey: Map<String, FileTtsConfigFieldSpec>
    ): Map<String, CompiledTemplate> {
        if (raw == null || raw is StrictJsonValue.NullValue) return emptyMap()
        val obj = raw as? StrictJsonValue.ObjectValue
            ?: throw FileTtsPluginException("request.headers 必须是 JSON 对象")
        val seenLower = HashSet<String>()
        val result = LinkedHashMap<String, CompiledTemplate>(obj.entries.size)
        for ((name, value) in obj.entries) {
            if (!HEADER_NAME_REGEX.matches(name)) {
                throw FileTtsPluginException("request.headers 包含非法请求头名称：'$name'")
            }
            val lower = name.lowercase()
            if (lower in FORBIDDEN_HEADERS) {
                throw FileTtsPluginException("request.headers 禁止覆盖受控请求头：'$name'")
            }
            if (!seenLower.add(lower)) {
                throw FileTtsPluginException("request.headers 存在大小写冲突的重复头：'$name'")
            }
            val strVal = (value as? StrictJsonValue.StringValue)?.value
                ?: throw FileTtsPluginException("request.headers['$name'] 必须是字符串")
            if (strVal.any { !isValidHeaderValueChar(it) }) {
                throw FileTtsPluginException("request.headers['$name'] 包含非法请求头字符（仅允许可见 ASCII 与制表符）")
            }
            val compiled = compileTemplate(strVal, configByKey, "request.headers['$name']", allowSecrets = true)
            for (seg in compiled.segments) {
                if (seg is TemplateSegment.Literal && seg.text.any { !isValidHeaderValueChar(it) }) {
                    throw FileTtsPluginException("request.headers['$name'] 静态值包含非法请求头字符")
                }
            }
            if (lower == "content-type") {
                if (compiled.segments.any { it is TemplateSegment.Variable }) {
                    throw FileTtsPluginException("request.headers['Content-Type'] 禁止使用模板占位符或凭据引用")
                }
                if (!isAllowedStaticJsonContentType(strVal)) {
                    throw FileTtsPluginException(
                        "request.headers['Content-Type'] 仅允许静态 JSON 类型（application/json 或 application/json; charset=utf-8）"
                    )
                }
            }
            result[name] = compiled
        }
        return result
    }

    private fun parseQuery(
        raw: StrictJsonValue?,
        configByKey: Map<String, FileTtsConfigFieldSpec>
    ): Map<String, CompiledTemplate> {
        if (raw == null || raw is StrictJsonValue.NullValue) return emptyMap()
        val obj = raw as? StrictJsonValue.ObjectValue
            ?: throw FileTtsPluginException("request.query 必须是 JSON 对象")
        val result = LinkedHashMap<String, CompiledTemplate>(obj.entries.size)
        for ((key, value) in obj.entries) {
            if (!QUERY_KEY_REGEX.matches(key)) {
                throw FileTtsPluginException("request.query 包含非法参数名：'$key'")
            }
            val strVal = (value as? StrictJsonValue.StringValue)?.value
                ?: throw FileTtsPluginException("request.query['$key'] 必须是字符串模板")
            result[key] = compileTemplate(strVal, configByKey, "request.query['$key']", allowSecrets = false)
        }
        return result
    }

    private fun compileJsonNode(
        node: StrictJsonValue,
        configByKey: Map<String, FileTtsConfigFieldSpec>,
        ctx: String,
        allowSecrets: Boolean
    ): JsonTemplateNode = when (node) {
        is StrictJsonValue.NullValue -> JsonTemplateNode.NullNode
        is StrictJsonValue.BooleanValue -> JsonTemplateNode.BoolNode(node.value)
        is StrictJsonValue.NumberValue -> JsonTemplateNode.NumberNode(node.raw)
        is StrictJsonValue.StringValue -> JsonTemplateNode.StringNode(
            compileTemplate(node.value, configByKey, ctx, allowSecrets)
        )
        is StrictJsonValue.ArrayValue -> JsonTemplateNode.ArrayNode(
            node.items.mapIndexed { idx, item ->
                compileJsonNode(item, configByKey, "$ctx[$idx]", allowSecrets)
            }
        )
        is StrictJsonValue.ObjectValue -> JsonTemplateNode.ObjectNode(
            LinkedHashMap<String, JsonTemplateNode>(node.entries.size).also { out ->
                for ((k, v) in node.entries) {
                    out[k] = compileJsonNode(v, configByKey, "$ctx.$k", allowSecrets)
                }
            }
        )
    }

    internal fun compileTemplate(
        raw: String,
        configByKey: Map<String, FileTtsConfigFieldSpec>,
        ctx: String,
        allowSecrets: Boolean
    ): CompiledTemplate {
        val segments = ArrayList<TemplateSegment>()
        var cursor = 0
        while (cursor < raw.length) {
            val openIdx = raw.indexOf("{{", cursor)
            val strayClose = raw.indexOf("}}", cursor)
            if (strayClose >= 0 && (openIdx < 0 || strayClose < openIdx)) {
                throw FileTtsPluginException("$ctx 包含未匹配的 '}}'")
            }
            if (openIdx < 0) {
                segments.add(TemplateSegment.Literal(raw.substring(cursor)))
                break
            }
            if (openIdx > cursor) {
                segments.add(TemplateSegment.Literal(raw.substring(cursor, openIdx)))
            }
            val closeIdx = raw.indexOf("}}", openIdx + 2)
            if (closeIdx < 0) {
                throw FileTtsPluginException("$ctx 包含未闭合的 '{{'")
            }
            val token = raw.substring(openIdx + 2, closeIdx).trim()
            if (token.isEmpty()) {
                throw FileTtsPluginException("$ctx 包含空占位符 '{{}}'")
            }
            if (token.contains("{{") || token.contains("}}")) {
                throw FileTtsPluginException("$ctx 不支持嵌套占位符：'{{$token}}'")
            }
            val ref = resolveTemplateVar(token, configByKey, ctx, allowSecrets)
            segments.add(TemplateSegment.Variable(ref))
            cursor = closeIdx + 2
        }
        return CompiledTemplate(raw, segments)
    }

    private fun resolveTemplateVar(
        token: String,
        configByKey: Map<String, FileTtsConfigFieldSpec>,
        ctx: String,
        allowSecrets: Boolean
    ): TemplateVarRef = when (token) {
        "request.text" -> TemplateVarRef.RequestText
        "request.speed" -> TemplateVarRef.RequestSpeed
        "request.pitch" -> TemplateVarRef.RequestPitch
        "request.volume" -> TemplateVarRef.RequestVolume
        "request.locale" -> TemplateVarRef.RequestLocale
        "request.emotion" -> TemplateVarRef.RequestEmotion
        "speaker.id" -> TemplateVarRef.SpeakerId
        "speaker.param" -> TemplateVarRef.SpeakerParam
        "speaker.name" -> TemplateVarRef.SpeakerName
        "speaker.locale" -> TemplateVarRef.SpeakerLocale
        else -> {
            if (!token.startsWith("config.")) {
                throw FileTtsPluginException(
                    "$ctx 引用了未授权或未知的模板变量 '$token'（禁止访问 extendParams/角色/书名等非白名单字段）"
                )
            }
            val key = token.removePrefix("config.")
            val spec = configByKey[key]
                ?: throw FileTtsPluginException("$ctx 引用了未在 configFields 声明的配置项 '$key'")
            if (spec.type == TtsConfigInputType.SECRET && !allowSecrets) {
                throw FileTtsPluginException(
                    "$ctx: 凭据配置项 '$key' 仅允许在 request.headers 中引用，禁止放入 URL、查询参数或请求体"
                )
            }
            TemplateVarRef.Config(key, spec.type)
        }
    }

    private fun parseResponse(obj: StrictJsonValue.ObjectValue): FileTtsResponseSpec {
        rejectUnknownKeys(obj, RESPONSE_KEYS, "response")
        val rawFormat = requireNonBlankString(obj, "format", "response")
            .substringBefore(';')
            .trim()
            .lowercase()
        val mime = when (rawFormat) {
            "audio/wav", "audio/x-wav", "audio/wave" -> "audio/wav"
            else -> throw FileTtsPluginException(
                "response.format '$rawFormat' 在 G2 首版暂未支持；仅支持可严格校验的 PCM16 WAV（audio/wav）"
            )
        }
        val maxBytes = optionalInt(obj, "maxBytes", "response", DEFAULT_RESPONSE_MAX_BYTES)
        if (maxBytes !in MIN_RESPONSE_BYTES..HARD_RESPONSE_MAX_BYTES) {
            throw FileTtsPluginException(
                "response.maxBytes ($maxBytes) 超出允许范围 $MIN_RESPONSE_BYTES..$HARD_RESPONSE_MAX_BYTES"
            )
        }
        return FileTtsResponseSpec(mime, maxBytes)
    }

    private fun rejectUnknownKeys(obj: StrictJsonValue.ObjectValue, allowed: Set<String>, ctx: String) {
        for (key in obj.entries.keys) {
            if (key !in allowed) {
                throw FileTtsPluginException("$ctx 包含未识别或禁止的字段：'$key'")
            }
        }
    }

    private fun requireNonBlankString(obj: StrictJsonValue.ObjectValue, key: String, ctx: String): String {
        val raw = obj.entries[key]
            ?: throw FileTtsPluginException("$ctx 缺少必填字段 '$key'")
        val str = (raw as? StrictJsonValue.StringValue)?.value?.trim()
            ?: throw FileTtsPluginException("$ctx.$key 必须是字符串")
        if (str.isEmpty()) throw FileTtsPluginException("$ctx.$key 不能为空")
        return str
    }

    private fun optionalString(obj: StrictJsonValue.ObjectValue, key: String, ctx: String): String {
        val raw = obj.entries[key] ?: return ""
        if (raw is StrictJsonValue.NullValue) return ""
        return (raw as? StrictJsonValue.StringValue)?.value
            ?: throw FileTtsPluginException("$ctx.$key 必须是字符串")
    }

    private fun optionalBoolean(obj: StrictJsonValue.ObjectValue, key: String, ctx: String, defaultVal: Boolean): Boolean {
        val raw = obj.entries[key] ?: return defaultVal
        return (raw as? StrictJsonValue.BooleanValue)?.value
            ?: throw FileTtsPluginException("$ctx.$key 必须是布尔值")
    }

    private fun optionalInt(obj: StrictJsonValue.ObjectValue, key: String, ctx: String, defaultVal: Int): Int {
        val raw = obj.entries[key] ?: return defaultVal
        val num = (raw as? StrictJsonValue.NumberValue)?.raw
            ?: throw FileTtsPluginException("$ctx.$key 必须是整数")
        return num.toIntOrNull()
            ?: throw FileTtsPluginException("$ctx.$key '$num' 不是有效整数")
    }

    private fun optionalFloat(obj: StrictJsonValue.ObjectValue, key: String, ctx: String, defaultVal: Float): Float {
        val raw = obj.entries[key] ?: return defaultVal
        val num = (raw as? StrictJsonValue.NumberValue)?.raw
            ?: throw FileTtsPluginException("$ctx.$key 必须是数字")
        val value = num.toFloatOrNull()
        if (value == null || !value.isFinite()) {
            throw FileTtsPluginException("$ctx.$key '$num' 不是有效有限数值")
        }
        return value
    }

    private fun requireObject(obj: StrictJsonValue.ObjectValue, key: String, ctx: String): StrictJsonValue.ObjectValue {
        val raw = obj.entries[key] ?: throw FileTtsPluginException("$ctx 缺少必填对象 '$key'")
        return raw as? StrictJsonValue.ObjectValue
            ?: throw FileTtsPluginException("$ctx.$key 必须是 JSON 对象")
    }

    private fun requireArray(obj: StrictJsonValue.ObjectValue, key: String, ctx: String): StrictJsonValue.ArrayValue {
        val raw = obj.entries[key] ?: throw FileTtsPluginException("$ctx 缺少必填数组 '$key'")
        return raw as? StrictJsonValue.ArrayValue
            ?: throw FileTtsPluginException("$ctx.$key 必须是 JSON 数组")
    }

    internal fun isValidHeaderValueChar(ch: Char): Boolean =
        ch == '\t' || ch in '\u0020'..'\u007E'

    private fun isAllowedStaticJsonContentType(raw: String): Boolean {
        val parts = raw.split(';')
        if (parts.isEmpty() || parts.size > 2) return false
        if (parts[0].trim().lowercase() != "application/json") return false
        if (parts.size == 1) return true
        val param = parts[1].trim()
        val eq = param.indexOf('=')
        if (eq <= 0) return false
        val key = param.substring(0, eq).trim().lowercase()
        val value = param.substring(eq + 1).trim().trim('"').lowercase()
        return key == "charset" && value == "utf-8"
    }

    private fun parseStringArray(raw: StrictJsonValue?, ctx: String): List<String> {
        if (raw == null || raw is StrictJsonValue.NullValue) return emptyList()
        val arr = raw as? StrictJsonValue.ArrayValue
            ?: throw FileTtsPluginException("$ctx 必须是字符串数组")
        return arr.items.mapIndexed { idx, item ->
            (item as? StrictJsonValue.StringValue)?.value?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: throw FileTtsPluginException("$ctx[$idx] 必须是非空字符串")
        }
    }
}
