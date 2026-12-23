package io.legado.app.help.knowledge

import org.junit.Assert.*
import org.junit.Test

class KnowledgeChapterDraftProtocolTest {
    private val book = KnowledgeBook(title="原创测试")
    private fun chunk(index: Int, title: String, body: String) =
        KnowledgeChapterDraftProtocol.chunks(KnowledgeAiDraftService.ChapterFragment(index,title,body),12000).single()

    @Test fun stripsOnlyLeadingExactHeadingAndPreservesOffsets() {
        val text = "\uFEFF陆掌柜收徒\r\n\r\n陆明来到门前。\n陆掌柜收徒\n正文继续。"
        val fragment = KnowledgeAiDraftService.ChapterFragment(0,"陆掌柜收徒",text)
        val c = KnowledgeChapterDraftProtocol.chunks(fragment,12000).single()
        assertEquals(text.indexOf("陆明"),c.offset)
        assertTrue(c.text.contains("陆掌柜收徒\n正文继续"))
        assertEquals(c.text,text.substring(c.offset))
        assertTrue(KnowledgeChapterDraftProtocol.chunks(fragment.copy(content="陆掌柜收徒\n"),12000).isEmpty())
        val matching = """{"roles":[{"id":"r1","name":"陆明","assertions":[],"evidence":[{"chapter":0,"excerpt":"陆明来到门前。"}]}],"relations":[],"identityLinks":[]}"""
        val role = KnowledgeChapterDraftProtocol.decode(matching,book,c,emptyList(),"").roles.single()
        assertEquals(text.indexOf("陆明"),role.evidence.single().startOffset)
        assertEquals(text.indexOf("陆明")+"陆明来到门前。".length,role.evidence.single().endOffset)
    }

    @Test fun chunkCoverageRetainsExactOriginalAndOverlap() {
        val text = (1..1000).joinToString("\n") { "这是第 ${it} 段原文。😃" }
        val parts = KnowledgeChapterDraftProtocol.chunks(KnowledgeAiDraftService.ChapterFragment(2,"标题",text),1000,120)
        assertTrue(parts.size > 1)
        assertEquals(0,parts.first().offset)
        assertEquals(text.length,parts.last().offset+parts.last().text.length)
        parts.forEach { assertEquals(it.text,text.substring(it.offset,it.offset+it.text.length)) }
        parts.zipWithNext().forEach { (a,b) -> assertTrue(b.offset <= a.offset+a.text.length); assertTrue(b.offset>a.offset) }
    }

    @Test fun cannotUseTitleFabricatedOffsetOrUnselectedChapter() {
        val c=chunk(0,"陆明是陈禾师父","陆明是陈禾师父\n\n陆明来到门口。陈禾正在读书。")
        val args="""{"roles":[{"id":"a","name":"陆明","assertions":[],"evidence":[{"chapter":0,"excerpt":"陆明来到门口。"}]},
        {"id":"b","name":"陈禾","assertions":[],"evidence":[{"chapter":0,"excerpt":"陈禾正在读书。"}]}],
        "relations":[{"from":"a","to":"b","name":"师父","factuality":"confirmed","evidence":[{"chapter":0,"excerpt":"陆明是陈禾师父"}]},
        {"from":"a","to":"b","name":"朋友","factuality":"confirmed","evidence":[{"chapter":0,"excerpt":"陆明来到门口。陈禾正在读书。","startOffset":0}]},
        {"from":"a","to":"b","name":"认识","factuality":"confirmed","evidence":[{"chapter":1,"excerpt":"陆明来到门口。陈禾正在读书。"}]}],"identityLinks":[]}"""
        val d=KnowledgeChapterDraftProtocol.decode(args,book,c,emptyList(),"")
        assertEquals(2,d.roles.size)
        assertTrue(d.relations.isEmpty())
        assertTrue(d.issues.size >= 3)
    }

    @Test fun cooccurrenceDenialRumorAndMissingOrDuplicateVerdictCannotBecomeConfirmedFact() {
        val c=chunk(0,"陆掌柜收徒","陆明来到门口。陈禾正在读书。邻人说陈禾也许是陆明的徒弟，陆明说陈禾不是我徒弟。")
        val args="""{"roles":[{"id":"a","name":"陆明","assertions":[],"evidence":[{"chapter":0,"excerpt":"陆明来到门口。"}]},
        {"id":"b","name":"陈禾","assertions":[],"evidence":[{"chapter":0,"excerpt":"陈禾正在读书。"}]}],
        "relations":[{"from":"a","to":"b","name":"朋友","factuality":"confirmed","evidence":[{"chapter":0,"excerpt":"陆明来到门口。陈禾正在读书。"}]},
        {"from":"a","to":"b","name":"师父","factuality":"confirmed","evidence":[{"chapter":0,"excerpt":"陆明说陈禾不是我徒弟。"}]},
        {"from":"a","to":"b","name":"导师","factuality":"rumor","evidence":[{"chapter":0,"excerpt":"邻人说陈禾也许是陆明的徒弟"}]}],"identityLinks":[]}"""
        val d=KnowledgeChapterDraftProtocol.decode(args,book,c,emptyList(),"")
        assertEquals(3,d.relations.size)
        val verdict="""{"checks":[{"id":"r-0","verdict":"unsupported","factuality":"uncertain"},
        {"id":"r-1","verdict":"supported","factuality":"confirmed"},{"id":"r-2","verdict":"supported","factuality":"confirmed"}]}"""
        val out=KnowledgeChapterDraftProtocol.adjudicate(d,emptyList(),verdict)
        assertTrue(out.relations.isEmpty())
        assertEquals(3,out.unconfirmedRelations.size)
        val mistaken = """{"checks":[{"id":"r-0","verdict":"supported","factuality":"confirmed"}]}"""
        assertTrue(KnowledgeChapterDraftProtocol.adjudicate(d,emptyList(),mistaken).relations.isEmpty())
        val duplicate="""{"checks":[{"id":"r-0","verdict":"supported","factuality":"confirmed"},{"id":"r-0","verdict":"supported","factuality":"confirmed"}]}"""
        assertTrue(KnowledgeChapterDraftProtocol.adjudicate(d,emptyList(),duplicate).relations.isEmpty())
        assertTrue(KnowledgeChapterDraftProtocol.adjudicate(d,emptyList(),null).relations.isEmpty())
    }

