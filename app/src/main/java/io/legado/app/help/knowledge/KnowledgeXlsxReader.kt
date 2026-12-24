package io.legado.app.help.knowledge

import org.xml.sax.Attributes
import org.xml.sax.helpers.DefaultHandler
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream
import javax.xml.parsers.SAXParserFactory

/** Reads only OOXML data, never resolves relationships outside the archive or evaluates formulas. */
internal object KnowledgeXlsxReader {
    data class Table(val name: String, val rows: List<List<String>>)
    data class Result(val tables: List<Table>, val issues: List<KnowledgeIssue>)

    private const val MAX_INFLATED = 64 * 1024 * 1024
    private const val MAX_ENTRY = 24 * 1024 * 1024

    fun read(bytes: ByteArray, allSheets: Boolean = false): Result {
        val files = unzip(bytes)
        val issues = mutableListOf<KnowledgeIssue>()
        val workbook = requireNotNull(files["xl/workbook.xml"]) { "不是受支持的 XLSX 工作簿" }
        val sheetRefs = mutableListOf<Pair<String, String>>()
        xml(workbook, object : DefaultHandler() {
            override fun startElement(uri: String, localName: String, qName: String, a: Attributes) {
                if (localName == "sheet" && a.getValue("state") != "veryHidden" && a.getValue("state") != "hidden") {
                    val id = (0 until a.length).firstOrNull { a.getLocalName(it) == "id" }?.let(a::getValue)
                    if (id != null) sheetRefs.add((a.getValue("name") ?: id) to id)
                }
            }
        })
        val targets = mutableMapOf<String, String>()
        xml(requireNotNull(files["xl/_rels/workbook.xml.rels"]) { "XLSX 缺少工作表关系" }, object : DefaultHandler() {
            override fun startElement(uri: String, localName: String, qName: String, a: Attributes) {
                if (localName != "Relationship" || a.getValue("TargetMode") == "External") return
                if (a.getValue("Type")?.endsWith("/worksheet") != true) return
                val id = a.getValue("Id") ?: return
                val target = a.getValue("Target") ?: return
                val normalized = if (target.startsWith("/")) target.removePrefix("/") else "xl/$target"
                if (normalized.matches(Regex("xl/worksheets/[^/]+[.]xml"))) targets[id] = normalized
            }
        })
        val shared = mutableListOf<String>()
        files["xl/sharedStrings.xml"]?.let { data ->
            xml(data, object : DefaultHandler() {
                val cell = StringBuilder()
                var active = false
                var text = false
                override fun startElement(uri: String, localName: String, qName: String, a: Attributes) {
                    if (localName == "si") { active = true; cell.setLength(0) }
                    if (localName == "t" && active) text = true
                }
                override fun characters(ch: CharArray, start: Int, length: Int) {
                    if (text) { cell.append(ch, start, length); require(cell.length <= KnowledgeImportParser.MAX_CELL) { "共享字符串过长" } }
                }
                override fun endElement(uri: String, localName: String, qName: String) {
                    if (localName == "t") text = false
                    if (localName == "si") {
                        require(shared.size < 500000) { "共享字符串过多" }
                        shared.add(cell.toString()); active = false
                    }
                }
            })
        }
        require(sheetRefs.size <= 64) { "工作表数超过限制" }
        val tables = sheetRefs.mapNotNull { (name, id) ->
            val file = targets[id]?.let(files::get)
            if (file == null) { issues.add(KnowledgeIssue(name, "缺少本地工作表")); null }
            else Table(name, parseSheet(file, shared, name, issues))
        }
        if (allSheets) return Result(tables, issues)
        if (tables.isEmpty()) return Result(emptyList(), issues + KnowledgeIssue("工作簿", "无可读取工作表"))
        val eligible = tables.mapNotNull { table ->
            val header = table.rows.take(30).maxByOrNull(KnowledgeImportParser::headerScore)
            val family = header?.takeIf { KnowledgeImportParser.headerScore(it) >= 2 }
                ?.let(KnowledgeImportParser::sheetFamily)
            family?.let { table to it }
        }
        if (eligible.isEmpty()) return Result(emptyList(), issues + KnowledgeIssue("工作簿", "未找到可识别工作表，建议 AI 识别"))
        fun rank(t: Table): Int {
            val name = t.name.lowercase()
            val primary = when {
                listOf("全量总表", "汇总", "主表", "总览", "总表", "summary", "master").any(name::contains) -> 1000
                listOf("失败", "重复", "明细", "样本", "日志", "failure", "detail", "duplicate").any(name::contains) -> -1000
                else -> 0
            }
            return primary + (t.rows.take(30).maxOfOrNull(KnowledgeImportParser::headerScore) ?: 0) * 10
        }
        // One primary sheet per record family; supporting tabs often duplicate the primary data.
        val selected = eligible.groupBy({ it.second }, { it.first }).values.map { group -> group.maxByOrNull(::rank)!! }
        val skipped = tables.filterNot { it in selected }
        if (skipped.isNotEmpty()) issues.add(KnowledgeIssue("工作簿", "优先选用主表：" + selected.joinToString { it.name } +
            "；未重复导入其他表：" + skipped.joinToString { it.name } + "。可另行 AI 识别。"))
        return Result(selected, issues)
    }

