package io.legado.app.help.knowledge

import io.legado.app.help.ai.AiFreeWebSearch
import io.legado.app.help.config.AppConfig

/** Optional network supplementation: only public bibliographic query, not book content or notes. */
object KnowledgeWebEvidence {
    suspend fun fetch(book: KnowledgeBook): List<KnowledgeEvidence> {
        require(AppConfig.aiFreeSearchEnabled) { "请先在 AI 设置启用免费联网搜索" }
        require(book.title.isNotBlank()) { "当前书籍没有名称" }
        val query = listOf(book.title, book.author, "小说 人物关系").filter { it.isNotBlank() }
            .joinToString(" ").take(220)
        val response = AiFreeWebSearch.search(query, 5)
        require(response.optBoolean("ok")) { "联网补查未返回可用来源，仍可使用正文分析" }
        val provider = response.optString("provider")
        val hits = response.optJSONArray("results") ?: return emptyList()
        return (0 until hits.length().coerceAtMost(5)).mapNotNull { index ->
            val item = hits.optJSONObject(index) ?: return@mapNotNull null
            val url = item.optString("url")
            if (!url.startsWith("https://") && !url.startsWith("http://")) return@mapNotNull null
            KnowledgeEvidence(source = "联网：$provider（可能剧透／需复核）",
                location = item.optString("title").take(180),
                excerpt = item.optString("content").take(1200), url = url)
        }
    }
}
