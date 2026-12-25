package io.legado.app.help.crypto

import java.io.IOException
import java.security.MessageDigest

/** Exact public compatibility schema. No arbitrary preference names, values or XML input. */
internal object BasicBackupProjection {
    const val fileName = "config.xml"
    const val proofName = "legado-public-projection-v1.json"
    const val maxBytes = 64 * 1024
    const val proofMaxBytes = 512
    const val schema = "legacy-basic-settings-v1"
    private val names = listOf("themeMode", "bookshelfLayout", "bookshelfSort", "hideStatusBar",
        "hideNavigationBar", "shareLayout")
    private const val prefix = "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map>\n"
    private const val suffix = "</map>\n"

    // Old near-upstream layout index 1 means grid3, while this fork means compact list.
    // Only index 0 is shared. All other layout values remain inside the encrypted full backup.
    fun project(snapshot: Map<String, *>, include: (String) -> Boolean = { true }): Map<String, Any> =
        names.mapNotNull { key ->
            val value = snapshot[key]
            if (include(key) && valid(key, value)) key to checkNotNull(value) else null
        }.toMap(linkedMapOf())

    private fun valid(key: String, value: Any?): Boolean = when (key) {
        "themeMode" -> value is String && value in setOf("0","1","2","3")
        "bookshelfLayout" -> value is Int && value == 0
        "bookshelfSort" -> value is Int && value in 0..5
        "hideStatusBar", "hideNavigationBar", "shareLayout" -> value is Boolean
        else -> false
    }

    /** Only fixed ASCII whitelist keys and finite enum/int/bool values are interpolated. */
    fun encode(values: Map<String, *>): ByteArray {
        require(values.all { valid(it.key,it.value) })
        return buildString {
            append(prefix)
            for (key in names) {
                val value = values[key] ?: continue
                when(value) {
                    is String -> append("    <string name=\"$key\">$value</string>\n")
                    is Int -> append("    <int name=\"$key\" value=\"$value\" />\n")
                    is Boolean -> append("    <boolean name=\"$key\" value=\"$value\" />\n")
                }
            }
            append(suffix)
        }.toByteArray(Charsets.UTF_8)
    }

    // This deliberately accepts ONLY canonical generated XML, not a general XML grammar.
    // All tokens are a finite set; no DTD, entity, namespace, whitespace variant, duplicate
    // or arbitrary attribute accepted. The ordinary authenticated inner XML has its own parser.
    fun decode(bytes: ByteArray): Map<String, Any> {
        if (bytes.size !in 1..maxBytes) throw IOException("Invalid basic backup configuration")
        val text = bytes.toString(Charsets.UTF_8)
        if (!text.startsWith(prefix) || !text.endsWith(suffix)) throw IOException("Invalid basic backup configuration")
        val rows = text.removePrefix(prefix).removeSuffix(suffix)
        val result = linkedMapOf<String, Any>()
        if (rows.isNotEmpty()) {
            if (!rows.endsWith("\n")) throw IOException("Invalid basic backup configuration")
            for (line in rows.removeSuffix("\n").split("\n")) {
                val match = names.asSequence().flatMap { key ->
                    val candidates: List<Any> = when(key) {
                        "themeMode" -> listOf("0","1","2","3")
                        "bookshelfLayout" -> listOf(0)
                        "bookshelfSort" -> (0..5).toList()
                        else -> listOf(false,true)
                    }
                    candidates.asSequence().map { key to it }
                }.firstOrNull { (key,value) ->
                    encode(mapOf(key to value)).toString(Charsets.UTF_8)
                        .removePrefix(prefix).removeSuffix(suffix).removeSuffix("\n") == line
                } ?: throw IOException("Invalid basic backup configuration")
                if (result.put(match.first,match.second) != null) throw IOException("Duplicate basic backup setting")
            }
        }
        if (!encode(result).contentEquals(bytes)) throw IOException("Noncanonical basic backup configuration")
        return result
    }

    fun proof(publicXml: ByteArray): ByteArray {
        decode(publicXml)
        val sha = MessageDigest.getInstance("SHA-256").digest(publicXml).joinToString("") { "%02x".format(it) }
        return "{\"schema\":\"$schema\",\"version\":1,\"bytes\":${publicXml.size},\"sha256\":\"$sha\"}".toByteArray(Charsets.UTF_8)
    }

    fun verifyProof(publicXml: ByteArray, authenticatedProof: ByteArray) {
        if (!MessageDigest.isEqual(proof(publicXml), authenticatedProof))
            throw IOException("Protected backup public projection does not match authenticated data")
    }
}