    @Test fun scopedCandidateAliasAndAttributeRequireEvidenceAndIndependentVerification() {
        val c=chunk(0,"卷一","东巷掌柜陆明，旧名阿舟，今日接过东铺印章。")
        val args="""{"roles":[{"id":"a","name":"陆明","evidence":[{"chapter":0,"excerpt":"东巷掌柜陆明，旧名阿舟"}],
        "assertions":[{"field":"identity","value":"东巷掌柜","factuality":"confirmed","evidence":[{"chapter":0,"excerpt":"东巷掌柜陆明"}]},
        {"field":"alias","value":"阿舟","factuality":"confirmed","evidence":[{"chapter":0,"excerpt":"陆明，旧名阿舟"}]},
        {"field":"gender","value":"女","factuality":"confirmed","evidence":[{"chapter":0,"excerpt":"东巷掌柜陆明"}]}]},
        {"id":"b","name":"阿舟","assertions":[],"evidence":[{"chapter":0,"excerpt":"陆明，旧名阿舟"}]}],
        "relations":[],"identityLinks":[{"from":"a","to":"b","kind":"same","evidence":[{"chapter":0,"excerpt":"陆明，旧名阿舟"}]}]}"""
        val d=KnowledgeChapterDraftProtocol.decode(args,book,c,emptyList(),"")
        assertEquals("c0o0:a",d.roles.first().externalId)
        assertEquals("c0o0:b",d.identityLinks.single().to)
        assertEquals("",d.roles.first().identity)
        val verdict="""{"checks":[{"id":"i-0","verdict":"supported","factuality":"confirmed"},
        {"id":"a-0-0","verdict":"supported","factuality":"confirmed"},{"id":"a-0-1","verdict":"supported","factuality":"confirmed"},
        {"id":"a-0-2","verdict":"unsupported","factuality":"uncertain"}]}"""
        val out=KnowledgeChapterDraftProtocol.adjudicate(d,emptyList(),verdict)
        assertEquals("same",out.identityLinks.single().kind)
        assertEquals("东巷掌柜",out.roles.first().identity)
        assertEquals(listOf("阿舟"),out.roles.first().aliases)
        assertEquals("",out.roles.first().gender)
        assertEquals("uncertain",out.roles.first().assertions.last().factuality)
    }

    @Test fun matchingNamesAloneNotEnoughEvenIfVerifierOverclaims() {
        val previous=KnowledgeRole(externalId="c0o0:a",name="陆明",identity="东巷掌柜")
        val c=chunk(1,"卷二","西巷也有一位陆明。")
        val args="""{"roles":[{"id":"a","name":"陆明","assertions":[],"evidence":[{"chapter":1,"excerpt":"西巷也有一位陆明。"}]}],
        "relations":[],"identityLinks":[{"from":"a","to":"c0o0:a","kind":"same","evidence":[{"chapter":1,"excerpt":"西巷也有一位陆明。"}]}]}"""
        val d=KnowledgeChapterDraftProtocol.decode(args,book,c,listOf(previous),"")
        val verdict="""{"checks":[{"id":"i-0","verdict":"supported","factuality":"confirmed"}]}"""
        assertEquals("uncertain",KnowledgeChapterDraftProtocol.adjudicate(d,listOf(previous),verdict).identityLinks.single().kind)
    }

    @Test fun revealChapterIsCurrentEvenWhenStoryEffectiveEarlier() {
        val c=chunk(3,"卷四","叙述者明确揭晓，陈禾从第一回起就已拜东巷陆明为师。")
        val args="""{"roles":[{"id":"a","name":"陆明","assertions":[],"evidence":[{"chapter":3,"excerpt":"陈禾从第一回起就已拜东巷陆明为师"}]},
        {"id":"b","name":"陈禾","assertions":[],"evidence":[{"chapter":3,"excerpt":"陈禾从第一回起就已拜东巷陆明为师"}]}],
        "relations":[{"from":"a","to":"b","name":"师父","factuality":"confirmed","effectiveFromChapter":0,"evidence":[{"chapter":3,"excerpt":"陈禾从第一回起就已拜东巷陆明为师"}]}],"identityLinks":[]}"""
        val d=KnowledgeChapterDraftProtocol.decode(args,book,c,emptyList(),"")
        val v="""{"checks":[{"id":"r-0","verdict":"supported","factuality":"confirmed"}]}"""
        val edge=KnowledgeChapterDraftProtocol.adjudicate(d,emptyList(),v).relations.single()
        assertEquals(3,edge.revealChapter)
        assertEquals(0,edge.effectiveFromChapter)
    }
}
