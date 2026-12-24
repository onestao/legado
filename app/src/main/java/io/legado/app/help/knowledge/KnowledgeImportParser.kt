package io.legado.app.help.knowledge

import com.google.gson.Gson
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.text.Normalizer
import java.util.Locale

/** A data-only reader. No database access, execution, network, or AI calls. */
object KnowledgeImportParser {
    internal const val MAX_FILE_BYTES = 12 * 1024 * 1024
    internal const val MAX_ROWS = 10000
    internal const val MAX_COLUMNS = 256
    internal const val MAX_CELL = 32768
    private val gson = Gson()
    private val unsafeYaml = Regex("""(?m)(?:^|[:\[\],]\s*|-\s+)[ \t]*(?:!!|![A-Za-z<]|&[A-Za-z0-9_]|[*][A-Za-z0-9_]|<<:)""")

    fun parse(bytes: ByteArray, sourceName: String, additionalConditions: String = ""): KnowledgeDraft {
        val name = sourceName.substringAfterLast('/').substringAfterLast('\\').take(200)
        val conditions = additionalConditions.take(4000)
        val builder = Builder(name, conditions)
        if (bytes.isEmpty()) return builder.fail("文件为空")
        if (bytes.size > MAX_FILE_BYTES) return builder.fail("文件超过 12 MiB 限制")
        return try {
            if (bytes.size >= 4 && bytes[0] == 80.toByte() && bytes[1] == 75.toByte()) {
                val selected = KnowledgeXlsxReader.read(bytes)
                selected.issues.forEach { builder.issue(it.location, it.message) }
                selected.tables.forEach { builder.table(it.rows, it.name) }
            } else {
                val text = decode(bytes).trimStart('\uFEFF')
                require(text.length <= MAX_FILE_BYTES) { "文本过长" }
                val trimmed = text.trimStart()
                when {
                    trimmed.startsWith("{") || trimmed.startsWith("[") -> {
                        ensureJsonDepth(trimmed)
                        builder.root(JsonParser.parseString(trimmed), "JSON")
                    }
                    else -> {
                        val delimiter = detectDelimiter(text)
                        when {
                            delimiter != null -> builder.table(readDelimited(text, delimiter), "文本表")
                            Regex("""(?m)^\s*[|].+[|]\s*$""").containsMatchIn(text) -> {
                                val rows = text.lineSequence().filter { it.trim().startsWith("|") && it.trim().endsWith("|") }
                                    .map { it.trim().removePrefix("|").removeSuffix("|").split("|").map(String::trim) }
                                    .filterNot { it.all { cell -> cell.matches(Regex("[-: ]+")) } }.take(MAX_ROWS + 1).toList()
                                builder.table(rows, "Markdown 表")
                            }
                            looksYaml(text) -> {
                                require(!unsafeYaml.containsMatchIn(text)) { "不支持 YAML 标签、锚点、别名或合并键" }
                                require(text.lineSequence().none { it.takeWhile(Char::isWhitespace).length > 64 }) { "YAML 嵌套过深" }
                                require(text.lineSequence().count() <= MAX_ROWS * 20) { "YAML 行数过多" }
                                builder.root(KnowledgeYamlReader.read(text), "YAML")
                            }
                            else -> builder.unknownText(text)
                        }
                    }
                }
            }
            builder.result()
        } catch (e: Exception) {
            // Reject the entire malformed input rather than present a misleading partial plan.
            Builder(name, conditions).fail(e.message?.take(200) ?: "无法安全识别该文件")
        }
    }

    fun exportJson(draft: KnowledgeDraft): String = gson.toJson(draft)

    /** Local, bounded extraction for a user-approved AI request; never sends data itself. */
    fun textForAi(bytes: ByteArray, sourceName: String, maxChars: Int = 24000): String {
        require(bytes.size in 1..MAX_FILE_BYTES) { "文件大小超过限制或为空" }
        val limit = maxChars.coerceIn(1, 100000)
        val out = StringBuilder()
        fun append(value: String) {
            if (out.length < limit) out.append(value.take(limit - out.length))
        }
        if (bytes.size >= 4 && bytes[0] == 80.toByte() && bytes[1] == 75.toByte()) {
            val data = KnowledgeXlsxReader.read(bytes, allSheets = true)
            for (table in data.tables) {
                append("工作表：" + table.name + "\n")
                for ((i, row) in table.rows.withIndex()) {
                    if (out.length >= limit) break
                    if (row.any(String::isNotBlank))
                        append("第 " + (i+1) + " 行\t" + row.joinToString("\t") { it.replace('\n', ' ').replace('\t', ' ') } + "\n")
                }
            }
        } else {
            append(decode(bytes).trimStart('\uFEFF'))
        }
        val notice = "\n[内容达到截取上限，剩余资料请分段识别]"
        if (out.length == limit && limit > notice.length) return out.substring(0, limit-notice.length) + notice
        return out.toString()
    }

