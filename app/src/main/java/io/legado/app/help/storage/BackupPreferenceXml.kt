package io.legado.app.help.storage

import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.ByteArrayOutputStream
import io.legado.app.help.config.AtomicByteFileStore

/** Actual Android SharedPreferences XML, without changing a Context's preference directory. */
internal object BackupPreferenceXml {
    private const val MAX_BYTES=64L*1024*1024
    private const val MAX_ENTRIES=100_000
    fun write(file:File,values:Map<String,Any?>) {
        require(values.size<=MAX_ENTRIES)
        val output=object:ByteArrayOutputStream(){
            override fun write(b:Int){require(count.toLong()+1<=MAX_BYTES);super.write(b)}
            override fun write(b:ByteArray,off:Int,len:Int){
                require(count.toLong()+len<=MAX_BYTES);super.write(b,off,len)
            }
        }
        val serializer=Xml.newSerializer()
        serializer.setOutput(output,"UTF-8")
        serializer.startDocument("UTF-8",true)
        serializer.startTag(null,"map")
        fun valueTag(type:String,key:String,raw:String){
            serializer.startTag(null,type).attribute(null,"name",key).attribute(null,"value",raw)
            serializer.endTag(null,type)
        }
        values.forEach{(key,value)->
            require(key.isNotBlank())
            when(value){
                is String->serializer.startTag(null,"string").attribute(null,"name",key).text(value).endTag(null,"string")
                is Boolean->valueTag("boolean",key,value.toString())
                is Int->valueTag("int",key,value.toString())
                is Long->valueTag("long",key,value.toString())
                is Float->{require(value.isFinite());valueTag("float",key,value.toString())}
                is Set<*>->{
                    require(value.size<=MAX_ENTRIES && value.all{it is String})
                    serializer.startTag(null,"set").attribute(null,"name",key)
                    value.forEach{serializer.startTag(null,"string").text(it as String).endTag(null,"string")}
                    serializer.endTag(null,"set")
                }
                else->error("未知或空值设置类型")
            }
        }
        serializer.endTag(null,"map").endDocument()
        serializer.flush()
        AtomicByteFileStore(file).writeVerified(output.toByteArray()){read(it)==values}
    }
    fun read(file:File,wanted:Set<String>?=null):Map<String,Any?> {
        if(!file.exists())return emptyMap()
        require(file.isFile && file.length() in 1..MAX_BYTES){"备份设置文件无效"}
        val result=linkedMapOf<String,Any?>()
        val names=hashSetOf<String>()
        file.inputStream().buffered().use{input->
            val parser=Xml.newPullParser()
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL,false)
            parser.setInput(input,"UTF-8")
            fun next():Int {
                while(true) {
                    val event=parser.nextToken()
                    require(event!=XmlPullParser.DOCDECL && event!=XmlPullParser.ENTITY_REF){"不支持设置XML外部实体"}
                    if(event==XmlPullParser.COMMENT || event==XmlPullParser.IGNORABLE_WHITESPACE ||
                        event==XmlPullParser.TEXT && parser.text.isNullOrBlank())continue
                    return event
                }
            }
            fun exactAttributes(vararg attrs:String) {
                require(parser.attributeCount==attrs.size &&
                    (0 until parser.attributeCount).all{parser.getAttributeName(it) in attrs &&
                        parser.getAttributeNamespace(it).isNullOrEmpty()})
            }
            fun finishTag(tag:String) {
                require(next()==XmlPullParser.END_TAG && parser.name==tag)
            }
            fun text():String {
                // nextText handles ordinary Android escaped ampersands,
                // whitespace and empty string; custom entities disabled.
                require(parser.eventType==XmlPullParser.START_TAG && parser.name=="string")
                return parser.nextText()
            }
            require(next()==XmlPullParser.START_TAG && parser.name=="map")
            exactAttributes()
            while(true) {
                val event=next()
                if(event==XmlPullParser.END_TAG && parser.name=="map")break
                require(event==XmlPullParser.START_TAG && parser.depth==2)
                val type=parser.name
                val key=parser.getAttributeValue(null,"name")?:error("设置项没有名称")
                require(key.isNotBlank()&&names.add(key)&&names.size<=MAX_ENTRIES)
                val value:Any=when(type) {
                    "string"->{exactAttributes("name");text()}
                    "boolean","int","long","float"->{
                        exactAttributes("name","value")
                        val raw=parser.getAttributeValue(null,"value")?:error("设置项没有值")
                        val parsed:Any=when(type) {
                            "boolean"->raw.toBooleanStrictOrNull()?:error("无效布尔设置")
                            "int"->raw.toIntOrNull()?:error("无效整数设置")
                            "long"->raw.toLongOrNull()?:error("无效长整数设置")
                            else->raw.toFloatOrNull()?.takeIf{it.isFinite()}?:error("无效小数设置")
                        }
                        finishTag(type);parsed
                    }
                    "set"->{
                        exactAttributes("name")
                        val values=linkedSetOf<String>()
                        while(true) {
                            val child=next()
                            if(child==XmlPullParser.END_TAG && parser.name=="set")break
                            require(child==XmlPullParser.START_TAG && parser.name=="string" && parser.depth==3)
                            exactAttributes()
                            require(values.add(text()) && values.size<=MAX_ENTRIES)
                        }
                        values
                    }
                    else->error("未知或空值设置类型")
                }
                if(wanted==null||key in wanted)result[key]=value
            }
            require(next()==XmlPullParser.END_DOCUMENT)
        }
        return result
    }
}
