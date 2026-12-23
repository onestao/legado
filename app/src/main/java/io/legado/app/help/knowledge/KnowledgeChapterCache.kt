package io.legado.app.help.knowledge

import java.io.File

/** Read-only counterpart of BookHelp's existing stable and legacy .nb lookup. */
internal object KnowledgeChapterCache {
    sealed interface Read {
        data class Available(val content: String) : Read
        data class Missing(val reason: String) : Read
    }

    fun read(dir: File, candidateNames: Iterable<String>, maxChars: Int): Read {
        require(maxChars > 0)
        var found = false
        var failed = false
        for (name in candidateNames) {
            // Names come from BookHelp; never traverse another cache folder.
            if (File(name).name != name || !name.endsWith(".nb")) continue
            val file = File(dir, name)
            if (!file.exists()) continue
            found = true
            try {
                if (!file.isFile || file.canonicalFile.parentFile != dir.canonicalFile) {
                    failed = true
                    continue
                }
                val text = file.bufferedReader(Charsets.UTF_8).use { reader ->
                    val result = StringBuilder()
                    val buffer = CharArray(minOf(8192, maxChars))
                    while (result.length < maxChars) {
                        val count = reader.read(buffer, 0, minOf(buffer.size, maxChars - result.length))
                        if (count < 0) break
                        if (count == 0) continue
                        result.append(buffer, 0, count)
                    }
                    result.toString()
                }
                if (text.isNotBlank()) return Read.Available(text)
                // Empty stable file should not mask a valid legacy cache.
            } catch (_: Exception) { failed = true }
        }
        return Read.Missing(when {
            failed -> "缓存正文读取失败"
            found -> "缓存存在但正文为空"
            else -> "尚未缓存正文"
        })
    }
}