    private fun decode(bytes: ByteArray): String {
        if (bytes.size >= 2 && ((bytes[0] == 0xff.toByte() && bytes[1] == 0xfe.toByte()) ||
                (bytes[0] == 0xfe.toByte() && bytes[1] == 0xff.toByte()))) return String(bytes, Charsets.UTF_16)
        fun read(charset: Charset): String = charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
        val result = runCatching { read(Charsets.UTF_8) }.getOrElse { read(Charset.forName("GB18030")) }
        require('\u0000' !in result) { "无法识别二进制文件" }
        return result
    }

    private fun ensureJsonDepth(text: String) {
        var depth = 0; var quoted = false; var escaped = false
        for (c in text) {
            if (quoted) {
                if (escaped) escaped = false else if (c == '\\') escaped = true else if (c == '"') quoted = false
            } else when (c) {
                '"' -> quoted = true
                '{', '[' -> { depth++; require(depth <= 40) { "JSON 嵌套过深" } }
                '}', ']' -> depth--
            }
        }
    }

    private fun looksYaml(text: String): Boolean =
        text.lineSequence().filter { it.isNotBlank() && !it.trimStart().startsWith("#") }.take(30).any {
            Regex("""^\s*(?:-\s*)?(?:roles|characters|relations|voiceReviews|voices|meta|book|角色|人物|音色|关系|名称|name|id)\s*:""", RegexOption.IGNORE_CASE).containsMatchIn(it)
        }

    private fun detectDelimiter(text: String): Char? {
        val first = text.lineSequence().filter { it.isNotBlank() }.firstOrNull() ?: return null
        if (first.trimStart().startsWith("|")) return null
        for (d in listOf('\t', ',', '，')) {
            val headers = first.split(d).map(::key)
            if (headers.size >= 2 && headers.count { it in headerKeys } >= 2) return d
        }
        return null
    }

    internal fun readDelimited(text: String, delimiter: Char): List<List<String>> {
        val rows = mutableListOf<List<String>>(); val row = mutableListOf<String>(); val cell = StringBuilder()
        var quote = false; var i = 0
        fun addCell() { require(row.size < MAX_COLUMNS) { "列数超过限制" }; row.add(cell.toString().trim()); cell.setLength(0) }
        fun addRow() { addCell(); if (row.any(String::isNotBlank)) { require(rows.size < MAX_ROWS) { "行数超过限制" }; rows.add(row.toList()) }; row.clear() }
        while (i < text.length) {
            val c = text[i++]
            when {
                c == '"' && quote && i < text.length && text[i] == '"' -> { cell.append('"'); i++ }
                c == '"' && (quote || cell.isEmpty()) -> quote = !quote
                !quote && c == delimiter -> addCell()
                !quote && (c == '\n' || c == '\r') -> { if (c == '\r' && i < text.length && text[i] == '\n') i++; addRow() }
                else -> cell.append(c)
            }
            require(cell.length <= MAX_CELL) { "单元格超过限制" }
        }
        require(!quote) { "表格引号未闭合" }
        if (cell.isNotEmpty() || row.isNotEmpty()) addRow()
        return rows
    }

    private fun key(raw: String) = Normalizer.normalize(raw.removePrefix("\uFEFF"), Normalizer.Form.NFKC)
        .lowercase(Locale.ROOT).replace(Regex("""[\s_\-()（）·]+"""), "")
    private val headerKeys = setOf("name","角色名称","角色名","姓名","人物","名称","显示名","音色名","音色名称","音色id","voiceid","toneid","engine","引擎代码","引擎","gender","性别","年龄","声学性别","声学年龄","description","描述","关系","from","to","来源角色","目标角色","关系名称","quality","发声质量","代号").map(::key).toSet()
    internal fun headerScore(row: List<String>) = row.count { key(it) in headerKeys }
    internal fun isReviewHeader(row: List<String>) = row.any { key(it) in setOf("声学性别","声学年龄","发声质量","音色id","toneid","voiceid","音色名","音色名称") } &&
        row.any { key(it) in setOf("引擎代码","引擎","engine","音色id","voiceid","toneid") }

