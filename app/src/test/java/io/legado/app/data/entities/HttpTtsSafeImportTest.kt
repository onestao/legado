package io.legado.app.data.entities

import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HttpTtsSafeImportTest {
    private val speakers = """[{"groupName":"女声","items":[{"speakerName":"甲","toneID":"001"}]}]"""
    private val emotions = """[{"emotionName":"喜欢","emotionTag":"happy"}]"""
    private val base = """"name":"Demo","url":"http://example.invalid/{{speakText}}""""
    private val gson = Gson()

    @Test
    fun nativeAndLegacyCatalogsHaveSameIdentitiesAndKeepTemplatedUrl() {
        val native = HttpTTS.fromJson(
            """{$base,"speakersJson":$speakers,"emotionsJson":$emotions,"enabledCookieJar":true}"""
        ).getOrThrow()
        val legacy = HttpTTS.fromJson(
            """{$base,"speakersJson":${gson.toJson(speakers)},"emotionsJson":${gson.toJson(emotions)},"enabledCookieJar":true}"""
        ).getOrThrow()
        assertTrue(native.equal(legacy))
        assertEquals("http://example.invalid/{{speakText}}", native.url)
        assertEquals(setOf("001"), HttpTTS.catalogIds(native.speakersJson, HttpTTS.Catalog.SPEAKERS))
        assertEquals(setOf("happy"), HttpTTS.catalogIds(native.emotionsJson, HttpTTS.Catalog.EMOTIONS))
        assertEquals(true, HttpTTS.fromJson(gson.toJson(native)).getOrThrow().enabledCookieJar)
    }

    @Test
    fun omittedCatalogAndCookiesPreserveExistingButExplicitEmptyAndFalseAreDistinct() {
        val previous = HttpTTS(id = 88, speakersJson = speakers, emotionsJson = emotions, enabledCookieJar = true)
        val sparse = HttpTTS.parseImport("""{$base,"id":88}""").getOrThrow().mergeWith(previous)
        assertEquals(88L, sparse.id)
        assertEquals(previous.speakersJson, sparse.speakersJson)
        assertEquals(previous.emotionsJson, sparse.emotionsJson)
        assertEquals(true, sparse.enabledCookieJar)
        val explicit = HttpTTS.parseImport(
            """{$base,"id":88,"speakersJson":[],"enabledCookieJar":false}"""
        ).getOrThrow().mergeWith(previous)
        assertEquals("[]", explicit.speakersJson)
        assertEquals(previous.emotionsJson, explicit.emotionsJson)
        assertFalse(explicit.enabledCookieJar ?: true)
    }

    @Test
    fun malformedCatalogFailsInsteadOfClearingAnExistingVoice() {
        listOf("null", "true", """["tone"]""", """[{"items":"bad"}]""", gson.toJson("[broken"))
            .forEach { field ->
                assertTrue(HttpTTS.parseImport("""{$base,"speakersJson":$field}""").isFailure)
            }
        assertTrue(HttpTTS.parseImport("""{"name":"Demo","url":" "}""").isFailure)
    }

    @Test
    fun manyIdlessItemsGetUniqueIdsAndReservationPredicateSkipsConflicts() {
        val raw = (1..80).joinToString(",", "[", "]") { """{$base}""" }
        val entries = HttpTTS.parseImportArray(raw).getOrThrow()
        assertEquals(80, entries.map { it.source.id }.toSet().size)
        entries.forEach { assertNull(it.explicitId) }
        val reserved = mutableListOf<Long>()
        val allocation = HttpTTS.nextId { candidate ->
            if (reserved.size == 2) false else { reserved.add(candidate); true }
        }
        assertTrue(allocation !in reserved)
        assertEquals(-42L, HttpTTS.parseImport("""{$base,"id":-42}""").getOrThrow().explicitId ?: 0L)
    }
}
