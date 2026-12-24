package io.legado.app.data.entities

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import io.legado.app.utils.GSONStrict
import java.util.concurrent.atomic.AtomicLong

/**
 * 在线朗读引擎
 */
@Entity(tableName = "httpTTS")
data class HttpTTS(
    @PrimaryKey
    val id: Long = nextId(),
    var name: String = "",
    var url: String = "",
    var contentType: String? = null,
    @ColumnInfo(defaultValue = "0")
    override var concurrentRate: String? = "0",
    @ColumnInfo(defaultValue = "1")
    var synthesisThreadCount: Int = 1,
    override var loginUrl: String? = null,
    override var loginUi: String? = null,
    override var header: String? = null,
    override var jsLib: String? = null,
    @ColumnInfo(defaultValue = "0")
    override var enabledCookieJar: Boolean? = false,
    var loginCheckJs: String? = null,
    @ColumnInfo(defaultValue = "")
    var speakersJson: String = "",
    @ColumnInfo(defaultValue = "")
    var emotionsJson: String = "",
    @ColumnInfo(defaultValue = "0")
    var lastUpdateTime: Long = System.currentTimeMillis()
) : BaseSource {

    override fun getTag(): String {
        return name
    }

    override fun getKey(): String {
        return "httpTts:$id"
    }

    fun equal(source: HttpTTS): Boolean {
        return name == source.name &&
                url == source.url &&
                contentType == source.contentType &&
                concurrentRate == source.concurrentRate &&
                synthesisThreadCount == source.synthesisThreadCount &&
                loginUrl == source.loginUrl &&
                loginUi == source.loginUi &&
                header == source.header &&
                jsLib == source.jsLib &&
                enabledCookieJar == source.enabledCookieJar &&
                loginCheckJs == source.loginCheckJs &&
                speakersJson == source.speakersJson &&
                emotionsJson == source.emotionsJson
    }

    @Suppress("MemberVisibilityCanBePrivate")
    companion object {

        private val allocatedId = AtomicLong()

        fun nextId(isTaken: (Long) -> Boolean = { false }): Long {
            while (true) {
                val old = allocatedId.get()
                val id = maxOf(old + 1, System.currentTimeMillis())
                if (!allocatedId.compareAndSet(old, id)) continue
                if (!isTaken(id)) return id
            }
        }

        fun fromJson(json: String): Result<HttpTTS> = parseImport(json).map { it.source }

        fun fromJsonArray(jsonArray: String): Result<ArrayList<HttpTTS>> =
            parseImportArray(jsonArray).map { ArrayList(it.map(ImportEntry::source)) }

        fun parseImport(json: String): Result<ImportEntry> = runCatching {
            readEntry(readJson(json).asJsonObject)
        }

        fun parseImportArray(json: String): Result<List<ImportEntry>> = runCatching {
            readJson(json).asJsonArray.mapIndexed { index, element ->
                runCatching { readEntry(element.asJsonObject) }.getOrElse {
                    throw IllegalArgumentException("第 ${index + 1} 个音源：${it.message}", it)
                }
            }
        }

        private fun readJson(json: String): JsonElement =
            requireNotNull(GSONStrict.fromJson(json, JsonElement::class.java)) { "缺少 JSON 内容" }

        private fun readEntry(doc: JsonObject): ImportEntry {
            fun text(key: String): String? = doc.get(key)?.takeUnless { it.isJsonNull }?.let {
                require(it.isJsonPrimitive) { "$key 必须是字符串或标量" }
                it.asString
            }
            fun catalog(key: String, kind: Catalog): String {
                val node = doc.get(key) ?: return ""
                val value = if (node.isJsonPrimitive && node.asJsonPrimitive.isString) {
                    node.asString
                } else {
                    require(node.isJsonArray || node.isJsonObject) { "$key 必须是 JSON 数组、对象或字符串" }
                    node.toString()
                }
                catalogIds(value, kind)
                return value
            }
            val id = if (doc.has("id")) {
                requireNotNull(text("id")?.toLongOrNull()?.takeIf { it != 0L }) { "音源 ID 必须是非零整数" }
            } else {
                null
            }
            val cookie = text("enabledCookieJar")?.let {
                requireNotNull(it.lowercase().toBooleanStrictOrNull()) { "enabledCookieJar 必须是 true 或 false" }
            }
            val name = text("name").orEmpty()
            val url = text("url").orEmpty()
            require(name.isNotBlank()) { "音源名称不能为空" }
            require(url.isNotBlank()) { "音源 URL 不能为空" }
            return ImportEntry(
                source = HttpTTS(
                    id = id ?: nextId(),
                    name = name,
                    url = url,
                    contentType = text("contentType"),
                    concurrentRate = text("concurrentRate"),
                    synthesisThreadCount = text("synthesisThreadCount")?.toIntOrNull()?.coerceIn(1, 8) ?: 1,
                    loginUrl = text("loginUrl"),
                    loginUi = doc.get("loginUi")?.let { if (it.isJsonArray) it.toString() else text("loginUi") },
                    header = text("header"),
                    loginCheckJs = text("loginCheckJs"),
                    speakersJson = catalog("speakersJson", Catalog.SPEAKERS),
                    emotionsJson = catalog("emotionsJson", Catalog.EMOTIONS),
                    lastUpdateTime = text("lastUpdateTime")?.toLongOrNull() ?: System.currentTimeMillis(),
                    jsLib = text("jsLib"),
                    enabledCookieJar = cookie ?: false
                ),
                explicitId = id,
                fields = doc.keySet().toSet(),
                originalJson = doc.toString()
            )
        }

        internal fun catalogIds(value: String, kind: Catalog): Set<String> {
            if (value.isBlank()) return emptySet() // legacy exported empty catalog
            val key = if (kind == Catalog.SPEAKERS) "speakersJson" else "emotionsJson"
            val root = runCatching { readJson(value) }.getOrElse {
                throw IllegalArgumentException("$key 不是有效的 JSON", it)
            }
            require(root.isJsonArray || root.isJsonObject) { "$key 必须是数组或对象" }
            fun JsonObject.scalar(vararg keys: String): String = keys.firstNotNullOfOrNull { field ->
                get(field)?.takeIf { it.isJsonPrimitive }?.asString?.takeIf { it.isNotBlank() }
            }.orEmpty()
            val nodes = if (root.isJsonArray) root.asJsonArray.toList() else listOf(root)
            return buildSet {
                fun addItem(item: JsonElement) {
                    require(item.isJsonObject) { "$key 的条目必须是对象" }
                    val obj = item.asJsonObject
                    val (name, id) = when (kind) {
                        Catalog.SPEAKERS -> obj.scalar("speakerName", "name") to
                            obj.scalar("toneID", "toneId", "tone_id")
                        Catalog.EMOTIONS -> obj.scalar("emotionName", "name") to
                            obj.scalar("emotionTag", "tag", "value")
                    }
                    require(name.isNotBlank() && id.isNotBlank()) { "$key 的条目缺少名称或 ID" }
                    add(id)
                }
                for (node in nodes) {
                    require(node.isJsonObject) { "$key 的条目必须是对象" }
                    val obj = node.asJsonObject
                    if (nodes.size == 1 && root.isJsonObject && obj.keySet().isEmpty()) continue
                    val items = obj.get("items")
                    if (items == null) {
                        addItem(obj)
                    } else {
                        require(items.isJsonArray) { "$key 的分组 items 必须是数组" }
                        items.asJsonArray.forEach(::addItem)
                    }
                }
            }
        }
    }

    internal enum class Catalog { SPEAKERS, EMOTIONS }

    data class ImportEntry(
        val source: HttpTTS,
        val explicitId: Long?,
        private val fields: Set<String>,
        val originalJson: String
    ) {
        fun mergeWith(previous: HttpTTS?): HttpTTS {
            if (previous == null) return source
            return source.copy(
                id = previous.id,
                contentType = if ("contentType" in fields) source.contentType else previous.contentType,
                concurrentRate = if ("concurrentRate" in fields) source.concurrentRate else previous.concurrentRate,
                synthesisThreadCount = if ("synthesisThreadCount" in fields) source.synthesisThreadCount else previous.synthesisThreadCount,
                loginUrl = if ("loginUrl" in fields) source.loginUrl else previous.loginUrl,
                loginUi = if ("loginUi" in fields) source.loginUi else previous.loginUi,
                header = if ("header" in fields) source.header else previous.header,
                jsLib = if ("jsLib" in fields) source.jsLib else previous.jsLib,
                enabledCookieJar = if ("enabledCookieJar" in fields) source.enabledCookieJar else previous.enabledCookieJar,
                loginCheckJs = if ("loginCheckJs" in fields) source.loginCheckJs else previous.loginCheckJs,
                speakersJson = if ("speakersJson" in fields) source.speakersJson else previous.speakersJson,
                emotionsJson = if ("emotionsJson" in fields) source.emotionsJson else previous.emotionsJson
            )
        }
    }

}