    /** Require an actual identity or endpoint header, not simply acoustic metric columns. */
    internal fun sheetFamily(row: List<String>): String? {
        val fields = row.map(::key).toSet()
        if (fields.any { it in setOf("from","fromname","来源角色","起点","角色a") } &&
            fields.any { it in setOf("to","toname","目标角色","终点","角色b") }) return "relation"
        if (isReviewHeader(row)) return "voice"
        if (fields.any { it in setOf("name","角色名","角色名称","人物名称","姓名","人物","名称") }) return "role"
        return null
    }

    private class Fields(val obj: JsonObject) {
        val all = obj.entrySet().associate { key(it.key) to it.value }
        fun get(vararg aliases: String): JsonElement? = aliases.firstNotNullOfOrNull {
            all[key(it)]?.takeUnless { v -> v.isJsonNull || v.isJsonPrimitive && v.asString.isBlank() }
        }
        fun text(vararg aliases: String): String = get(*aliases)?.let { scalar(it) }.orEmpty()
        fun list(vararg aliases: String): List<String> = strings(get(*aliases))
        fun child(vararg aliases: String): Fields? = get(*aliases)?.takeIf { it.isJsonObject }?.asJsonObject?.let(::Fields)
    }

    private fun scalar(value: JsonElement?): String = if (value == null || value.isJsonNull || !value.isJsonPrimitive) "" else value.asString.trim().take(MAX_CELL)
    private fun strings(value: JsonElement?): List<String> {
        if (value == null || value.isJsonNull) return emptyList()
        if (value.isJsonArray) return value.asJsonArray.mapNotNull { scalar(it).takeIf(String::isNotBlank) }.take(1000)
        val s = scalar(value)
        return s.removePrefix("[").removeSuffix("]").split(Regex("""[,，;；\n]"""))
            .map { it.trim().removeSurrounding("'").removeSurrounding("\"") }.filter(String::isNotBlank).take(1000)
    }

