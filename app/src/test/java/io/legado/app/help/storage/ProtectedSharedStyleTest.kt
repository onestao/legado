package io.legado.app.help.storage

import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test

class ProtectedSharedStyleTest {
    private val owner="shareReadConfig.json"
    private val default="""{"textSize":20,"textBold":0,"letterSpacing":0.1,"lineSpacingExtra":12,
        "paragraphSpacing":2,"paperEffect":false,"paperInkStrength":0,"titleMode":0,"titleSize":0,
        "titleTopSpacing":0,"titleBottomSpacing":0,"paragraphIndent":"　　","underlineMode":0,
        "underlineStrokeWidth":1.0,"underlineDashLength":6.0,"paddingTop":6,"paddingBottom":6,
        "paddingLeft":16,"paddingRight":16,"headerPaddingTop":0,"headerPaddingBottom":0,
        "headerPaddingLeft":16,"headerPaddingRight":16,"footerPaddingTop":0,"footerPaddingBottom":0,
        "footerPaddingLeft":16,"footerPaddingRight":16,"showHeaderLine":false,"showFooterLine":true,
        "tipColor":0,"bgType":2,"bgStr":"/local/keep.png","textFont":"/local/font.ttf",
        "readerTemplateId":"local-template","textColor":"#112233","name":"local"}"""
    private fun state(p:ProtectedSharedStyle.Preview,name:String)=p.fields.single{it.name==name}.state
    private fun with(raw:String,vararg fields:Pair<String,Any>)=JsonParser.parseString(raw).asJsonObject.apply {
        for((key,value) in fields) when(value){is Number->addProperty(key,value);is Boolean->addProperty(key,value);else->addProperty(key,value.toString())}
    }.toString()

    @Test fun defaultEligibleExplicitConflictAndNoRawPathOrUnselectedWrite() {
        val current=with(default,"textSize" to 27)
        val source=with(default,"textSize" to 32,"paddingTop" to 25,"textBold" to 1,
            "bgStr" to "/foreign/never.png","textFont" to "/foreign/never.ttf","readerTemplateId" to "wrong",
            "textColor" to "#FF0000","sourceScript" to "never-run","tipColor" to -16711936)
        val p=ProtectedSharedStyle.preview(owner,source,current,current,default)
        assertFalse(p.blocked)
        assertEquals(ProtectedSharedStyle.State.CONFLICT,state(p,"textSize"))
        assertEquals(ProtectedSharedStyle.State.DEFAULT_AVAILABLE,state(p,"paddingTop"))
        assertEquals(ProtectedSharedStyle.State.DEFAULT_AVAILABLE,state(p,"textBold"))
        assertEquals("700",p.fields.single{it.name=="textBold"}.sourceValue)
        assertThrows(IllegalArgumentException::class.java){ProtectedSharedStyle.project(p,source,current,current,default,setOf("textSize"),emptySet())}
        val result=ProtectedSharedStyle.project(p,source,current,current,default,setOf("paddingTop","textBold","tipColor"),emptySet())!!
        val obj=JsonParser.parseString(result).asJsonObject
        assertEquals(27,obj.get("textSize").asInt)
        assertEquals(25,obj.get("paddingTop").asInt)
        assertEquals(700,obj.get("textBold").asInt)
        assertEquals(-16711936,obj.get("tipColor").asInt)
        assertEquals("/local/keep.png",obj.get("bgStr").asString)
        assertEquals("/local/font.ttf",obj.get("textFont").asString)
        assertEquals("local-template",obj.get("readerTemplateId").asString)
        assertEquals("#112233",obj.get("textColor").asString)
        assertFalse(obj.has("sourceScript"))
        assertFalse(p.fields.any{it.name in setOf("bgStr","textFont","readerTemplateId","textColor","sourceScript")})
        val explicit=ProtectedSharedStyle.project(p,source,current,current,default,setOf("textSize"),setOf("textSize"))!!
        assertEquals(32,JsonParser.parseString(explicit).asJsonObject.get("textSize").asInt)
    }

