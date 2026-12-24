package io.legado.app.help.readaloud.plugin

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import io.legado.tts.plugin.api.TtsVoiceStyle

/**
 * Pure-Kotlin safe subset YAML parser for MultiTTS `engines.yaml` and `config.yaml`.
 * Strips SnakeYAML Java class tags (e.g. `!!org.nobody.multitts.tts.speaker.Speaker`) and never
 * performs reflective instantiation.
 */
object MultiTtsYamlParser {

    fun parseRootMap(yamlText: String): Map<String, Any?> {
        val cleaned = yamlText.removePrefix("\uFEFF")
        val lines = cleaned.replace("\r\n", "\n").replace("\r", "\n").split('\n')
        val result = LinkedHashMap<String, Any?>()
        var i = 0
        while (i < lines.size) {
            val raw = lines[i]
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed == "---" || trimmed == "...") {
                i++
                continue
            }
            // Skip document-level type tag line such as `!!org.nobody.multitts.tts.engine.EngineConfig`
            if (trimmed.startsWith("!!") && !trimmed.contains(':')) {
                i++
                continue
            }
            val indent = leadingSpaces(raw)
            val parsed = parseKeyValue(trimmed) ?: run {
                i++
                continue
            }
            val key = parsed.first
            val valuePart = stripClassTag(parsed.second).trim()
            if (isBlockScalarIndicator(valuePart)) {
                val (blockText, nextIdx) = readBlockScalar(lines, i + 1, indent, valuePart)
                result[key] = blockText
                i = nextIdx
            } else if (isUnclosedQuotedScalar(valuePart)) {
                val (joined, nextIdx) = readMultilineQuotedScalar(lines, i, valuePart)
                result[key] = parseScalar(joined)
                i = nextIdx
            } else if (valuePart.isEmpty()) {
                val nextIdx = skipBlankAndComments(lines, i + 1)
                if (nextIdx >= lines.size) {
                    result[key] = null
                    i = nextIdx
                } else {
                    val nextRaw = lines[nextIdx]
                    val nextTrim = nextRaw.trim()
                    val nextIndent = leadingSpaces(nextRaw)
                    if (nextIndent >= indent && nextTrim.startsWith("-")) {
                        val (list, afterList) = parseListOfMaps(lines, nextIdx, nextIndent)
                        result[key] = list
                        i = afterList
                    } else if (nextIndent > indent) {
                        val (nestedMap, afterMap) = parseMapBlock(lines, nextIdx, nextIndent)
                        result[key] = nestedMap
                        i = afterMap
                    } else {
                        result[key] = null
                        i = nextIdx
                    }
                }
            } else {
                result[key] = parseScalar(valuePart)
                i++
            }
        }
        return result
    }

    fun parseExtendUiStyles(extendUiJson: String?): List<TtsVoiceStyle> {
        val raw = extendUiJson?.trim().orEmpty()
        if (raw.isEmpty() || raw == "null") return emptyList()
        return try {
            val root = JsonParser.parseString(raw)
            if (!root.isJsonArray) return emptyList()
            val out = ArrayList<TtsVoiceStyle>()
            for (elem in root.asJsonArray) {
                if (!elem.isJsonObject) continue
                val obj = elem.asJsonObject
                val codeElem = obj.get("code")
                val paramKey = if (codeElem != null && codeElem.isJsonPrimitive) {
                    codeElem.asString.trim().ifBlank { "style" }
                } else {
                    "style"
                }
                val defaultElem = obj.get("value")
                val defaultCode = if (defaultElem != null && defaultElem.isJsonPrimitive) {
                    defaultElem.asString.trim()
                } else {
                    ""
                }
                val candElem = obj.get("candidate")
                if (candElem == null || !candElem.isJsonObject) continue
                val groupStyles = ArrayList<TtsVoiceStyle>()
                for ((code, labelElem) in candElem.asJsonObject.entrySet()) {
                    val label = if (labelElem != null && labelElem.isJsonPrimitive) {
                        labelElem.asString.trim()
                    } else {
                        ""
                    }
                    if (code.isNotBlank() && label.isNotBlank()) {
                        groupStyles.add(TtsVoiceStyle(code = code, name = label, paramKey = paramKey))
                    }
                }
                if (defaultCode.isNotEmpty()) {
                    val defaultIdx = groupStyles.indexOfFirst { it.code == defaultCode }
                    if (defaultIdx > 0) {
                        val defaultStyle = groupStyles.removeAt(defaultIdx)
                        groupStyles.add(0, defaultStyle)
                    }
                }
                out.addAll(groupStyles)
            }
            out
        } catch (_: Throwable) {
            emptyList()
        }
    }

    fun parseExtendUiDefaults(extendUiJson: String?): Map<String, String> {
        val raw = extendUiJson?.trim().orEmpty()
        if (raw.isEmpty() || raw == "null") return emptyMap()
        return try {
            val root = JsonParser.parseString(raw)
            if (!root.isJsonArray) return emptyMap()
            val out = LinkedHashMap<String, String>()
            for (elem in root.asJsonArray) {
                if (!elem.isJsonObject) continue
                val obj = elem.asJsonObject
                val code = obj.get("code")?.takeIf { it.isJsonPrimitive }?.asString?.trim().orEmpty()
                val value = obj.get("value")?.takeIf { it.isJsonPrimitive }?.asString?.trim().orEmpty()
                if (code.isNotEmpty() && value.isNotEmpty()) {
                    out[code] = value
                }
            }
            out
        } catch (_: Throwable) {
            emptyMap()
        }
    }

    fun encodeExtendDefaultsJson(defaults: Map<String, String>): String {
        if (defaults.isEmpty()) return ""
        return JsonObject().apply {
            defaults.forEach { (k, v) ->
                if (k.isNotBlank() && v.isNotBlank()) {
                    addProperty(k, v)
                }
            }
        }.toString()
    }

    fun parseExtendDefaultsJson(json: String?): Map<String, String> {
        val raw = json?.trim().orEmpty()
        if (raw.isEmpty() || raw == "{}" || raw == "null") return emptyMap()
        return runCatching {
            val root = JsonParser.parseString(raw)
            if (!root.isJsonObject) return emptyMap()
            val map = LinkedHashMap<String, String>()
            for ((k, v) in root.asJsonObject.entrySet()) {
                if (v != null && v.isJsonPrimitive && k.isNotBlank()) {
                    map[k] = v.asString
                }
            }
            map
        }.getOrDefault(emptyMap())
    }

    private fun parseListOfMaps(
        lines: List<String>,
        startIndex: Int,
        listIndent: Int
    ): Pair<List<Map<String, Any?>>, Int> {
        val items = ArrayList<Map<String, Any?>>()
        var i = startIndex
        while (i < lines.size) {
            val raw = lines[i]
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                i++
                continue
            }
            if (trimmed == "---" || trimmed == "...") {
                i++
                break
            }
            val indent = leadingSpaces(raw)
            if (indent < listIndent) break
            if (indent == listIndent && !trimmed.startsWith("-")) break
            if (!trimmed.startsWith("-")) {
                i++
                continue
            }
            val itemMap = LinkedHashMap<String, Any?>()
            var rest = trimmed.substring(1).trimStart()
            val itemKeyIndent = indent + 2
            rest = stripClassTag(rest).trim()
            if (rest.isNotEmpty()) {
                val kv = parseKeyValue(rest)
                if (kv != null) {
                    val valuePart = stripClassTag(kv.second).trim()
                    if (isBlockScalarIndicator(valuePart)) {
                        val (block, nextIdx) = readBlockScalar(lines, i + 1, itemKeyIndent, valuePart)
                        itemMap[kv.first] = block
                        i = nextIdx
                    } else if (isUnclosedQuotedScalar(valuePart)) {
                        val (joined, nextIdx) = readMultilineQuotedScalar(lines, i, valuePart)
                        itemMap[kv.first] = parseScalar(joined)
                        i = nextIdx
                    } else {
                        itemMap[kv.first] = if (valuePart.isEmpty()) null else parseScalar(valuePart)
                        i++
                    }
                } else {
                    i++
                }
            } else {
                i++
            }
            while (i < lines.size) {
                val mRaw = lines[i]
                val mTrim = mRaw.trim()
                if (mTrim.isEmpty() || mTrim.startsWith("#")) {
                    i++
                    continue
                }
                if (mTrim == "---" || mTrim == "...") break
                val mIndent = leadingSpaces(mRaw)
                if (mIndent < itemKeyIndent) break
                if (mIndent == listIndent && mTrim.startsWith("-")) break
                val kv = parseKeyValue(mTrim) ?: run {
                    i++
                    continue
                }
                val key = kv.first
                val valPart = stripClassTag(kv.second).trim()
                if (isBlockScalarIndicator(valPart)) {
                    val (block, nextIdx) = readBlockScalar(lines, i + 1, mIndent, valPart)
                    itemMap[key] = block
                    i = nextIdx
                } else if (isUnclosedQuotedScalar(valPart)) {
                    val (joined, nextIdx) = readMultilineQuotedScalar(lines, i, valPart)
                    itemMap[key] = parseScalar(joined)
                    i = nextIdx
                } else if (valPart.isEmpty()) {
                    val nextIdx = skipBlankAndComments(lines, i + 1)
                    if (nextIdx < lines.size && leadingSpaces(lines[nextIdx]) > mIndent) {
                        val (nested, afterNested) = parseMapBlock(lines, nextIdx, leadingSpaces(lines[nextIdx]))
                        itemMap[key] = nested
                        i = afterNested
                    } else {
                        itemMap[key] = null
                        i = nextIdx
                    }
                } else {
                    itemMap[key] = parseScalar(valPart)
                    i++
                }
            }
            if (itemMap.isNotEmpty()) {
                items.add(itemMap)
            }
        }
        return items to i
    }

    private fun parseMapBlock(
        lines: List<String>,
        startIndex: Int,
        mapIndent: Int
    ): Pair<Map<String, Any?>, Int> {
        val map = LinkedHashMap<String, Any?>()
        var i = startIndex
        while (i < lines.size) {
            val raw = lines[i]
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                i++
                continue
            }
            val indent = leadingSpaces(raw)
            if (indent < mapIndent) break
            if (indent > mapIndent) {
                i++
                continue
            }
            val kv = parseKeyValue(trimmed) ?: run {
                i++
                continue
            }
            val valPart = stripClassTag(kv.second).trim()
            if (isBlockScalarIndicator(valPart)) {
                val (block, nextIdx) = readBlockScalar(lines, i + 1, indent, valPart)
                map[kv.first] = block
                i = nextIdx
            } else if (isUnclosedQuotedScalar(valPart)) {
                val (joined, nextIdx) = readMultilineQuotedScalar(lines, i, valPart)
                map[kv.first] = parseScalar(joined)
                i = nextIdx
            } else {
                map[kv.first] = if (valPart.isEmpty()) null else parseScalar(valPart)
                i++
            }
        }
        return map to i
    }

    private fun isBlockScalarIndicator(value: String): Boolean {
        val core = stripInlineComment(value).trim()
        return BLOCK_SCALAR_REGEX.matches(core)
    }

    private fun isUnclosedQuotedScalar(value: String): Boolean {
        if (value.isEmpty()) return false
        val quote = value[0]
        if (quote != '\'' && quote != '"') return false
        return !hasClosingQuote(value, quote)
    }

    private fun hasClosingQuote(value: String, quote: Char): Boolean {
        var i = 1
        while (i < value.length) {
            val ch = value[i]
            if (quote == '"' && ch == '\\') {
                i += 2
                continue
            }
            if (quote == '\'' && ch == '\'' && i + 1 < value.length && value[i + 1] == '\'') {
                i += 2
                continue
            }
            if (ch == quote) {
                val tail = value.substring(i + 1).trim()
                return tail.isEmpty() || tail.startsWith("#")
            }
            i++
        }
        return false
    }

    private fun readMultilineQuotedScalar(
        lines: List<String>,
        startIndex: Int,
        firstPart: String
    ): Pair<String, Int> {
        val quote = firstPart[0]
        val sb = StringBuilder(firstPart)
        var i = startIndex + 1
        while (i < lines.size) {
            val nextLine = lines[i]
            val trimmedNext = nextLine.trim()
            if (trimmedNext.isEmpty()) {
                sb.append('\n')
            } else if (quote == '"' && sb.endsWith("\\") && !sb.endsWith("\\\\")) {
                // YAML double-quoted trailing backslash escapes the line break
                sb.setLength(sb.length - 1)
                sb.append(trimmedNext)
            } else {
                if (sb.isNotEmpty() && sb.last() != '\n') sb.append(' ')
                sb.append(trimmedNext)
            }
            i++
            if (hasClosingQuote(sb.toString(), quote)) {
                break
            }
        }
        return sb.toString() to i
    }

    private fun readBlockScalar(
        lines: List<String>,
        startIndex: Int,
        parentIndent: Int,
        indicator: String
    ): Pair<String, Int> {
        val core = stripInlineComment(indicator).trim()
        val folded = core.startsWith(">")
        val stripChomp = core.contains('-')
        val explicitIndent = core.firstOrNull { it in '1'..'9' }?.digitToIntOrNull()
        val blockLines = ArrayList<String>()
        var blockIndent = if (explicitIndent != null) parentIndent + explicitIndent else -1
        var i = startIndex
        while (i < lines.size) {
            val raw = lines[i]
            if (raw.trim().isEmpty()) {
                if (blockIndent >= 0) blockLines.add("")
                i++
                continue
            }
            val indent = leadingSpaces(raw)
            if (indent <= parentIndent) break
            if (blockIndent < 0) blockIndent = indent
            val sliceStart = blockIndent.coerceAtMost(raw.length)
            blockLines.add(raw.substring(sliceStart))
            i++
        }
        while (stripChomp && blockLines.isNotEmpty() && blockLines.last().isEmpty()) {
            blockLines.removeAt(blockLines.lastIndex)
        }
        val text = if (folded) {
            blockLines.joinToString(" ") { it.trim() }.trim()
        } else {
            blockLines.joinToString("\n")
        }
        return text to i
    }

    private val BLOCK_SCALAR_REGEX = Regex("^[|>](?:[1-9][-+]?|[-+]?[1-9]?)?$")

    private fun parseKeyValue(line: String): Pair<String, String>? {
        var inSingle = false
        var inDouble = false
        var escaped = false
        for (idx in line.indices) {
            val ch = line[idx]
            if (escaped) {
                escaped = false
                continue
            }
            if (inDouble && ch == '\\') {
                escaped = true
                continue
            }
            if (!inDouble && ch == '\'') {
                inSingle = !inSingle
                continue
            }
            if (!inSingle && ch == '"') {
                inDouble = !inDouble
                continue
            }
            if (!inSingle && !inDouble && ch == ':') {
                if (idx == line.lastIndex || line[idx + 1].isWhitespace()) {
                    val key = unquoteScalar(line.substring(0, idx).trim())
                    val value = if (idx == line.lastIndex) "" else line.substring(idx + 1)
                    return if (key.isNotEmpty()) key to value else null
                }
            }
        }
        return null
    }

    private fun stripClassTag(value: String): String {
        val trimmed = value.trimStart()
        if (!trimmed.startsWith("!!")) return value
        val spaceIdx = trimmed.indexOfFirst { it.isWhitespace() }
        return if (spaceIdx < 0) "" else trimmed.substring(spaceIdx + 1)
    }

    private fun parseScalar(raw: String): Any? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.startsWith("'")) {
            val end = findClosingQuoteIndex(trimmed, '\'')
            if (end > 0) {
                return trimmed.substring(1, end).replace("''", "'")
            }
        }
        if (trimmed.startsWith("\"")) {
            val end = findClosingQuoteIndex(trimmed, '"')
            if (end > 0) {
                return unescapeDoubleQuoted(trimmed.substring(1, end))
            }
        }
        // Strip trailing inline comment for unquoted values
        val unquoted = stripInlineComment(trimmed).trim()
        return when (unquoted) {
            "", "null", "Null", "NULL", "~" -> null
            "true", "True", "TRUE" -> true
            "false", "False", "FALSE" -> false
            else -> unquoted.toLongOrNull() ?: unquoted.toDoubleOrNull() ?: unquoted
        }
    }

    private fun findClosingQuoteIndex(value: String, quote: Char): Int {
        var i = 1
        while (i < value.length) {
            val ch = value[i]
            if (quote == '"' && ch == '\\') {
                i += 2
                continue
            }
            if (quote == '\'' && ch == '\'' && i + 1 < value.length && value[i + 1] == '\'') {
                i += 2
                continue
            }
            if (ch == quote) {
                val tail = value.substring(i + 1).trim()
                return if (tail.isEmpty() || tail.startsWith("#")) i else -1
            }
            i++
        }
        return -1
    }

    private fun unquoteScalar(raw: String): String {
        if (raw.startsWith("'") && raw.endsWith("'") && raw.length >= 2) {
            return raw.substring(1, raw.length - 1).replace("''", "'")
        }
        if (raw.startsWith("\"") && raw.endsWith("\"") && raw.length >= 2) {
            return unescapeDoubleQuoted(raw.substring(1, raw.length - 1))
        }
        return raw
    }

    private fun unescapeDoubleQuoted(input: String): String {
        val sb = StringBuilder(input.length)
        var i = 0
        while (i < input.length) {
            val ch = input[i]
            if (ch == '\\' && i + 1 < input.length) {
                val next = input[i + 1]
                when (next) {
                    'n' -> sb.append('\n')
                    'r' -> sb.append('\r')
                    't' -> sb.append('\t')
                    '"' -> sb.append('"')
                    '\\' -> sb.append('\\')
                    'u' -> if (i + 5 < input.length) {
                        val hex = input.substring(i + 2, i + 6)
                        hex.toIntOrNull(16)?.let { sb.append(it.toChar()) } ?: sb.append(hex)
                        i += 4
                    } else {
                        sb.append(next)
                    }
                    else -> sb.append(next)
                }
                i += 2
            } else {
                sb.append(ch)
                i++
            }
        }
        return sb.toString()
    }

    private fun stripInlineComment(value: String): String {
        for (i in value.indices) {
            if (value[i] == '#' && (i == 0 || value[i - 1].isWhitespace())) {
                return value.substring(0, i)
            }
        }
        return value
    }

    private fun skipBlankAndComments(lines: List<String>, startIndex: Int): Int {
        var i = startIndex
        while (i < lines.size) {
            val trim = lines[i].trim()
            if (trim.isNotEmpty() && !trim.startsWith("#")) break
            i++
        }
        return i
    }

    private fun leadingSpaces(line: String): Int {
        var count = 0
        while (count < line.length && line[count] == ' ') count++
        return count
    }
}