    private class Builder(val source: String, val conditions: String) {
        var book = KnowledgeBook()
        val roles = mutableListOf<KnowledgeRole>(); val relations = mutableListOf<KnowledgeRelation>()
        val reviews = mutableListOf<KnowledgeVoiceReview>(); val issues = mutableListOf<KnowledgeIssue>()
        fun issue(loc: String, msg: String) { if (issues.size < MAX_ROWS) issues.add(KnowledgeIssue(loc.take(250), msg.take(MAX_CELL))) }
        fun fail(msg: String): KnowledgeDraft { issue("文件",msg); return result() }
        fun result(): KnowledgeDraft {
            if (roles.isEmpty() && relations.isEmpty() && reviews.isEmpty() && issues.isEmpty()) issue("文件","未找到可识别数据，请尝试 AI 识别")
            return KnowledgeDraft(book=book, roles=roles.toList(), relations=relations.toList(), voiceReviews=reviews.toList(), issues=issues.toList(), sourceName=source, additionalConditions=conditions)
        }
        private fun evidence(f: Fields, loc: String): List<KnowledgeEvidence> {
            val explicit = f.get("evidence","证据")
            val out = explicit?.takeIf { it.isJsonArray }?.asJsonArray?.mapNotNull {
                if (!it.isJsonObject) null else Fields(it.asJsonObject).let { e ->
                    KnowledgeEvidence(e.text("source","来源").ifBlank { source }, e.text("location","位置").ifBlank { loc },
                        e.text("excerpt","原文"), e.text("url","链接").takeIf { u -> u.startsWith("https://") || u.startsWith("http://") }.orEmpty(), e.text("chapter","章节"))
                }
            }.orEmpty().take(50)
            return out.ifEmpty { listOf(KnowledgeEvidence(source=source,location=loc,chapter=f.text("chapter","章节"))) }
        }
        private fun hint(f: Fields, role: Boolean): KnowledgeVoiceHint? {
            val h = f.child("voice","voiceHint","音色","voiceRoute") ?: f
            val id = h.text("voiceId","toneID","音色ID","发言人ID","speakerId").ifBlank { if (role) f.text("voice") else h.text("id") }
            val display = h.text("displayName","voice_name","音色名","音色名称","显示名","speakerName").ifBlank { if (!role) h.text("name","名称") else "" }
            val engine = h.text("engine","engineCode","引擎代码","引擎","provider","服务商")
            if (id.isBlank() && display.isBlank() && engine.isBlank()) return null
            val voiceGroup = if (role && h === f) h.text("voice_pool_group","音色组") else h.text("group","voice_pool_group","音色组")
            return KnowledgeVoiceHint(engine,id,display,voiceGroup.ifBlank { f.text("voice_pool_group") },
                h.text("language","语言"),h.text("mode","在线/离线","引擎类型").ifBlank { h.text("离线模型大小").let { if (it.startsWith("在线")) "online" else if (it.isNotBlank()) "offline" else "" } },
                h.text("modelVersion","版本","模型版本"),h.text("modelFingerprint","模型指纹"))
        }
        private fun role(f: Fields, loc: String) {
            val name = f.text("name","角色名","角色名称","人物名称","姓名","人物","名称")
            if (name.isBlank()) { issue(loc,"角色缺少名称"); return }
            val id = f.text("externalId","id","角色ID")
            require(roles.size < MAX_ROWS) { "角色行数超过限制" }
            roles.add(KnowledgeRole(id,name,f.list("aliases","alias","别名","曾用名"),f.text("gender","性别"),
                f.text("age","age_group","年龄","年龄段"),f.text("group","阵营","分组"),f.text("roleType","role_type","角色类型","重要程度"),
                f.text("identity","身份"),f.text("description","简介","描述","生平"),hint(f,true),evidence(f,loc)))
            val raw = f.get("relationships","relations","关系")
            if (raw != null && raw.isJsonArray) for ((idx,item) in raw.asJsonArray.withIndex()) {
                if (item.isJsonObject) relation(Fields(item.asJsonObject), "$loc / 关系 "+(idx+1),id.ifBlank { name })
                else relationText(id.ifBlank { name }, scalar(item), loc)
            } else if (raw != null && raw.isJsonObject) {
                for ((label, targets) in raw.asJsonObject.entrySet()) {
                    val values = strings(targets)
                    if (values.isEmpty()) issue(loc, "未识别关系：$label")
                    else for (target in values) relationText(id.ifBlank { name }, "$label:$target", loc)
                }
            } else if (raw != null) for (item in strings(raw)) relationText(id.ifBlank { name }, item,loc)
        }
        private fun relationText(from: String, raw: String, loc: String) {
            val s=raw.trim(); val sep=s.indexOfFirst { it==':' || it=='：' }
            if (sep <= 0 || sep == s.lastIndex) { issue(loc,"未识别关系：$s"); return }
            val label=s.substring(0,sep).trim()
            val targets=s.substring(sep+1).split('、').map(String::trim).filter(String::isNotBlank)
            for (target in targets) {
                require(relations.size < MAX_ROWS*4) { "关系列数超过限制" }
                relations.add(KnowledgeRelation(from,target,label,evidence=listOf(KnowledgeEvidence(source,loc,s))))
            }
        }
        private fun relation(f: Fields, loc:String, defaultFrom:String = "") {
            val from=f.text("from","fromName","来源角色","起点","角色A").ifBlank { defaultFrom }
            val to=f.text("to","toName","target","targetName","目标角色","终点","角色B")
            val name=f.text("relationName","name","关系名称","关系","relation","label")
            if (from.isBlank() || to.isBlank() || name.isBlank()) { issue(loc,"关系缺少起点、终点或名称"); return }
            require(relations.size < MAX_ROWS*4) { "关系列数超过限制" }
            relations.add(KnowledgeRelation(from,to,name,f.text("type","relationType","关系类别","关系属性"),f.text("description","描述"),f.text("strength","强度").toIntOrNull()?.takeIf { it in 0..100 },evidence(f,loc)))
        }
        private fun review(f: Fields, loc: String) {
            val h = hint(f,false)
            if (h==null || (h.voiceId.isBlank() && h.displayName.isBlank())) { issue(loc,"音色缺少 ID 与名称"); return }
            require(reviews.size < MAX_ROWS) { "音色行数超过限制" }
            val metrics= linkedMapOf<String,String>()
            f.child("metrics","声学指标")?.obj?.entrySet()?.forEach { (k,v)-> scalar(v).takeIf(String::isNotBlank)?.let { metrics[k.take(100)]=it } }
            f.obj.entrySet().forEach { (k,v) ->
                if (Regex("""(?i)(?:f0|f[123](?:\W|$)|hnr|jitter|shimmer|音域|字/秒|语速|采样率|声学质量分|有效样本|起伏度|syllable|duration|sample)""").containsMatchIn(k))
                    scalar(v).takeIf { it.isNotBlank() && it != "—" }?.let { metrics[k.take(100)]=it }
            }
            reviews.add(KnowledgeVoiceReview(h,f.text("gender","声学性别","性别"),f.text("age","声学年龄","年龄感","年龄段"),
                f.text("style","综合类型","类型建议","类型","风格"),f.text("quality","发声质量","音质"),
                f.list("scenes","推荐场景","适用场景"),(f.list("tags","模型标签（包内）","包内标签","标签") + f.list("代号","声学建议","听辨重点")).distinct(),
                f.text("confidence","综合置信度","置信度"),metrics,evidence(f,loc)))
        }
        private fun classify(f:Fields,loc:String) {
            when {
                f.text("from","fromName","来源角色","角色A").isNotBlank() && f.text("to","toName","目标角色","角色B").isNotBlank() -> relation(f,loc)
                f.text("音色ID","voiceId","toneID","声学性别","发声质量","音色名称").isNotBlank() || f.child("voice") != null && f.text("name","角色名").isBlank() -> review(f,loc)
                f.text("name","角色名","角色名称","姓名","人物","名称").isNotBlank() -> role(f,loc)
                else -> issue(loc,"未知行结构，需要 AI 或手工确认")
            }
        }
        fun root(root:JsonElement,loc:String) {
            if (root.isJsonArray) { array(root,loc,::classify);return }
            if (!root.isJsonObject) { issue(loc,"不是结构化对象");return }
            val f=Fields(root.asJsonObject)
            val meta=f.child("meta","book","书籍") ?: f
            book=KnowledgeBook(meta.text("title","book_title","bookName","书名"),meta.text("author","作者"),meta.text("edition","版本","source"),meta.text("coverage","覆盖范围"))
            var found=false
            for ((aliases,fn) in listOf(
                arrayOf("roles","characters","角色","人物","角色列表") to { row:Fields,p:String -> role(row,p) },
                arrayOf("relations","relationships","关系","关系网") to { row:Fields,p:String -> relation(row,p) },
                arrayOf("voiceReviews","voices","voice_reviews","音色","音色评测") to { row:Fields,p:String -> review(row,p) })) {
                f.get(*aliases)?.let { array(it,"$loc / "+aliases.first(),fn);found=true }
            }
            if (!found) {
                val rows=f.get("data","items","rows","records","列表","数据")
                if (rows != null) array(rows,loc,::classify) else classify(f,loc)
            }
        }
        private fun array(value:JsonElement,loc:String,fn:(Fields,String)->Unit) {
            if (!value.isJsonArray) { issue(loc,"预期为记录列表");return }
            require(value.asJsonArray.size() <= if (loc.endsWith("/ relations")) MAX_ROWS*4 else MAX_ROWS) { "记录数超过限制" }
            value.asJsonArray.forEachIndexed { i,v ->
                val p="$loc #"+(i+1)
                if (v.isJsonObject) fn(Fields(v.asJsonObject),p) else issue(p,"记录不是对象")
            }
        }
        fun table(rows:List<List<String>>,sheet:String) {
            val hi=rows.take(30).indices.maxByOrNull { headerScore(rows[it]) } ?: return
            val header=rows[hi]
            if (headerScore(header)<2) { issue(sheet,"未识别表头，需要手工或 AI 确认");return }
            val normalized=header.map(::key)
            val duplicates=normalized.filter(String::isNotBlank).groupingBy { it }.eachCount().filterValues { it>1 }.keys
            if(duplicates.isNotEmpty()) { issue(sheet,"表头重复，需要确认："+duplicates.joinToString());return }
            val voice=isReviewHeader(header)
            for (i in hi+1 until rows.size) {
                val row=rows[i]
                if(row.all(String::isBlank))continue
                val obj=JsonObject()
                for(j in header.indices) if(header[j].isNotBlank()) obj.addProperty(header[j],row.getOrElse(j){""}.take(MAX_CELL))
                val f=Fields(obj); val loc="$sheet / 第 "+(i+1)+" 行"
                if(voice)review(f,loc) else classify(f,loc)
            }
        }
        fun unknownText(text:String) {
            issue("文本","未识别结构，建议使用 AI 转换后预览")
            text.lineSequence().take(2000).forEachIndexed { i,line -> if(line.isNotBlank()) issue("第 "+(i+1)+" 行",line.take(1000)) }
            if(text.lineSequence().count()>2000) issue("文本","余下内容需分段 AI 识别")
        }
    }
}
