package io.legado.app.help.knowledge

import org.junit.Assert.*
import org.junit.Test

class KnowledgeAiDraftServiceTest {
    private val book=KnowledgeBook(title="测试小说")
    @Test fun permitsOnlySelectedChapterAndLiteralEvidence() {
        val args="""{"roles":[
          {"name":"甲","evidence":[{"chapter":"3","excerpt":"甲认识乙"}]},
          {"name":"剧透人物","evidence":[{"chapter":"99","excerpt":"剧透人物"}]},
          {"name":"乙","evidence":[{"chapter":"3","excerpt":"伪造证据"}]}],
          "relations":[{"from":"甲","to":"乙","name":"认识","evidence":[{"chapter":"3","excerpt":"甲认识乙"}]}]}"""
        val d=KnowledgeAiDraftService.validate(args,book,listOf(KnowledgeAiDraftService.ChapterFragment(3,"第三章","甲认识乙。")),"只分析已读")
        assertEquals(listOf("甲"),d.roles.map { it.name })
        assertEquals("认识",d.relations.single().name)
        assertEquals("第三章",d.roles.single().evidence.single().location)
        assertEquals("只分析已读",d.additionalConditions)
        assertTrue(d.issues.size >= 2)
    }
    @Test fun webEvidenceRequiresExplicitChoiceAndExactUrl() {
        val args="""{"roles":[{"name":"甲","evidence":[{"excerpt":"甲为主角","url":"https://example.org/book"}]}]}"""
        val sources=listOf(KnowledgeEvidence("联网","摘录","甲为主角","https://example.org/book"))
        assertTrue(KnowledgeAiDraftService.validate(args,book,emptyList(),webEvidence=sources).roles.isEmpty())
        val result=KnowledgeAiDraftService.validate(args,book,emptyList(),webEvidence=sources,allowWebEvidence=true)
        assertEquals("甲",result.roles.single().name)
        assertEquals("联网",result.roles.single().evidence.single().source)
    }
    @Test fun fileNormalizationCannotInventMetricsOrUrl() {
        val args="""{"voiceReviews":[{"voice":{"voiceId":"voice-a"},"metrics":{"f0":"90Hz","shimmer":"77"},"evidence":[{"excerpt":"voice-a f0 90Hz","url":"https://evil.example"}]}]}"""
        val d=KnowledgeAiDraftService.validateText(args,book,"test.txt","voice-a f0 90Hz")
        assertEquals(mapOf("f0" to "90Hz"),d.voiceReviews.single().metrics)
        assertEquals("",d.voiceReviews.single().evidence.single().url)
        assertTrue(d.issues.isNotEmpty())
    }
    @Test fun invalidResponseFailsClosed() {
        assertTrue(KnowledgeAiDraftService.validate("garbage",book,emptyList()).roles.isEmpty())
    }
}
