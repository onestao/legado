package io.legado.app.help.config

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemePackageManifestPreservationTest {
    @Test fun preservesUnknownNestedValuesAndExplicitNulls() {
        val raw = """{"name":"Theme","dirName":"old","updatedAt":2,"isNightTheme":false,
            "future":{"dirName":"nested","updatedAt":7,"null":null,"array":[true,null,{"n":123456789012345678901234567890}]},
            "config":{"backgroundImgPath":"assets/bg.png","reader":null,"nested":{"a":"β","x":1.2300e-7}}}"""
        val before = JsonParser.parseString(raw).asJsonObject
        before.addProperty("dirName", "safe")
        before.addProperty("updatedAt", 42L)
        val actual = ThemePackageManifestPreservation.rewrite(raw, "safe", 42L)
        assertEquals(before, JsonParser.parseString(actual))
        assertTrue(actual.contains("123456789012345678901234567890"))
        assertTrue(actual.contains("1.2300e-7"))
        assertTrue(actual.contains("\"reader\":null"))
    }

    @Test fun addsOnlyMissingStorageFields() {
        val raw = """{"name":"Theme","isNightTheme":true,"config":null,"future":[]}"""
        assertEquals(
            JsonParser.parseString("""{"name":"Theme","isNightTheme":true,"config":null,"future":[],"dirName":"safe","updatedAt":0}"""),
            JsonParser.parseString(ThemePackageManifestPreservation.rewrite(raw, "safe", 0L))
        )
    }

    @Test fun rejectsAmbiguousOrMalformedInput() {
        for (raw in listOf(
            """{"name":"A","name":"B"}""",
            """{"config":{"future":1,"future":2}}""",
            """{"name":"A"} {}""",
            """{"config":NaN}""",
            """{"config":1,}""",
            """[{}]"""
        )) {
            assertThrows(Exception::class.java) {
                ThemePackageManifestPreservation.rewrite(raw, "safe", 1L)
            }
        }
    }

    @Test fun rejectsUnboundedNestingBeforeRecursiveSerialization() {
        val raw = """{"unknown":""" + "[".repeat(70) + "0" + "]".repeat(70) + "}"
        assertThrows(IllegalArgumentException::class.java) {
            ThemePackageManifestPreservation.rewrite(raw, "safe", 1L)
        }
    }
}
