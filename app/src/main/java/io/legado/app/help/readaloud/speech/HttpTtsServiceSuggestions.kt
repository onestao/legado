package io.legado.app.help.readaloud.speech

import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import io.legado.app.data.entities.HttpTTS
import java.io.StringReader
import java.net.URI
import java.util.Locale

/** A presentation-only suggestion. No request parameter, source name or credential is exposed. */
data class HttpTtsServiceSuggestion(
    val suggestedName: String,
    val sourceIds: List<Long>,
    val reason: String
)

/**
 * Compares the static structure of already imported HTTP TTS rules, without evaluating JavaScript,
 * resolving names, making requests, or changing sources. A match is NOT request equivalence:
 * different literal values may represent different voices, models, accounts or other settings.
 *
 * Dynamic endpoints, arbitrary scripts, malformed/opaque rules and ambiguous transport options are
 * intentionally left for manual grouping. Callers supply active sources only.
 */
object HttpTtsServiceSuggestions {

    private const val maxRuleLength = 65_536
    private const val markerPrefix = "__LEGADO_TTS_SHAPE_SLOT_"
    private val marker = Regex(markerPrefix + """\d+__""")
    private val wrappers = listOf(
        "encodeURIComponent", "encodeURI", "java.encodeURIComponent", "java.encodeURI",
        "String", "Number", "Math.round", "Math.floor", "Math.ceil"
    )
    private val variables = setOf(
        "speakText", "speakSpeed", "currentToneID", "currentSpeakerName",
        "currentEmotionName", "currentEmotionTag"
    )
    private val arithmeticToken = Regex("""speakSpeed|(?:[0-9]+(?:\.[0-9]*)?|\.[0-9]+)|[+*/%()-]""")
    private val joinedIdentifier = Regex("""[A-Za-z0-9_]\s+[A-Za-z0-9_]""")
    private val optionKeys = setOf("method", "body", "headers", "charset", "type", "retry", "origin")

    fun suggest(
        sources: List<HttpTTS>,
        groupMembership: Map<Long, String> = emptyMap()
    ): List<HttpTtsServiceSuggestion> {
        // Duplicate IDs are ambiguous, even if their visible names happen to agree.
        val idCounts = sources.groupingBy { it.id }.eachCount()
        val buckets = linkedMapOf<Signature, MutableList<Long>>()
        sources.asSequence()
            .filter { it.id != 0L && idCounts[it.id] == 1 && groupMembership[it.id].isNullOrBlank() }
            .sortedBy { it.id }
            .forEach { source ->
                val signature = runCatching { signature(source) }.getOrNull() ?: return@forEach
                buckets.getOrPut(signature) { mutableListOf() }.add(source.id)
            }
        return buckets.values.filter { it.size > 1 }.mapIndexed { index, ids ->
            HttpTtsServiceSuggestion(
                suggestedName = "HTTP 服务 ${index + 1}",
                sourceIds = ids.toList(),
                reason = "请求地址、方法及参数结构一致（仅整理显示，保留独立配置）"
            )
        }
    }

    private data class Signature(
        val scheme: String,
        val host: String,
        val port: Int,
        val path: String,
        val method: String,
        val query: Map<String, List<Shape>>,
        val body: Shape?,
        val sourceHeaders: Map<String, Shape>,
        val optionHeaders: Map<String, Shape>,
        val options: Map<String, Json>,
        val contentType: String,
        val cookieJar: Boolean
    )

    // Private structural values never become output or diagnostics.
    private data class Slot(val expression: String, val unquoted: Boolean)
    private data class Shape(
        val kind: String,
        val fragments: List<Any> = emptyList(),
        val hasSpeechText: Boolean = false
    )
    private data class Masked(val value: String, val slots: Map<String, Slot>)

