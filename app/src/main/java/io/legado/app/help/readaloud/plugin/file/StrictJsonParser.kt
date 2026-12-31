package io.legado.app.help.readaloud.plugin.file

import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.IOException
import java.io.StringReader

sealed class StrictJsonValue {
    data class ObjectValue(val entries: Map<String, StrictJsonValue>) : StrictJsonValue()
    data class ArrayValue(val items: List<StrictJsonValue>) : StrictJsonValue()
    data class StringValue(val value: String) : StrictJsonValue()
    data class NumberValue(val raw: String) : StrictJsonValue()
    data class BooleanValue(val value: Boolean) : StrictJsonValue()
    data object NullValue : StrictJsonValue()
}

/**
 * Strict RFC 8259 JSON parser built on Gson's streaming [JsonReader].
 * Rejects duplicate keys at any depth, lenient syntax, trailing garbage, and excessive nesting.
 */
object StrictJsonParser {
    private const val MAX_DEPTH = 32

    fun parse(rawJson: String): StrictJsonValue {
        if (rawJson.isBlank()) {
            throw FileTtsPluginException("清单 JSON 内容为空")
        }
        val reader = JsonReader(StringReader(rawJson)).apply {
            strictness = Strictness.STRICT
        }
        return try {
            val value = readValue(reader, 0)
            if (reader.peek() != JsonToken.END_DOCUMENT) {
                throw FileTtsPluginException("清单 JSON 尾部存在多余内容")
            }
            value
        } catch (e: FileTtsPluginException) {
            throw e
        } catch (e: IOException) {
            throw FileTtsPluginException("清单 JSON 语法非法：${e.message ?: "malformed json"}", e)
        } catch (e: IllegalStateException) {
            throw FileTtsPluginException("清单 JSON 结构非法：${e.message ?: "invalid state"}", e)
        }
    }

    private fun readValue(reader: JsonReader, depth: Int): StrictJsonValue {
        if (depth > MAX_DEPTH) {
            throw FileTtsPluginException("清单 JSON 嵌套深度超过上限 ($MAX_DEPTH)")
        }
        return when (val token = reader.peek()) {
            JsonToken.BEGIN_OBJECT -> {
                val map = LinkedHashMap<String, StrictJsonValue>()
                reader.beginObject()
                while (reader.hasNext()) {
                    val key = reader.nextName()
                    if (map.containsKey(key)) {
                        throw FileTtsPluginException("清单 JSON 存在重复键：'$key'")
                    }
                    map[key] = readValue(reader, depth + 1)
                }
                reader.endObject()
                StrictJsonValue.ObjectValue(map)
            }
            JsonToken.BEGIN_ARRAY -> {
                val list = ArrayList<StrictJsonValue>()
                reader.beginArray()
                while (reader.hasNext()) {
                    list.add(readValue(reader, depth + 1))
                }
                reader.endArray()
                StrictJsonValue.ArrayValue(list)
            }
            JsonToken.STRING -> StrictJsonValue.StringValue(reader.nextString())
            JsonToken.NUMBER -> {
                val raw = reader.nextString()
                if (raw.equals("NaN", ignoreCase = true) || raw.contains("Infinity", ignoreCase = true)) {
                    throw FileTtsPluginException("清单 JSON 不允许非有限数值：'$raw'")
                }
                StrictJsonValue.NumberValue(raw)
            }
            JsonToken.BOOLEAN -> StrictJsonValue.BooleanValue(reader.nextBoolean())
            JsonToken.NULL -> {
                reader.nextNull()
                StrictJsonValue.NullValue
            }
            else -> throw FileTtsPluginException("清单 JSON 遇到非预期标记：$token")
        }
    }
}