    @Test fun actualHistoricalBoundsStrictTypesAndLegacyWeight() {
        val invalid=with(default,"titleMode" to 3,"textSize" to 81,"letterSpacing" to "0.5",
            "lineSpacingExtra" to -1,"paragraphIndent" to "arbitrary","paperEffect" to "true",
            "tipColor" to 2147483648L,"underlineStrokeWidth" to 4.000001,"textBold" to 999)
        val p=ProtectedSharedStyle.preview(owner,invalid,default,default,default)
        for(name in listOf("titleMode","textSize","letterSpacing","lineSpacingExtra","paragraphIndent","paperEffect","tipColor","underlineStrokeWidth","textBold"))
            assertEquals(name,ProtectedSharedStyle.State.INVALID,state(p,name))
        val valid=with(default,"textSize" to 80,"letterSpacing" to -1.0,"lineSpacingExtra" to 120,
            "paragraphSpacing" to 120,"paragraphIndent" to "　　　　","paperEffect" to true,"titleSize" to 60,
            "titleTopSpacing" to 300,"underlineStrokeWidth" to 4.0,"underlineDashLength" to 30f,
            "textBold" to 2,"tipColor" to Int.MIN_VALUE)
        val q=ProtectedSharedStyle.preview(owner,valid,default,default,default)
        assertEquals("300",q.fields.single{it.name=="textBold"}.sourceValue)
        assertFalse(q.fields.any{it.state==ProtectedSharedStyle.State.INVALID})
    }

    @Test fun exactDiskUnknownOrStaleCurrentBlocksNeverClobbers() {
        val source=with(default,"textSize" to 25)
        val unknown=with(default,"futureRendererSetting" to "local")
        val p=ProtectedSharedStyle.preview(owner,source,default,unknown,default)
        assertTrue(p.blocked)
        assertNull(ProtectedSharedStyle.project(p,source,default,unknown,default,setOf("textSize"),emptySet()))
        val q=ProtectedSharedStyle.preview(owner,source,default,default,default)
        assertNull(ProtectedSharedStyle.project(q,source,with(default,"paddingLeft" to 10),default,default,setOf("textSize"),emptySet()))
        assertNull(ProtectedSharedStyle.project(q,source+" ",default,default,default,setOf("textSize"),emptySet()))
        assertNull(ProtectedSharedStyle.project(q,source,default,default+" ",default,setOf("textSize"),emptySet()))
        assertFalse(ProtectedSharedStyle.exactRoundTrip(unknown,default))
        assertTrue(ProtectedSharedStyle.exactRoundTrip(default,default+" "))
    }

    @Test fun exactIndependentOwnerAndNoUnapprovedFieldSelection() {
        val source=with(default,"textSize" to 40)
        val p=ProtectedSharedStyle.preview("epubShareReadConfig.json",source,default,null,default)
        assertTrue(ProtectedSharedStyle.project(p,source,default,null,default,setOf("textSize"),emptySet()) != null)
        for(name in listOf("textFont","bgStr","readerTemplateId","textColor","titleMode")) {
            assertThrows(IllegalArgumentException::class.java){
                ProtectedSharedStyle.project(p,source,default,null,default,setOf(name),emptySet())
            }
        }
        assertThrows(IllegalArgumentException::class.java){ProtectedSharedStyle.preview("readConfig.json",source,default,null,default)}
    }

    @Test fun duplicateKeysAndUnknownCurrentPropertyCannotSilentlyDrop() {
        val duplicate=default.replace("\"textSize\":20","\"textSize\":20,\"textSize\":30")
        assertThrows(IllegalArgumentException::class.java){ProtectedSharedStyle.preview(owner,duplicate,default,default,default)}
        val current=with(default,"futureProperty" to "keep")
        val p=ProtectedSharedStyle.preview(owner,with(default,"textSize" to 25),current,current,default)
        val projected=ProtectedSharedStyle.project(p,with(default,"textSize" to 25),current,current,default,setOf("textSize"),emptySet())!!
        assertEquals("keep",JsonParser.parseString(projected).asJsonObject.get("futureProperty").asString)
        assertFalse(ProtectedSharedStyle.exactRoundTrip(projected,with(default,"textSize" to 25)))
    }
}
