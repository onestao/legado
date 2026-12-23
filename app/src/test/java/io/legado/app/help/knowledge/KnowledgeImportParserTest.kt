package io.legado.app.help.knowledge

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class KnowledgeImportParserTest {
    @Test fun yamlRoleListsKeepIdsAliasesAndUnresolvedTargets() {
        val data = """
            meta:
              book_title: 测试书
            roles:
            - id: 0001
              name: 甲
              aliases:
                - 大甲
                - 甲一
              group: 阵营
              voice_pool_group: 青年男声
              voice: 0003
              voice_name: 甲声
              relationships:
                - "友人:乙、未知者"
            - id: b
              name: 乙
              aliases: [乙一, 乙二]
              relationships:
                - from: b
                  to: 0001
                  name: 同伴
        """.trimIndent()
        val draft = KnowledgeImportParser.parse(data.toByteArray(), "roles.yaml", "保持已分配")
        assertEquals("测试书", draft.book.title)
        assertEquals(2, draft.roles.size)
        assertEquals("0001", draft.roles.first().externalId)
        assertEquals("0003", draft.roles.first().voice?.voiceId)
        assertEquals("青年男声", draft.roles.first().voice?.group)
        assertEquals(listOf("大甲", "甲一"), draft.roles.first().aliases)
        assertEquals(3, draft.relations.size)
        assertTrue(draft.relations.any { it.to == "未知者" })
        assertFalse(draft.roles.any { it.name == "未知者" })
        assertEquals("保持已分配", draft.additionalConditions)
        assertTrue(draft.issues.isEmpty())
    }

    @Test fun jsonRoundTripRetainsRolesRelationsReviewsButNotUntrustedIds() {
        val json = """
            {"书籍":{"书名":"故事"},"角色":[{"角色名":"小甲","别名":["甲"],"voice":{"engine":"e","voiceId":"v","displayName":"甲声"}}],
             "关系网":[{"来源角色":"小甲","目标角色":"乙","关系":"同事"}],
             "音色评测":[{"引擎代码":"e","音色ID":"v","显示名":"甲声","声学性别":"女","F0 中位数":210,"推荐场景":["旁白","童话"]}]}
        """.trimIndent()
        val first = KnowledgeImportParser.parse(json.toByteArray(), "data.json")
        assertEquals(3, first.itemCount)
        assertEquals("210", first.voiceReviews.single().metrics["F0 中位数"])
        val encoded = KnowledgeImportParser.exportJson(first)
        val recovered = KnowledgeImportParser.parse(encoded.toByteArray(), "data.json")
        assertEquals(first.roles, recovered.roles)
        assertEquals(first.relations, recovered.relations)
        assertEquals(first.voiceReviews, recovered.voiceReviews)
    }

    @Test fun csvSupportsQuotedNewlinesAndMetricsAndUnknownHeadersRemainForAi() {
        val text = "引擎代码,音色ID,显示名,声学年龄,推荐场景,F0 中位数\nengine,0008,\"声音,名字\",青年,\"旁白\n故事\",195"
        val result = KnowledgeImportParser.parse(text.toByteArray(), "voices.csv")
        assertEquals("0008", result.voiceReviews.single().voice.voiceId)
        assertEquals("声音,名字",result.voiceReviews.single().voice.displayName)
        assertEquals(listOf("旁白","故事"),result.voiceReviews.single().scenes)
        val unknown = "字段甲,字段乙\n甲,乙"
        val fallback = KnowledgeImportParser.parse(unknown.toByteArray(), "unknown.csv")
        assertEquals(0,fallback.itemCount)
        assertTrue(fallback.issues.isNotEmpty())
        assertEquals(unknown,KnowledgeImportParser.textForAi(unknown.toByteArray(),"unknown.csv"))
    }

    @Test fun xlsxChoosesMasterSheetAndIgnoresFormula() {
        val result=KnowledgeImportParser.parse(workbook(),"voices.xlsx")
        assertEquals(1,result.voiceReviews.size)
        assertEquals("007",result.voiceReviews.single().voice.voiceId)
        assertEquals("甲声",result.voiceReviews.single().voice.displayName)
        assertTrue(result.voiceReviews.single().metrics.isEmpty())
        assertTrue(result.issues.any { it.message.contains("公式") })
        val text=KnowledgeImportParser.textForAi(workbook(),"voices.xlsx")
        assertTrue(text.contains("全量总表"))
        assertTrue(text.contains("重复明细"))
        assertFalse(text.contains("DO_NOT_EVALUATE"))
    }

    @Test fun acousticDetailWithoutIdentityColumnsIsNotImportedAsAnotherVoiceTable() {
        val result = KnowledgeImportParser.parse(workbook(detailWithoutIdentity = true), "voices.xlsx")
        assertEquals(1, result.voiceReviews.size)
        assertFalse(result.issues.any { it.message.contains("音色缺少 ID 与名称") })
        assertTrue(result.issues.any { it.message.contains("未重复导入其他表") })
    }

    @Test fun malformedAndUnsafeInputsDoNotProducePartialDrafts() {
        val invalid=listOf(
            "roles:\n- name: 甲\n  aliases: &x [A, B]",
            "roles:\n- name: 甲\n  name: 乙",
            "角色名,性别\n\"甲,男",
            "{\"roles\": [",
            "[".repeat(45) + "]".repeat(45)
        )
        for (value in invalid) {
            val draft=KnowledgeImportParser.parse(value.toByteArray(),"invalid.txt")
            assertEquals(0,draft.itemCount)
            assertTrue(draft.issues.isNotEmpty())
        }
        val dtd=KnowledgeImportParser.parse(workbook(dtd=true),"malformed.xlsx")
        assertEquals(0,dtd.itemCount)
        assertTrue(dtd.issues.isNotEmpty())
        assertTrue(KnowledgeImportParser.textForAi("x".repeat(200).toByteArray(),"x.txt",64).length<=64)
    }

    private fun workbook(dtd:Boolean=false, detailWithoutIdentity:Boolean=false):ByteArray {
        val root = """<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="全量总表" sheetId="1" r:id="rId1"/><sheet name="重复明细" sheetId="2" r:id="rId2"/></sheets></workbook>"""
        val rels = """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/><Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet2.xml"/></Relationships>"""
        val header = """<row r="1"><c r="A1" t="inlineStr"><is><t>引擎代码</t></is></c><c r="B1" t="inlineStr"><is><t>音色ID</t></is></c><c r="C1" t="inlineStr"><is><t>显示名</t></is></c><c r="D1" t="inlineStr"><is><t>F0 中位数</t></is></c></row>"""
        val row = """<row r="2"><c r="A2" t="inlineStr"><is><t>e</t></is></c><c r="B2" t="s"><v>0</v></c><c r="C2" t="inlineStr"><is><r><t>甲</t></r><r><t>声</t></r></is></c><c r="D2"><f>DO_NOT_EVALUATE()</f><v>900</v></c></row>"""
        val sheet = """<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData>$header$row</sheetData></worksheet>"""
        val detail = """<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData><row r="1"><c r="A1" t="inlineStr"><is><t>voice</t></is></c><c r="B1" t="inlineStr"><is><t>声学性别</t></is></c><c r="C1" t="inlineStr"><is><t>发声质量</t></is></c></row><row r="2"><c r="A2" t="inlineStr"><is><t>e_007</t></is></c><c r="B2" t="inlineStr"><is><t>女</t></is></c><c r="C2" t="inlineStr"><is><t>良</t></is></c></row></sheetData></worksheet>"""
        val shared = """<sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><si><t>007</t></si></sst>"""
        return ByteArrayOutputStream().also { bytes ->
            ZipOutputStream(bytes).use { zip ->
                val entries=mapOf("xl/workbook.xml" to if(dtd) "<!DOCTYPE workbook [<!ENTITY x SYSTEM 'file:///invalid'>]>$root" else root,
                    "xl/_rels/workbook.xml.rels" to rels,"xl/sharedStrings.xml" to shared,"xl/worksheets/sheet1.xml" to sheet,"xl/worksheets/sheet2.xml" to if(detailWithoutIdentity) detail else sheet)
                entries.forEach { (name,data)->zip.putNextEntry(ZipEntry(name));zip.write(data.toByteArray());zip.closeEntry() }
            }
        }.toByteArray()
    }
}
