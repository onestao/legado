package io.legado.app.help.storage

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import io.legado.app.help.config.ReaderFontWeight
import java.io.StringReader
import java.security.MessageDigest

/** Safe ordinary values actually consumed by ReadBookConfig.config in shared layout.
 * No raw source JSON installation, body colors/backgrounds (durConfig), fonts/paths,
 * layouts arrays, advanced title/header/footer package IDs or template activation. */
internal object ProtectedSharedStyle {
    const val MAX_JSON = 512 * 1024
    val owners=setOf("shareReadConfig.json","epubShareReadConfig.json")
    enum class State { SAME, DEFAULT_AVAILABLE, CONFLICT, INVALID, MISSING }
    data class Field(val name:String,val sourceValue:String?,val currentValue:String?,val state:State)
    data class Preview(val owner:String,val sourceSha256:String,val currentSha256:String,
                       val diskSha256:String?,val blocked:Boolean,val fields:List<Field>)
    // Bounds from actual Config.repair and ReaderFontWeight; current UI sliders may expose
    // narrower ranges. No clamping: invalid imported values remain explicit pending.
    private val integers=linkedMapOf(
        "textSize" to 5..80, "lineSpacingExtra" to 0..120, "paragraphSpacing" to 0..120,
        "paperInkStrength" to 0..100, "titleMode" to 0..2, "titleSize" to 0..60,
        "titleTopSpacing" to 0..300, "titleBottomSpacing" to 0..300, "underlineMode" to 0..2,
        "paddingTop" to 0..300, "paddingBottom" to 0..300, "paddingLeft" to 0..200, "paddingRight" to 0..200,
        "headerPaddingTop" to 0..150, "headerPaddingBottom" to 0..150,
        "headerPaddingLeft" to 0..200, "headerPaddingRight" to 0..200,
        "footerPaddingTop" to 0..150, "footerPaddingBottom" to 0..150,
        "footerPaddingLeft" to 0..200, "footerPaddingRight" to 0..200,
        // Actual ReadTipConfig.tipColor reads config.tipColor; 0 follows body, otherwise signed ARGB int.
        "tipColor" to Int.MIN_VALUE..Int.MAX_VALUE
    )
    private val floats=linkedMapOf("letterSpacing" to (-1f..2f),
        "underlineStrokeWidth" to (0.5f..4f),"underlineDashLength" to (2f..30f))
    private val booleans=setOf("paperEffect","showHeaderLine","showFooterLine")
    val fieldNames:Set<String> = (integers.keys + floats.keys + booleans + "textBold" + "paragraphIndent").toSet()