    private fun signature(source: HttpTTS): Signature? {
        if (listOf(source.jsLib, source.loginUrl, source.loginUi, source.loginCheckJs)
                .any { !it.isNullOrBlank() }) return null
        val rule = source.url.trim()
        require(rule.length <= maxRuleLength)
        val (rawUrl, rawOptions) = splitRule(rule)
        val url = mask(rawUrl, json = false)
        val uri = URI(url.value)
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
        val host = uri.host?.lowercase(Locale.ROOT) ?: return null
        val path = uri.rawPath.orEmpty().ifEmpty { "/" }
        if (scheme !in setOf("http", "https") || uri.rawUserInfo != null || uri.rawFragment != null ||
            uri.rawAuthority.orEmpty().contains(markerPrefix) || path.contains(markerPrefix) ||
            uri.port != -1 && uri.port !in 1..65535) return null
        val port = if (uri.port != -1) uri.port else if (scheme == "https") 443 else 80
        val query = fields(uri.rawQuery.orEmpty(), url.slots)
        val options = rawOptions?.let { mask(it, json = true) }
        val optionValues = options?.let { parseJson(it.value) as? Json.Obj ?: return null }?.values.orEmpty()
        if (!optionKeys.containsAll(optionValues.keys)) return null
        val optionSlots = options?.slots.orEmpty()
        val methodValue = optionValues["method"]
        val method = when (methodValue) {
            null, Json.Nil -> "GET"
            is Json.Str -> methodValue.value.trim().uppercase(Locale.ROOT)
            else -> return null
        }
        if (method !in setOf("GET", "POST")) return null
        val body = optionValues["body"]?.takeUnless { it == Json.Nil }?.let { body(it, optionSlots) }
        if (method == "GET" && body != null) return null
        if (method == "POST" && body == null) return null
        if (!(query.values.flatten().any { it.hasSpeechText } || body?.hasSpeechText == true)) return null
        val optionHeaders = headerShapes(optionValues["headers"], optionSlots)
        val rawHeaders = source.header.orEmpty().trim()
        require(rawHeaders.length <= maxRuleLength)
        val sourceHeaders = if (rawHeaders.isEmpty()) emptyMap() else headerShapes(parseJson(rawHeaders), emptyMap())
        val extras = optionValues.filterKeys { it !in setOf("method", "headers", "body") }
        require(extras.values.all { it is Json.Str && !it.value.contains(markerPrefix) || it is Json.Num || it == Json.Nil })
        return Signature(
            scheme, host, port, path, method, query, body, sourceHeaders, optionHeaders,
            extras, source.contentType.orEmpty().trim(), source.enabledCookieJar == true
        )
    }

    /** Locate AnalyzeUrl's optional comma+JSON suffix, never inside an inline expression. */
    private fun splitRule(rule: String): Pair<String, String?> {
        var i = 0
        while (i < rule.length) {
            if (rule.startsWith("{{", i)) {
                val end = rule.indexOf("}}", i + 2)
                require(end >= 0)
                i = end + 2
                continue
            }
            if (rule[i] == ',') {
                var suffix = i + 1
                while (suffix < rule.length && rule[suffix].isWhitespace()) suffix++
                if (suffix < rule.length && rule[suffix] == '{') {
                    return rule.substring(0, i).trimEnd() to rule.substring(suffix)
                }
            }
            i++
        }
        return rule to null
    }

    /** Only recognize simple Legado speech expressions; do not interpret or execute JS. */
    private fun recognized(expression: String, depth: Int = 0): Boolean {
        if (depth > 6 || expression.length > 256) return false
        if (expression in variables) return true
        if (expression.contains("speakSpeed") && arithmetic(expression)) return true
        val wrapper = wrappers.firstOrNull { expression.startsWith("$it(") } ?: return false
        return expression.endsWith(")") &&
            recognized(expression.substring(wrapper.length + 1, expression.length - 1), depth + 1)
    }