    private fun unzip(bytes: ByteArray): Map<String, ByteArray> {
        require(bytes.size <= KnowledgeImportParser.MAX_FILE_BYTES) { "压缩文件过大" }
        val entries = linkedMapOf<String, ByteArray>()
        var count = 0
        var total = 0
        ZipInputStream(ByteArrayInputStream(bytes)).use { input ->
            val buffer = ByteArray(8192)
            while (true) {
                val entry = input.nextEntry ?: break
                require(++count <= 256) { "ZIP 条目过多" }
                val name = entry.name
                require(!name.startsWith("/") && '\\' !in name && name.split('/').none { it == ".." } && ':' !in name) { "不安全 ZIP 路径" }
                require(!name.contains("vbaProject", true) && !name.startsWith("xl/externalLinks/", true)) { "不支持宏或外部工作簿链接" }
                val out = ByteArrayOutputStream()
                var size = 0
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    total += n; size += n
                    require(total <= MAX_INFLATED && size <= MAX_ENTRY) { "ZIP 解压大小超过限制" }
                    if (!entry.isDirectory && (name.endsWith(".xml") || name.endsWith(".rels"))) out.write(buffer, 0, n)
                }
                if (out.size() > 0) {
                    require(name !in entries) { "ZIP 中存在重复条目" }
                    entries[name] = out.toByteArray()
                }
                input.closeEntry()
            }
        }
        return entries
    }

    private fun xml(data: ByteArray, handler: DefaultHandler) {
        // OOXML XML is UTF-8 or UTF-16. Reject declarations even if a parser feature differs by Android version.
        val ascii = String(data, Charsets.ISO_8859_1).replace("\u0000", "")
        require(!ascii.contains("<!DOCTYPE", true) && !ascii.contains("<!ENTITY", true)) { "不支持 XML DTD 或实体声明" }
        val factory = SAXParserFactory.newInstance().apply { isNamespaceAware = true }
        val reader = factory.newSAXParser().xmlReader
        reader.setFeature("http://xml.org/sax/features/external-general-entities", false)
        reader.setFeature("http://xml.org/sax/features/external-parameter-entities", false)
        reader.entityResolver = org.xml.sax.EntityResolver { _, _ -> throw IllegalArgumentException("不支持 XML 外部实体") }
        reader.contentHandler = handler
        reader.parse(org.xml.sax.InputSource(ByteArrayInputStream(data)))
    }

    private fun parseSheet(data: ByteArray, shared: List<String>, name: String, issues: MutableList<KnowledgeIssue>): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        xml(data, object : DefaultHandler() {
            var row: MutableList<String>? = null
            var column = 0
            var type = ""
            var activeText = false
            var formula = false
            var formulas = 0
            var rowNumber = 0
            var inCell = false
            var totalCells = 0
            val cell = StringBuilder()
            override fun startElement(uri: String, localName: String, qName: String, a: Attributes) {
                when (localName) {
                    "row" -> {
                        rowNumber = a.getValue("r")?.toIntOrNull() ?: (rows.size+1)
                        require(rowNumber in 1..KnowledgeImportParser.MAX_ROWS && rowNumber > rows.size) { "工作表行数超过限制或顺序异常" }
                        while (rows.size < rowNumber-1) rows.add(emptyList())
                        row = mutableListOf(); column = 0
                    }
                    "c" -> {
                        if (row == null) return
                        val address = a.getValue("r")
                        if (address != null) {
                            val letters = address.takeWhile { it in 'A'..'Z' }
                            require(letters.length in 1..3) { "无效单元格地址" }
                            column = letters.fold(0) { acc, c -> acc * 26 + (c-'A'+1) }-1
                        }
                        require(column in 0 until KnowledgeImportParser.MAX_COLUMNS) { "工作表列数超过限制" }
                        type = a.getValue("t") ?: ""
                        cell.setLength(0); formula = false; inCell = true
                    }
                    "v", "t" -> if (inCell) activeText = true
                    "f" -> if (inCell) { formula = true; formulas++ }
                }
            }
            override fun characters(ch: CharArray, start: Int, length: Int) {
                if (activeText) { cell.append(ch, start, length); require(cell.length <= KnowledgeImportParser.MAX_CELL) { "单元格超过限制" } }
            }
            override fun endElement(uri: String, localName: String, qName: String) {
                when (localName) {
                    "v", "t" -> activeText = false
                    "c" -> {
                        if (!inCell) return
                        val r = row ?: return
                        require(++totalCells <= 1000000) { "工作表单元格过多" }
                        val value = when {
                            formula -> "" // never even trust cached formula data as source identities
                            type == "s" -> shared.getOrNull(cell.toString().toIntOrNull() ?: -1) ?: ""
                            type == "e" -> ""
                            else -> cell.toString()
                        }
                        while (r.size <= column) r.add("")
                        r[column] = value
                        column++; inCell = false; activeText = false
                    }
                    "row" -> { rows.add(row?.toList().orEmpty()); row = null }
                }
            }
            override fun endDocument() {
                if (formulas > 0) issues.add(KnowledgeIssue(name, "已忽略 ${formulas} 个公式单元格（不执行，也不作为身份数据使用）"))
            }
        })
        return rows
    }
}
