package io.legado.app.help.ai

import android.app.Application
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class AiFreeWebSearchTest {
    @Test fun manualSelectionNeverFallsBack() {
        assertEquals(listOf(AiFreeWebSearch.Engine.DDG),
            AiFreeWebSearch.candidates("ddg", setOf("parallel", "you")))
        assertTrue(AiFreeWebSearch.candidates("unknown", AiFreeWebSearch.defaultPool).isEmpty())
    }

    @Test fun automaticOnlyUsesSelectedPool() {
        assertEquals(listOf(AiFreeWebSearch.Engine.YOU, AiFreeWebSearch.Engine.ANYSEARCH),
            AiFreeWebSearch.candidates("auto", setOf("you", "anysearch", "paid")))
        assertTrue(AiFreeWebSearch.candidates("auto", emptySet()).isEmpty())
        assertEquals(17, AiFreeWebSearch.engines.map { it.id }.toSet().size)
    }

    @Test fun normalizesRestAndStructuredMcpWithoutInventingLinks() {
        val root = JSONObject("""{"structuredContent":{"data":{"results":[
            {"title":"First","url":"https://example.com/a","snippet":"one"},
            {"title":"Duplicate","url":"https://example.com/a","snippet":"two"},
            {"title":"Invalid","url":"javascript:alert(1)"},
            {"title":"No source","content":"text"}
        ]}}}""")
        val hits = AiFreeWebSearch.parseResults(root)
        assertEquals(1, hits.size)
        assertEquals("First", hits.single().title)
        assertEquals("https://example.com/a", hits.single().url)
        assertEquals("one", hits.single().content)
    }

    @Test fun toolErrorWithApparentSourcesIsNotSuccess() {
        val root = JSONObject("""{"isError":true,"content":[{"type":"text","text":"Title: Fake\nURL: https://example.com"}]}""")
        assertTrue(AiFreeWebSearch.parseResults(root).isEmpty())
        assertTrue(AiFreeWebSearch.parseResults(JSONObject("""{"success":false,"data":{"web":[{"title":"Fake","url":"https://example.com"}]}}""")).isEmpty())
    }

    @Test fun keylessQuotaErrorCanArriveAsSuccessfulHttpMcpResult() {
        val rate = JSONObject("""{"isError":false,"structuredContent":{"code":"ip_rate_limit_exceeded","retry_after_seconds":60}}""")
        assertEquals("quota", AiFreeWebSearch.mcpFailureKind(rate))
        assertTrue(AiFreeWebSearch.parseResults(rate).isEmpty())
    }

    @Test fun toutiaoReadsOnlyEmbeddedResultJson() {
        val html = """<script data-for="ala-data">window.T && T.qf({ data: {"title":"Article","article_url":"https://example.com/article","abstract":"excerpt"} });</script>"""
        val result = AiFreeWebSearch.parseHtml(AiFreeWebSearch.Engine.TOUTIAO, html, "https://so.toutiao.com/search")
        assertEquals("https://example.com/article", result.single().url)
        assertEquals("excerpt", result.single().content)
    }

    @Test fun acceptsMcpTextJsonAndLabels() {
        val root = JSONObject().put("content", org.json.JSONArray()
            .put(JSONObject().put("type", "text").put("text",
                """{"results":[{"title":"JSON","url":"https://example.org/one","content":"json"}]}"""))
            .put(JSONObject().put("type", "text").put("text",
                "Title: Text\nURL: https://example.org/two\nText: snippet")))
        val hits = AiFreeWebSearch.parseResults(root)
        assertEquals(listOf("JSON", "Text"), hits.map { it.title })
    }

    @Test fun buildsOnlyKnownMcpArguments() {
        val schema = JSONObject("""{"type":"object","properties":{"query":{"type":"string"},"count":{"type":"integer"},"apiKey":{"type":"string"}},"required":["query"]}""")
        val args = AiFreeWebSearch.mcpArguments(schema, "public", 3)
        assertEquals("public", args.optString("query"))
        assertEquals(3, args.optInt("count"))
        assertFalse(args.has("apiKey"))
        val unsupported = JSONObject("""{"properties":{"query":{"type":"string"}},"required":["query","secret"]}""")
        assertTrue(runCatching { AiFreeWebSearch.mcpArguments(unsupported, "public", 3) }.isFailure)
    }

    @Test fun duckDuckGoDecodesOnlyPublishedRedirectParameter() {
        val html = """<div class="result"><a class="result__a" href="/l/?uddg=https%3A%2F%2Fexample.com%2Farticle">Title</a><a class="result__snippet">Excerpt</a></div>"""
        val hits = AiFreeWebSearch.parseHtml(AiFreeWebSearch.Engine.DDG, html, "https://html.duckduckgo.com/html/")
        assertEquals("https://example.com/article", hits.single().url)
        assertEquals("Excerpt", hits.single().content)
    }

    @Test fun captchaStopsInsteadOfParsingOrBypassing() {
        val html = """<form action="/captcha"></form>"""
        assertTrue(runCatching {
            AiFreeWebSearch.parseHtml(AiFreeWebSearch.Engine.BING, html, "https://www.bing.com/search")
        }.isFailure)
    }
}