    private fun hash(raw:String)=MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        .joinToString(""){"%02x".format(it)}
    private fun strict(raw:String):JsonObject {
        require(raw.length<=MAX_JSON)
        val reader=JsonReader(StringReader(raw)).apply{ strictness=Strictness.STRICT }
        var nodes=0
        fun read(depth:Int):JsonElement {
            require(depth<=16 && ++nodes<=4096)
            return when(reader.peek()) {
                JsonToken.BEGIN_OBJECT -> JsonObject().apply {
                    reader.beginObject()
                    while(reader.hasNext()) {
                        val k=reader.nextName()
                        require(k.length<=256 && !has(k))
                        add(k,read(depth+1))
                    }
                    reader.endObject()
                }
                JsonToken.BEGIN_ARRAY -> JsonArray().apply {
                    reader.beginArray()
                    while(reader.hasNext())add(read(depth+1))
                    reader.endArray()
                }
                JsonToken.BOOLEAN -> JsonPrimitive(reader.nextBoolean())
                JsonToken.STRING -> JsonPrimitive(reader.nextString())
                JsonToken.NUMBER -> JsonParser.parseString(reader.nextString().also{require(it.length<=128)})
                JsonToken.NULL -> {reader.nextNull();JsonNull.INSTANCE}
                else -> error("Unexpected reader style JSON token")
            }
        }
        return reader.use{read(0).asJsonObject.also{ require(reader.peek()==JsonToken.END_DOCUMENT) }}
    }
    private fun int(v:JsonPrimitive):Int? {
        if(!v.isNumber || !v.asString.matches(Regex("-?(0|[1-9][0-9]{0,9})")))return null
        return v.asString.toIntOrNull()
    }
    private fun normalized(name:String,v:JsonElement?):JsonPrimitive? {
        if(v==null || !v.isJsonPrimitive)return null
        val p=v.asJsonPrimitive
        integers[name]?.let { range -> return int(p)?.takeIf{it in range}?.let(::JsonPrimitive) }
        floats[name]?.let { range ->
            if(!p.isNumber)return null
            // Check exact decimal bounds before Float rounding (avoid accepting out of
            // range values which round back onto the boundary).
            val number=p.asString.toBigDecimalOrNull() ?: return null
            if(number < range.start.toString().toBigDecimal() || number > range.endInclusive.toString().toBigDecimal())return null
            return p.asString.toFloatOrNull()?.takeIf{it.isFinite() && it in range}?.let{JsonPrimitive(if(it==0f)0f else it)}
        }
        return when {
            name in booleans -> if(p.isBoolean) JsonPrimitive(p.asBoolean) else null
            name=="textBold" -> int(p)?.takeIf{it in 0..2 || it in ReaderFontWeight.MIN..ReaderFontWeight.MAX}
                ?.let{JsonPrimitive(ReaderFontWeight.normalize(it))}
            name=="paragraphIndent" -> if(p.isString && p.asString.length<=4 &&
                p.asString.all{it=='　'})JsonPrimitive(p.asString)else null
            else -> null
        }
    }
    /** Raw disk must represent the exact current live known config. Unknown disk fields,
     * stale disk, duplicate keys or malformed data block rather than lose newer properties.
     * Missing actual file allowed only when caller has positively verified it is absent. */
    fun preview(owner:String,sourceJson:String,currentJson:String,diskJson:String?,defaultJson:String):Preview {
        require(owner in owners)
        val source=strict(sourceJson);val current=strict(currentJson);val defaults=strict(defaultJson)
        val disk=if(diskJson==null)null else strict(diskJson)
        val blocked=disk!=null && disk!=current
        val fields=fieldNames.map { name ->
            val incoming=normalized(name,source.get(name))
            val local=normalized(name,current.get(name))
            val default=normalized(name,defaults.get(name))
            val state=when {
                !source.has(name)->State.MISSING
                incoming==null || local==null || default==null->State.INVALID
                incoming==local->State.SAME
                local==default->State.DEFAULT_AVAILABLE
                else->State.CONFLICT
            }
            Field(name,incoming?.toString(),local?.toString(),state)
        }
        return Preview(owner,hash(sourceJson),hash(currentJson),diskJson?.let(::hash),blocked,fields)
    }
    /** Explicit per-field selection and separate overwrite-conflict decisions. Return null
     * for stale/blocked snapshot; malformed or unapproved selection throws. */
    fun project(approvedPreview:Preview,sourceJson:String,currentJson:String,diskJson:String?,defaultJson:String,
                approvedFields:Set<String>,overwriteConflictFields:Set<String>):String? {
        val fresh=preview(approvedPreview.owner,sourceJson,currentJson,diskJson,defaultJson)
        if(fresh!=approvedPreview || fresh.blocked)return null
        require(approvedFields.all{it in fieldNames} && overwriteConflictFields.all{it in approvedFields})
        val byName=fresh.fields.associateBy{it.name}
        require(overwriteConflictFields.all{byName.getValue(it).state==State.CONFLICT})
        require(approvedFields.all { name ->
            when(byName.getValue(name).state) {
                State.DEFAULT_AVAILABLE -> true
                State.CONFLICT -> name in overwriteConflictFields
                else -> false
            }
        })
        val src=strict(sourceJson);val current=strict(currentJson)
        for(name in approvedFields) current.add(name,checkNotNull(normalized(name,src.get(name))))
        return current.toString()
    }
    /** Actual config decode/re-serialization must produce same complete projected tree.
     * This detects unknown-key loss or normalization of unrelated settings. */
    fun exactRoundTrip(expected:String,actual:String):Boolean = strict(expected)==strict(actual)
}
