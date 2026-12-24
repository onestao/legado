package io.legado.app.help.readaloud.speech

import io.legado.app.data.entities.HttpTTS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HttpTtsServiceSuggestionsTest {
    private fun source(id: Long, url: String, name: String = "用户自定义名称", header: String? = null) =
        HttpTTS(id = id, name = name, url = url, header = header)

    @Test
    fun directQueryRulesCompareStructureWithoutProviderOrNameAssumptions() {
        val first = source(30, "https://svc.example.test/api/speak?character=青&rate={{speakSpeed/10}}&words={{encodeURIComponent(speakText)}}&auth=first-secret", "任意改名")
        val second = source(10, "https://SVC.EXAMPLE.TEST:443/api/speak?auth=second-secret&words={{encodeURIComponent(speakText)}}&rate={{speakSpeed / 10}}&character=蓝", "另一个名称")
        val third = source(20, "https://svc.example.test/api/speak?character=%E5%86%B0&rate={{speakSpeed/10}}&words={{encodeURIComponent(speakText)}}&auth=", "无认证值")
        val before = listOf(first, second, third).map { it.copy() }
        val suggestions = HttpTtsServiceSuggestions.suggest(listOf(first, second, third))
        assertEquals(listOf(10L, 20L, 30L), suggestions.single().sourceIds)
        assertEquals("HTTP 服务 1", suggestions.single().suggestedName)
        assertEquals(before, listOf(first, second, third))
        listOf("svc.example.test", "first-secret", "second-secret", "character", "任意改名", "另一个名称", "青", "蓝").forEach {
            assertFalse(suggestions.toString().contains(it))
        }
    }

    @Test
    fun differentStaticModelsFormatsAndHeadersStayOpaqueAndDistinctSources() {
        val a = source(1, "http://unit.test:777/synth?request={{speakText}}&who=甲&backend=one&format=mp3&model=one",
            header = """{"Authorization":"Bearer credential-one","Content-Type":"audio/mp3"}""")
        val b = source(2, "http://unit.test:777/synth?request={{speakText}}&who=乙&backend=two&format=wav&model=two",
            header = """{"content-type":"audio/mp3","authorization":"Bearer credential-two"}""")
        val result = HttpTtsServiceSuggestions.suggest(listOf(a, b))
        assertEquals(listOf(1L, 2L), result.single().sourceIds)
        assertFalse(result.toString().contains("credential"))
        assertEquals("http://unit.test:777/synth?request={{speakText}}&who=甲&backend=one&format=mp3&model=one", a.url)
        assertEquals("http://unit.test:777/synth?request={{speakText}}&who=乙&backend=two&format=wav&model=two", b.url)
        assertTrue(HttpTtsServiceSuggestions.suggest(listOf(a, b.copy(header = """{"Authorization":"Bearer credential-two","Content-Type":"application/json"}"""))).isEmpty())
    }

    @Test
    fun sameHostAloneIsNotEnough() {
        val a = source(1, "https://api.test/a?x={{speakText}}&voice=foo")
        val variants = listOf(
            a.copy(id = 2, url = "https://api.test/b?x={{speakText}}&voice=foo"),
            a.copy(id = 3, url = "http://api.test/a?x={{speakText}}&voice=foo"),
            a.copy(id = 4, url = "https://api.test:8443/a?x={{speakText}}&voice=foo"),
            a.copy(id = 5, url = "https://api.test/a?x={{speakText}}&person=foo"),
            a.copy(id = 6, url = "https://api.test/a?x={{encodeURIComponent(speakText)}}&voice=foo"),
            a.copy(id = 7, url = "https://api.test/a?x=literal&voice={{currentToneID}}"),
            a.copy(id = 8, url = "https://different.test/a?x={{speakText}}&voice=foo"),
            a.copy(id = 9, url = "https://api.test/a?x={{speakText}}&voice=foo" + """,{"method":"POST","body":{"x":"{{speakText}}"}}""")
        )
        variants.forEach { assertTrue(HttpTtsServiceSuggestions.suggest(listOf(a, it)).isEmpty()) }
    }

    @Test
    fun duplicateQueryKeysAreNotFlattenedAndRepeatedExactUrlsCanBeGrouped() {
        val a = source(1, "https://api.test/a?x={{speakText}}&option=1&option=2")
        val b = source(2, "https://api.test/a?option=3&x={{speakText}}&option=4")
        val sameUrl = a.copy(id = 3, name = "重复配置，id 不同")
        val oneOptionOnly = source(4, "https://api.test/a?option=3&x={{speakText}}")
        val results = HttpTtsServiceSuggestions.suggest(listOf(a, b, oneOptionOnly, sameUrl))
        assertEquals(listOf(1L, 2L, 3L), results.single().sourceIds)
        val dynamicFirst = source(5, "https://api.test/a?x={{speakText}}&x=literal")
        val dynamicSecond = source(6, "https://api.test/a?x=literal&x={{speakText}}")
        assertTrue(HttpTtsServiceSuggestions.suggest(listOf(dynamicFirst, dynamicSecond)).isEmpty())
    }

    @Test
    fun postJsonObjectAndFormBodyUseActualDynamicSlotsAndStructure() {
        val a = source(1, """https://api.test/speak,{"method":"POST","headers":{"X-Key":"key1"},"body":{"payload":{"sentence":"{{speakText}}","renderMode":"one","voice":"人甲"},"rate":{{String((speakSpeed + 5) / 10 + 4)}}}}""")
        val b = source(2, """https://api.test/speak,{"body":{"rate":{{String((speakSpeed+5)/10+4)}},"payload":{"voice":"人乙","renderMode":"two","sentence":"{{speakText}}"}},"headers":{"x-key":"key2"},"method":"post"}""")
        val sameEndpointDifferentShape = source(3, """https://api.test/speak,{"method":"POST","body":{"sentence":"{{speakText}}","voice":"人丙","rate":{{speakSpeed}}}}""")
        val formA = source(4, """https://api.test/speak,{"method":"POST","body":"tex={{java.encodeURI(java.encodeURI(speakText))}}&spd={{(speakSpeed+5)/10+4}}&voice=one"}""")
        val formB = source(5, """https://api.test/speak,{"method":"POST","body":"voice=two&tex={{java.encodeURI(java.encodeURI(speakText))}}&spd={{(speakSpeed + 5) / 10 + 4}}"}""")
        val result = HttpTtsServiceSuggestions.suggest(listOf(a, b, sameEndpointDifferentShape, formA, formB))
        assertEquals(listOf(listOf(1L, 2L), listOf(4L, 5L)), result.map { it.sourceIds })
        listOf("key1", "key2", "人甲", "人乙", "payload", "sentence").forEach {
            assertFalse(result.toString().contains(it))
        }
    }

    @Test
    fun complexOrUnreliableRulesFallBackToManualWithoutExecution() {
        val rules = listOf(
            "@js:doNotRun(speakText)",
            "<js>doNotRun(speakText)</js>",
            "https://{{currentToneID}}.test/a?q={{speakText}}",
            "https://api.test/{{currentToneID}}?q={{speakText}}",
            "https://api.test/a?q={{speakText;danger()}}",
            "https://api.test/a?q={{speak Text}}",
            "https://api.test/a?q={{speakText}}&r={{speakSpeedspeakSpeed}}",
            "https://api.test/a?q={{speakText}}#fragment",
            "https://private:secret@api.test/a?q={{speakText}}",
            "https://api.test/a?q={{speakText",
            "https://api.test/a?q={{speakText}}&bad=%ZZ",
            """https://api.test/a,{"method":"POST","body":{"x":"{{speakText}}"},"js":"danger()"}""",
            """https://api.test/a,{"method":"POST","body":{"x":"{{speakText}}","x":"literal"}}""",
            """https://api.test/a,{"method":"POST","body":{"x":"{{speakText}}"},"method":"GET"}""",
            """https://api.test/a,{"method":"POST","body":{"x":"{{speakText}}"}, "headers":{"proxy":"http://proxy.test"}}""",
            "wss://api.test/a?q={{speakText}}",
            "https://api.test/a?voice=one"
        )
        rules.forEach { url ->
            val pair = listOf(source(1, url), source(2, url))
            assertTrue(HttpTtsServiceSuggestions.suggest(pair).isEmpty())
        }
        val rule = "https://api.test/a?q={{speakText}}"
        for (candidate in listOf(
            source(3, rule).copy(jsLib = "doNotRun()"),
            source(4, rule).copy(loginUrl = "@js:doNotRun()"),
            source(5, rule).copy(loginCheckJs = "doNotRun()"),
            source(6, rule, header = "@js:doNotRun()")
        )) {
            assertTrue(HttpTtsServiceSuggestions.suggest(listOf(source(1, rule), candidate)).isEmpty())
        }
    }

    @Test
    fun existingMembershipAndAmbiguousIdsAreNeverSuggested() {
        val a = source(6, "https://api.test/a?x={{speakText}}&voice=one")
        val b = a.copy(id = 2)
        val c = a.copy(id = 4)
        val d = a.copy(id = 9)
        val duplicateId = a.copy(url = "https://other.test/b?x={{speakText}}")
        val result = HttpTtsServiceSuggestions.suggest(listOf(a, b, c, d, duplicateId), mapOf(2L to "existing"))
        assertEquals(listOf(4L, 9L), result.single().sourceIds)
        assertTrue(HttpTtsServiceSuggestions.suggest(listOf(a, b), mapOf(2L to "existing")).isEmpty())
    }

    @Test
    fun suggestionsNeverDisplaySensitiveAuthorityPathOrSourceNames() {
        val a = source(1, "https://secret-subdomain.example.test/token-in-path?x={{speakText}}", "secret-source-label")
        val b = a.copy(id = 2)
        val suggestion = HttpTtsServiceSuggestions.suggest(listOf(a, b)).single().toString()
        listOf("secret-subdomain", "token-in-path", "secret-source-label", "example.test").forEach {
            assertFalse(suggestion.contains(it))
        }
    }
}