    private fun arithmetic(expression: String): Boolean {
        var index = 0
        var nesting = 0
        var expectOperand = true
        for (match in arithmeticToken.findAll(expression)) {
            if (match.range.first != index) return false
            index = match.range.last + 1
            when (match.value) {
                "(" -> { if (!expectOperand) return false; nesting++ }
                ")" -> { if (expectOperand || nesting == 0) return false; nesting-- }
                "+", "-" -> if (!expectOperand) expectOperand = true
                "*", "/", "%" -> { if (expectOperand) return false; expectOperand = true }
                else -> { if (!expectOperand) return false; expectOperand = false }
            }
        }
        return index == expression.length && nesting == 0 && !expectOperand
    }

    private fun mask(value: String, json: Boolean): Masked {
        require(value.length <= maxRuleLength && !value.contains(markerPrefix) &&
            !value.contains("@js:", ignoreCase = true) && !value.contains("<js>", ignoreCase = true))
        val slots = linkedMapOf<String, Slot>()
        val result = StringBuilder()
        var inString = false
        var escaped = false
        var i = 0
        while (i < value.length) {
            if (value.startsWith("{{", i)) {
                require(!escaped && slots.size < 128)
                val end = value.indexOf("}}", i + 2)
                require(end >= 0)
                val rawExpression = value.substring(i + 2, end)
                require(!joinedIdentifier.containsMatchIn(rawExpression))
                val expression = rawExpression.filterNot(Char::isWhitespace)
                require(recognized(expression))
                val key = "$markerPrefix${slots.size}__"
                slots[key] = Slot(expression, json && !inString)
                if (json && !inString) result.append('"')
                result.append(key)
                if (json && !inString) result.append('"')
                i = end + 2
                continue
            }
            require(!value.startsWith("}}", i) || json) // legitimate nested JSON can end with }}
            val c = value[i++]
            result.append(c)
            if (json) {
                if (escaped) escaped = false
                else if (inString && c == '\\') escaped = true
                else if (c == '"') inString = !inString
            }
        }
        require(!inString && !escaped)
        return Masked(result.toString(), slots)
    }

    private fun scalar(value: String, slots: Map<String, Slot>): Shape {
        val fragments = mutableListOf<Any>()
        var last = 0
        var hasSpeechText = false
        for (match in marker.findAll(value)) {
            val slot = requireNotNull(slots[match.value])
            if (match.range.first > last) fragments.add("literal")
            fragments.add(slot)
            hasSpeechText = hasSpeechText || slot.expression.contains("speakText")
            last = match.range.last + 1
        }
        if (last < value.length || fragments.isEmpty()) fragments.add("literal")
        require(value.replace(marker, "").contains(markerPrefix).not())
        return Shape("text", fragments, hasSpeechText)
    }

    /** Preserve duplicate key count/order within each key; ordinary query key order is irrelevant. */
    private fun fields(raw: String, slots: Map<String, Slot>): Map<String, List<Shape>> {
        if (raw.isEmpty()) return emptyMap()
        val entries = raw.split('&')
        require(entries.size <= 256)
        return entries.map { part ->
            val split = part.split('=', limit = 2)
            val key = split.first()
            require(key.isNotBlank() && !key.contains(markerPrefix))
            key to if (split.size == 2) scalar(split[1], slots) else Shape("flag")
        }.groupBy({ it.first }, { it.second })
    }

    private sealed interface Json {
        data class Obj(val values: Map<String, Json>) : Json
        data class Arr(val values: List<Json>) : Json
        data class Str(val value: String) : Json
        data class Num(val value: String) : Json
        data class Bool(val value: Boolean) : Json
        data object Nil : Json
    }

