package io.legado.app.help.config

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.StringReader

/**
 * Preserve the semantic JSON of a single theme package when its storage
 * identity is normalized. Unknown fields are stored, not interpreted.
 * Typed runtime configuration remains a separate projection.
 */
internal object ThemePackageManifestPreservation {
    fun validate(raw: String) {
        parse(raw)
    }

    fun rewrite(raw: String, dirName: String, updatedAt: Long): String {
        val root = parse(raw)
        root.addProperty("dirName", dirName)
        root.addProperty("updatedAt", updatedAt)
        // JsonElement serialization retains explicit JSON nulls, independently
        // of the app Gson instance's serializeNulls policy.
        return root.toString()
    }

    private fun parse(raw: String): JsonObject {
        val reader = JsonReader(StringReader(raw)).apply { strictness = Strictness.STRICT }
        fun next(depth: Int): JsonElement {
            require(depth <= 64) { "theme manifest nesting exceeds limit" }
            return when (reader.peek()) {
                JsonToken.BEGIN_OBJECT -> JsonObject().apply {
                    reader.beginObject()
                    while (reader.hasNext()) {
                        val name = reader.nextName()
                        require(!has(name)) { "duplicate theme manifest field" }
                        add(name, next(depth + 1))
                    }
                    reader.endObject()
                }
                JsonToken.BEGIN_ARRAY -> JsonArray().apply {
                    reader.beginArray()
                    while (reader.hasNext()) add(next(depth + 1))
                    reader.endArray()
                }
                JsonToken.STRING -> JsonPrimitive(reader.nextString())
                JsonToken.NUMBER -> JsonParser.parseString(reader.nextString())
                JsonToken.BOOLEAN -> JsonPrimitive(reader.nextBoolean())
                JsonToken.NULL -> { reader.nextNull(); JsonNull.INSTANCE }
                else -> error("invalid theme manifest value")
            }
        }
        return reader.use {
            val result = next(0)
            require(result.isJsonObject && reader.peek() == JsonToken.END_DOCUMENT) {
                "theme manifest must be exactly one object"
            }
            result.asJsonObject
        }
    }
}
