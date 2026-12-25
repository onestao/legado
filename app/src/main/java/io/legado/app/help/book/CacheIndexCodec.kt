package io.legado.app.help.book

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import io.legado.app.utils.GSON
import io.legado.app.utils.GSONStrict
import java.io.IOException
import java.io.StringReader
import java.nio.ByteBuffer

/** Only the actual v1 cache schema is writable. Missing, malformed and future
 * schemas must not collapse into the empty index that a write would replace. */
internal object CacheIndexCodec {
    const val MAX_BYTES = 16L * 1024 * 1024
    private const val MAX_ITEMS = 10_000
    private const val MAX_STRING = 65_536
    private val stringFields = setOf("cacheKey","groupKey","sourceKey","mode","bookUrl","origin","originName","name","author","zipFileName")
    private val nullableFields = setOf("coverUrl","intro","latestChapterTitle")
    private val numericFields = setOf("type","totalChapterCount","cachedChapterCount","updatedAt")
    private val allFields = stringFields + nullableFields + numericFields

    fun safeName(value:String):Boolean = value.isNotBlank() && value.length<=1024 &&
        value!="." && value!=".." && value.none { it=='/'||it=='\\'||it.isISOControl() }

    fun safePackageName(value:String):Boolean =
        safeName(value)&&!value.equals(CacheCloudIndexStore.remoteFileName(),ignoreCase=true)

    fun decode(bytes:ByteArray):CacheCloudIndex {
        try {
            require(bytes.size.toLong() in 1..MAX_BYTES)
            val raw=Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
            var nodes=0
            JsonReader(StringReader(raw)).use { reader ->
                reader.strictness=Strictness.STRICT
                fun element(depth:Int):JsonElement {
                    require(depth<=4 && ++nodes<=250_000)
                    return when(reader.peek()){
                        JsonToken.BEGIN_OBJECT -> JsonObject().apply {
                            reader.beginObject()
                            while(reader.hasNext()){
                                val name=reader.nextName()
                                require(name.length<=64&&!has(name))
                                add(name,element(depth+1))
                            }
                            reader.endObject()
                        }
                        JsonToken.BEGIN_ARRAY -> JsonArray().apply{
                            reader.beginArray()
                            while(reader.hasNext()){ require(size()<MAX_ITEMS);add(element(depth+1)) }
                            reader.endArray()
                        }
                        JsonToken.STRING -> JsonPrimitive(reader.nextString().also{require(it.length<=MAX_STRING)})
                        JsonToken.NUMBER -> JsonPrimitive(reader.nextString().also{require(it.length<=32)}.toBigDecimal())
                        JsonToken.BOOLEAN -> JsonPrimitive(reader.nextBoolean())
                        JsonToken.NULL -> {reader.nextNull();JsonNull.INSTANCE}
                        else -> error("Invalid cache index")
                    }
                }
                val root=element(0).asJsonObject
                require(reader.peek()==JsonToken.END_DOCUMENT&&root.keySet()==setOf("version","items"))
                require(root.get("version").isJsonPrimitive&&root.getAsJsonPrimitive("version").isNumber&&
                    root.get("version").asBigDecimal.intValueExact()==1)
                val rows=root.getAsJsonArray("items")
                require(rows.size()<=MAX_ITEMS)
                rows.forEach{node->
                    val row=node.asJsonObject
                    require(row.keySet().all{it in allFields}&&row.keySet().containsAll(stringFields+numericFields))
                    stringFields.forEach{key->require(row.get(key).isJsonPrimitive&&row.getAsJsonPrimitive(key).isString)}
                    nullableFields.forEach{key->row.get(key)?.let{require(it.isJsonNull||it.isJsonPrimitive&&it.asJsonPrimitive.isString)}}
                    numericFields.forEach{key->
                        val number=row.get(key)
                        require(number.isJsonPrimitive&&number.asJsonPrimitive.isNumber)
                        if(key=="updatedAt")require(number.asBigDecimal.longValueExact()>=0L)
                        else {val value=number.asBigDecimal.intValueExact();if(key!="type")require(value>=0)}
                    }
                    require(listOf("cacheKey","groupKey","sourceKey","bookUrl").all{row.get(it).asString.isNotBlank()})
                    require(row.get("mode").asString in setOf("BOOK","AUDIO","MANGA"))
                    require(safePackageName(row.get("zipFileName").asString))
                }
                val index=requireNotNull(GSONStrict.fromJson(root,CacheCloudIndex::class.java))
                require(index.items.map{it.cacheKey}.distinct().size==index.items.size)
                return index
            }
        }catch(_:Exception){throw IOException("云端缓存索引无效或不支持，未覆盖原资料")}
    }

    fun encode(index:CacheCloudIndex):ByteArray {
        val bytes=GSON.toJson(index).toByteArray(Charsets.UTF_8)
        require(decode(bytes)==index){"缓存索引无法完整核验"}
        return bytes
    }
}