    /** Strict JSON, explicitly reject duplicate keys and cap depth/node count. */
    private fun parseJson(raw: String): Json {
        require(raw.length <= maxRuleLength)
        JsonReader(StringReader(raw)).use { reader ->
            reader.strictness = Strictness.STRICT
            var nodes = 0
            fun read(depth: Int): Json {
                require(depth <= 20 && ++nodes <= 2048)
                return when (reader.peek()) {
                    JsonToken.BEGIN_OBJECT -> {
                        reader.beginObject()
                        val entries = linkedMapOf<String, Json>()
                        while (reader.hasNext()) {
                            val name = reader.nextName()
                            require(!entries.containsKey(name) && !name.contains(markerPrefix))
                            entries[name] = read(depth + 1)
                        }
                        reader.endObject()
                        Json.Obj(entries)
                    }
                    JsonToken.BEGIN_ARRAY -> {
                        reader.beginArray()
                        val children = mutableListOf<Json>()
                        while (reader.hasNext()) children.add(read(depth + 1))
                        reader.endArray()
                        Json.Arr(children)
                    }
                    JsonToken.STRING -> Json.Str(reader.nextString())
                    JsonToken.NUMBER -> Json.Num(reader.nextString())
                    JsonToken.BOOLEAN -> Json.Bool(reader.nextBoolean())
                    JsonToken.NULL -> { reader.nextNull(); Json.Nil }
                    else -> error("Invalid JSON")
                }
            }
            val parsed = read(0)
            require(reader.peek() == JsonToken.END_DOCUMENT)
            return parsed
        }
    }

    private fun jsonShape(value: Json, slots: Map<String, Slot>): Shape = when (value) {
        is Json.Str -> scalar(value.value, slots)
        is Json.Num -> Shape("number")
        is Json.Bool -> Shape("boolean")
        Json.Nil -> Shape("null")
        is Json.Obj -> {
            val children = value.values.mapValues { jsonShape(it.value, slots) }
            Shape("object", listOf(children), children.values.any { it.hasSpeechText })
        }
        is Json.Arr -> {
            val children = value.values.map { jsonShape(it, slots) }
            Shape("array", children, children.any { it.hasSpeechText })
        }
    }

    private fun body(value: Json, slots: Map<String, Slot>): Shape {
        return when (value) {
            is Json.Obj, is Json.Arr -> jsonShape(value, slots)
            is Json.Str -> {
                val text = value.value.trim()
                when {
                    text.startsWith("{") || text.startsWith("[") -> {
                        val parsed = parseJson(text)
                        require(parsed is Json.Obj || parsed is Json.Arr)
                        jsonShape(parsed, slots)
                    }
                    text.contains('=') -> {
                        val form = fields(text, slots)
                        require(form.values.flatten().none { it.kind == "flag" })
                        Shape("form", listOf(form), form.values.flatten().any { it.hasSpeechText })
                    }
                    else -> {
                        val raw = scalar(text, slots)
                        require(raw.fragments.size == 1 && raw.fragments.first() is Slot)
                        Shape("raw", listOf(raw), raw.hasSpeechText)
                    }
                }
            }
            else -> error("Unsupported request body")
        }
    }

    private fun headerShapes(value: Json?, slots: Map<String, Slot>): Map<String, Shape> {
        if (value == null || value == Json.Nil) return emptyMap()
        val headers = when (value) {
            is Json.Obj -> value
            is Json.Str -> parseJson(value.value) as? Json.Obj ?: error("Invalid headers")
            else -> error("Invalid headers")
        }
        val shapes = linkedMapOf<String, Shape>()
        for ((name, entry) in headers.values) {
            val key = name.lowercase(Locale.ROOT)
            require(key.isNotBlank() && key != "proxy" && !shapes.containsKey(key))
            val text = (entry as? Json.Str)?.value ?: error("Invalid header")
            require(!text.contains("{{") && !text.contains("@js:", ignoreCase = true))
            // Content-Type selects a transport representation and is not merely a voice value.
            // Compare it privately; authorization values and other literals stay opaque.
            shapes[key] = if (key == "content-type") {
                require(!text.contains(markerPrefix))
                Shape("content-type", listOf(text.trim().lowercase(Locale.ROOT)))
            } else scalar(text, slots)
        }
        return shapes
    }
}
