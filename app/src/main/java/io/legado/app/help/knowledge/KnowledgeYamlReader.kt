package io.legado.app.help.knowledge

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive

/** Bounded, data-only YAML subset. Scalars remain strings (including leading zero identifiers). */
internal object KnowledgeYamlReader {
    private data class Line(val indent: Int,val text: String, val number: Int)
    fun read(text: String): JsonElement {
        val lines = text.lineSequence().mapIndexedNotNull { index, raw ->
            val source = raw.trimEnd()
            val indent = source.takeWhile { it == ' ' }.length
            require(indent <= 64 && !source.drop(indent).startsWith('\t')) { "YAML 缩进异常" }
            val value = uncomment(source.drop(indent)).trimEnd()
            if (value.isBlank() || value == "---" || value == "...") null else Line(indent,value,index+1)
        }.toList()
        require(lines.size <= 200000) { "YAML 行数超过限制" }
        if (lines.isEmpty()) return JsonObject()
        val reader = Reader(lines)
        val result = reader.block(lines.first().indent, 0)
        require(reader.position == lines.size) { "YAML 有未识别结构，行 "+ lines[reader.position].number }
        return result
    }

    private class Reader(val lines: List<Line>) {
        var position = 0
        private fun next() = lines.getOrNull(position)
        fun block(indent: Int, depth: Int): JsonElement {
            require(depth < 32) { "YAML 嵌套过深" }
            val current = next() ?: return JsonNull.INSTANCE
            require(current.indent == indent) { "YAML 缩进异常，行 "+ current.number }
            return if (isList(current.text)) list(indent, depth) else mapping(indent, depth)
        }
        private fun list(indent:Int,depth:Int): JsonArray {
            val result=JsonArray()
            while (true) {
                val line=next() ?: break
                if(line.indent!=indent || !isList(line.text))break
                position++
                val rest=line.text.removePrefix("-").trim()
                if(rest.isEmpty()) {
                    val nested=next()
                    result.add(if(nested!=null && nested.indent>indent) block(nested.indent,depth+1) else JsonNull.INSTANCE)
                } else {
                    val split=pair(rest)
                    if(split!=null) {
                        val obj=JsonObject()
                        field(obj,split,indent+2,depth+1)
                        val child=next()
                        if(child!=null && child.indent>indent && !isList(child.text)) {
                            val other=mapping(child.indent,depth+1)
                            for((key,value) in other.entrySet()) add(obj,key,value)
                        }
                        result.add(obj)
                    } else result.add(inline(rest,depth+1))
                }
                require(result.size()<=40000) { "YAML 列表太长" }
            }
            return result
        }
        private fun mapping(indent:Int,depth:Int): JsonObject {
            val obj=JsonObject()
            while (true) {
                val line=next() ?: break
                if(line.indent!=indent || isList(line.text))break
                val split=pair(line.text) ?: throw IllegalArgumentException("YAML 未识别键值，行 "+line.number)
                position++
                field(obj,split,indent,depth)
            }
            return obj
        }
        private fun field(obj:JsonObject, split:Pair<String,String>,indent:Int,depth:Int) {
            val (rawKey,rest)=split
            val key=scalar(rawKey)
            require(key.isNotBlank()) { "YAML 键为空" }
            val child=next()
            val value=when {
                rest.isEmpty() -> if(child!=null && (child.indent>indent || child.indent==indent && isList(child.text))) block(child.indent,depth+1) else JsonNull.INSTANCE
                rest in setOf("|","|-","|+",">",">-",">+") -> {
                    val text=mutableListOf<String>()
                    while (true) {
                        val line=next() ?: break
                        if(line.indent<=indent)break
                        text.add(line.text); position++
                    }
                    JsonPrimitive(text.joinToString(if(rest.startsWith(">"))" " else "\n"))
                }
                else -> inline(rest,depth+1)
            }
            add(obj,key,value)
        }
    }

    private fun add(obj:JsonObject,key:String,value:JsonElement) {
        require(!obj.has(key)) { "YAML 重复键：$key" }
        obj.add(key,value)
    }
    private fun isList(text:String) = text=="-" || text.startsWith("- ")
    private fun pair(text:String, requireSpace:Boolean=true):Pair<String,String>? {
        val positions=positions(text, ':')
        val index=positions.firstOrNull { it>0 && (!requireSpace || it==text.lastIndex || text[it+1].isWhitespace()) } ?: return null
        return text.substring(0,index).trim() to text.substring(index+1).trim()
    }
    private fun positions(text:String,target:Char):List<Int> {
        var quote:Char?=null
        var escaped=false
        var nesting=0
        val hits=mutableListOf<Int>()
        for((i,c) in text.withIndex()) {
            if(escaped) { escaped=false;continue }
            if(quote!=null) {
                if(c=='\\' && quote=='"')escaped=true else if(c==quote)quote=null
                continue
            }
            when(c) {
                '\'', '"' -> quote=c
                '[','{' -> nesting++
                ']','}' -> nesting--
                target -> if(nesting==0)hits.add(i)
            }
        }
        return hits
    }
    private fun uncomment(text:String):String {
        val index=positions(text,'#').firstOrNull { it==0 || text[it-1].isWhitespace() }
        return if(index==null)text else text.substring(0,index)
    }
    private fun split(text:String):List<String> {
        val result=mutableListOf<String>();var start=0
        for(i in positions(text,',')) { result.add(text.substring(start,i).trim());start=i+1 }
        result.add(text.substring(start).trim());return result.filter(String::isNotBlank)
    }
    private fun inline(raw:String,depth:Int):JsonElement {
        require(depth<32 && raw.length<=KnowledgeImportParser.MAX_CELL) { "YAML 标量超过限制" }
        val text=raw.trim()
        return when {
            text.startsWith("[") -> {
                require(text.endsWith("]")) { "YAML 引号或列表未闭合" }
                JsonArray().apply { split(text.substring(1,text.lastIndex)).forEach { add(inline(it,depth+1)) } }
            }
            text.startsWith("{") -> {
                require(text.endsWith("}")) { "YAML 映射未闭合" }
                JsonObject().also { obj -> split(text.substring(1,text.lastIndex)).forEach {
                    val p=pair(it,false) ?: throw IllegalArgumentException("YAML 内联键值不完整")
                    add(obj,scalar(p.first),inline(p.second,depth+1))
                } }
            }
            text in setOf("null","Null","NULL","~") -> JsonNull.INSTANCE
            else -> JsonPrimitive(scalar(text))
        }
    }
    private fun scalar(raw:String):String {
        val text=raw.trim()
        if(text.startsWith("'")) {
            require(text.endsWith("'") && text.length>=2) { "YAML 单引号未闭合" }
            return text.substring(1,text.lastIndex).replace("''","'")
        }
        if(text.startsWith("\"")) {
            require(text.endsWith("\"") && text.length>=2) { "YAML 双引号未闭合" }
            return runCatching { com.google.gson.JsonParser.parseString(text).asString }.getOrElse { text.substring(1,text.lastIndex) }
        }
        return text
    }
}
