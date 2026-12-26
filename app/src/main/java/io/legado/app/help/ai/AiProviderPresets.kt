package io.legado.app.help.ai

import io.legado.app.ui.main.ai.AI_API_MODE_CHAT_COMPLETIONS
import io.legado.app.ui.main.ai.AI_API_MODE_RESPONSES
import io.legado.app.ui.main.ai.AiChatException
import io.legado.app.ui.main.ai.AiProviderConfig
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit

enum class AiProviderCategory { DOMESTIC, INTERNATIONAL, AGGREGATOR, LOCAL }

data class AiProviderPreset(
    val id: String,
    val name: String,
    val category: AiProviderCategory,
    val baseUrl: String,
    val apiMode: String,
    val suggestedModels: List<String>,
    val note: String
)

/** Configuration suggestions only; selecting a preset never sends a request, creates
 * a default model, migrates an existing provider, or promises account access. */
object AiProviderPresets {
    private const val QWEN_BEIJING = "https://{WorkspaceId}.cn-beijing.maas.aliyuncs.com/compatible-mode/v1"
    private const val QWEN_SINGAPORE = "https://{WorkspaceId}.ap-southeast-1.maas.aliyuncs.com/compatible-mode/v1"
    private fun preset(id: String, name: String, category: AiProviderCategory, url: String,
        models: List<String> = emptyList(), note: String = "以实际模型列表及账户权限为准。") =
        AiProviderPreset(id, name, category, url, AI_API_MODE_CHAT_COMPLETIONS, models, note)

    val all: List<AiProviderPreset> = listOf(
        preset("deepseek", "DeepSeek", AiProviderCategory.DOMESTIC, "https://api.deepseek.com",
            listOf("deepseek-v4-pro"), "官方兼容接口；示例不是账户可用性保证。"),
        preset("kimi-cn", "Kimi（月之暗面）", AiProviderCategory.DOMESTIC, "https://api.moonshot.cn/v1",
            note = "中国区账户及密钥；实际列表受账户权限限制。"),
        preset("glm-cn", "智谱 GLM（中国）", AiProviderCategory.DOMESTIC,
            "https://open.bigmodel.cn/api/paas/v4", listOf("glm-5.4"),
            "官方兼容推理；公开模型列表接口未核实，列表失败可手动填写文档示例。"),
        preset("qwen-beijing", "阿里云百炼（北京）", AiProviderCategory.DOMESTIC, QWEN_BEIJING,
            listOf("qwen-plus", "qwen-max"),
            "替换 {WorkspaceId} 为北京地域业务空间 ID；密钥须属于同一地域和空间。"),
        preset("qwen-legacy-cn", "通义千问（中国兼容地址）", AiProviderCategory.DOMESTIC,
            "https://dashscope.aliyuncs.com/compatible-mode/v1", listOf("qwen-plus", "qwen-max"),
            "常规兼容推理地址；目录需业务空间时请使用同地域百炼预设，勿自动跨域。"),
        preset("minimax-cn", "MiniMax（中国）", AiProviderCategory.DOMESTIC,
            "https://api.minimax.cn/v1", listOf("MiniMax-M4", "MiniMax-M3.1-Flash"),
            "中国区官方模型列表；实际账户权限为准。"),
        preset("ark", "火山方舟 / 豆包", AiProviderCategory.DOMESTIC,
            "https://ark.cn-beijing.volces.com/api/v3",
            note = "北京区模型列表；模型 ID 与推理接入点、账户权限以方舟控制台为准。"),
        preset("qianfan", "百度千帆", AiProviderCategory.DOMESTIC, "https://qianfan.baidubce.com/v2"),
        preset("tencent-tokenhub-cn", "腾讯 TokenHub（中国）", AiProviderCategory.DOMESTIC,
            "https://tokenhub.tencentmaas.com/v1", note = "TokenHub 中国区地址；不自动迁移旧版混元配置。"),
        preset("openai", "OpenAI", AiProviderCategory.INTERNATIONAL, "https://api.openai.com/v1",
            note = "按组织及项目权限列出模型；文本推理协议可另行选择。"),
        preset("gemini", "Google Gemini", AiProviderCategory.INTERNATIONAL,
            "https://generativelanguage.googleapis.com/v1beta/openai",
            note = "OpenAI 兼容接口；原生 Gemini 与兼容接口能力不同。"),
        preset("claude", "Anthropic Claude", AiProviderCategory.INTERNATIONAL,
            "https://api.anthropic.com/v1",
            note = "原生模型列表；当前聊天仅 OpenAI 兼容模式（有限能力），不等于原生 Messages 支持。"),
        preset("zai", "Z.ai（国际）", AiProviderCategory.INTERNATIONAL,
            "https://api.z.ai/api/paas/v4", listOf("glm-5.4"),
            "国际账户；公开模型列表接口未核实，列表失败可手动填写文档示例。"),
        preset("qwen-singapore", "阿里云百炼（新加坡）", AiProviderCategory.INTERNATIONAL,
            QWEN_SINGAPORE, listOf("qwen-plus", "qwen-max"),
            "替换 {WorkspaceId} 为新加坡地域业务空间 ID；使用本地域密钥。"),
        preset("minimax-intl", "MiniMax（国际）", AiProviderCategory.INTERNATIONAL,
            "https://api.minimax.io/v1", note = "国际账户及密钥；不与中国区互换。"),
        preset("tencent-tokenhub-intl", "腾讯 TokenHub（国际）", AiProviderCategory.INTERNATIONAL,
            "https://tokenhub-intl.tencentmaas.com/v1", note = "国际地址；中国区密钥不可混用。"),
        preset("xai", "xAI / Grok", AiProviderCategory.INTERNATIONAL, "https://api.grok.com/v1"),
        preset("groq", "Groq", AiProviderCategory.INTERNATIONAL, "https://api.groq.com/openai/v1"),
        preset("mistral", "Mistral AI", AiProviderCategory.INTERNATIONAL, "https://api.mistral.ai/v1"),
        preset("siliconflow-cn", "硅基流动（中国）", AiProviderCategory.AGGREGATOR,
            "https://api.siliconflow.cn/v1", note = "列表使用官方聊天模型筛选；账户权限为准。"),
        preset("openrouter", "OpenRouter", AiProviderCategory.AGGREGATOR,
            "https://openrouter.ai/api/v1", note = "目录列出平台模型，不保证账户、路由或隐私策略允许推理。"),
        preset("ollama", "Ollama", AiProviderCategory.LOCAL, "http://127.0.0.1:11434/v1",
            note = "修改为手机能够访问的实际局域网或服务器地址；本机地址仅指手机自身。"),
        preset("lm-studio", "LM Studio", AiProviderCategory.LOCAL, "http://127.0.0.1:1234/v1",
            note = "修改为手机能够访问的实际服务器地址，启用 OpenAI 兼容服务。")
    )

    fun find(id: String): AiProviderPreset? = all.firstOrNull { it.id == id }

    fun isWorkspaceTemplate(baseUrl: String): Boolean =
        baseUrl.trim().trimEnd('/').let { it == QWEN_BEIJING || it == QWEN_SINGAPORE }

    /** Do not infer provider by name, substring, arbitrary port, or suffix lookalike. */
    fun match(baseUrl: String): AiProviderPreset? {
        if (isWorkspaceTemplate(baseUrl)) return all.firstOrNull { it.baseUrl == baseUrl.trim().trimEnd('/') }
        val url = validProviderUrlOrNull(baseUrl) ?: return null
        val root = endpointRoot(url).path
        val region = workspaceRegion(url)
        if (region != null && (root == "/compatible-mode/v1" || url.encodedPath.trimEnd('/') == "/api/v1/models")) {
            return when (region) {
                "cn-beijing" -> find("qwen-beijing")
                "ap-southeast-1" -> find("qwen-singapore")
                else -> null
            }
        }
        return all.firstOrNull { item ->
            val template = validProviderUrlOrNull(item.baseUrl) ?: return@firstOrNull false
            sameOrigin(url, template) && (root == endpointRoot(template).path ||
                item.id == "deepseek" && root == "/v1" ||
                item.category != AiProviderCategory.LOCAL && root.isEmpty() && endpointRoot(template).path == "/v1")
        }
    }
}

private val verifiedWorkspaceRegions = setOf("cn-beijing", "ap-southeast-1", "cn-hongkong",
    "ap-northeast-1", "eu-central-1")
private val workspaceHostPattern = Regex("^([a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)\\.([a-z0-9-]+)\\.maas\\.aliyuncs\\.com$")
private fun workspaceRegion(url: HttpUrl): String? {
    if (!url.isHttps || url.port != 443) return null
    return workspaceHostPattern.matchEntire(url.host)?.groupValues?.get(2)?.takeIf { it in verifiedWorkspaceRegions }
}

private fun validProviderUrlOrNull(baseUrl: String): HttpUrl? =
    baseUrl.trim().toHttpUrlOrNull()?.takeIf {
        it.username.isEmpty() && it.password.isEmpty() && it.fragment == null
    }

private fun officialHosts(): Set<String> = AiProviderPresets.all.mapNotNull { preset ->
    validProviderUrlOrNull(preset.baseUrl)?.takeUnless { preset.category == AiProviderCategory.LOCAL }?.host
}.toSet()

private fun requireProviderUrl(baseUrl: String): HttpUrl {
    require(!baseUrl.contains("{WorkspaceId}", ignoreCase = true)) { "请先填写实际百炼 WorkspaceId" }
    val url = requireNotNull(validProviderUrlOrNull(baseUrl)) { "无效的服务地址（仅 HTTP/HTTPS，不允许 URL 内嵌凭据或片段）" }
    // Never send official-provider credentials over HTTP or a nonstandard port.
    if (url.host in officialHosts() || workspaceHostPattern.matches(url.host)) {
        require(url.isHttps && url.port == 443) { "官方供应商地址必须使用 HTTPS 默认端口" }
    }
    return url
}

private fun sameOrigin(a: HttpUrl, b: HttpUrl): Boolean =
    a.scheme == b.scheme && a.host == b.host && a.port == b.port

private data class EndpointRoot(val path: String, val fullEndpoint: Boolean)
private fun endpointRoot(url: HttpUrl): EndpointRoot {
    val path = url.encodedPath.trimEnd('/')
    val knownSuffix = listOf("/chat/completions", "/responses", "/models").firstOrNull { path.endsWith(it) }
    return EndpointRoot(if (knownSuffix != null) path.removeSuffix(knownSuffix) else path, knownSuffix != null)
}

private fun inferenceRoot(url: HttpUrl): String {
    val root = endpointRoot(url)
    if (workspaceRegion(url) != null && url.encodedPath.trimEnd('/') == "/api/v1/models") {
        return "/compatible-mode/v1"
    }
    // A caller-provided full endpoint means its sibling lives at exactly that
    // prefix. Explicit versioned roots are not given a second /v1.
    if (root.fullEndpoint || Regex("/v[0-9]+(?:beta[0-9]*)?(?:/openai)?$").containsMatchIn(root.path)) {
        return root.path
    }
    if (url.host == "api.deepseek.com" && url.isHttps && root.path.isEmpty()) return ""
    return root.path + "/v1"
}

internal object AiProviderEndpoints {
    fun isKnownOfficialChatUrl(value: String): Boolean =
        validProviderUrlOrNull(value)?.let { url ->
            url.host in officialHosts() || workspaceHostPattern.matches(url.host)
        } == true

    /** Diagnostic label never serializes configured query credentials or userinfo. */
    fun diagnosticLabel(value: String): String = validProviderUrlOrNull(value)
        ?.newBuilder()?.query(null)?.fragment(null)?.build()?.toString() ?: "<invalid endpoint>"

    fun chatUrl(baseUrl: String, apiMode: String): String {
        val url = requireProviderUrl(baseUrl)
        val suffix = if (apiMode == AI_API_MODE_RESPONSES) "/responses" else "/chat/completions"
        return url.newBuilder().encodedPath(inferenceRoot(url) + suffix).build().toString()
    }

    internal enum class CatalogKind { STANDARD, OPENAI, OPENROUTER, QWEN, CLAUDE }
    internal data class Catalog(val url: HttpUrl, val kind: CatalogKind, val presetId: String?)

    fun catalog(baseUrl: String): Catalog {
        val url = requireProviderUrl(baseUrl)
        val preset = AiProviderPresets.match(baseUrl)
        val root = endpointRoot(url)
        val isQwen = workspaceRegion(url) != null &&
            (root.path == "/compatible-mode/v1" || url.encodedPath.trimEnd('/') == "/api/v1/models")
        val kind = when {
            isQwen -> CatalogKind.QWEN
            preset?.id == "claude" -> CatalogKind.CLAUDE
            preset?.id == "openai" -> CatalogKind.OPENAI
            preset?.id == "openrouter" -> CatalogKind.OPENROUTER
            else -> CatalogKind.STANDARD
        }
        val builder = url.newBuilder().encodedPath(if (isQwen) "/api/v1/models" else inferenceRoot(url) + "/models")
        when (kind) {
            CatalogKind.QWEN -> builder.setQueryParameter("capabilities", "TG")
                .setQueryParameter("page_no", "1").setQueryParameter("page_size", "100")
            CatalogKind.CLAUDE -> builder.removeAllQueryParameters("before_id")
                .removeAllQueryParameters("after_id").setQueryParameter("limit", "100")
            CatalogKind.OPENAI -> builder.removeAllQueryParameters("after").setQueryParameter("limit", "100")
            CatalogKind.OPENROUTER -> builder.setQueryParameter("offset", "0").setQueryParameter("limit", "100")
            else -> if (preset?.id == "siliconflow-cn") {
                builder.setQueryParameter("type", "text").setQueryParameter("sub_type", "chat")
            } else Unit
        }
        return Catalog(builder.build(), kind, preset?.id)
    }
}

/** One explicit catalog action, bounded at every stage. Never follows a server
 * supplied next URL or a redirect; cursor/offset/page inputs are local data only. */
internal object AiProviderModelCatalog {
    private const val MAX_PAGES = 20
    private const val MAX_PAGE_BYTES = 8L * 1024 * 1024
    private const val MAX_TOTAL_BYTES = 16L * 1024 * 1024
    private const val MAX_MODELS = 10_000
    private const val OPENROUTER_PAGE_SIZE = 100
    private const val ANTHROPIC_VERSION = "2026-10-21"

    private data class Page(val items: List<String>, val rawIdentities: List<String>, val rawCount: Int, val hasMore: Boolean,
        val cursor: String?, val total: Int?, val pageNo: Int?, val pageSize: Int?)
    private data class Payload(val text: String, val bytes: Long)

    suspend fun fetch(provider: AiProviderConfig, client: OkHttpClient, customHeaders: Map<String, String>): List<String> =
        withTimeoutOrNull(45_000L) {
            val catalog = AiProviderEndpoints.catalog(provider.baseUrl)
            val safeClient = client.newBuilder().followRedirects(false).followSslRedirects(false)
                .retryOnConnectionFailure(false).callTimeout(20, TimeUnit.SECONDS).build()
            val models = linkedSetOf<String>()
            val cursors = hashSetOf<String>()
            val pageContents = hashSetOf<List<String>>()
            val openRouterIdentities = hashSetOf<String>()
            var url = catalog.url
            var rawCount = 0
            var bytes = 0L
            var fixedTotal: Int? = null
            var openRouterExplicitMore = false
            repeat(MAX_PAGES) { index ->
                currentCoroutineContext().ensureActive()
                require(sameOrigin(url, catalog.url)) { "模型列表分页禁止跨域" }
                val payload = request(safeClient, url, provider, catalog, customHeaders)
                bytes += payload.bytes
                if (bytes > MAX_TOTAL_BYTES) fail("模型列表超出总大小限制，请手动添加。", catalog)
                val page = parse(payload.text, catalog)
                if (page.rawCount > MAX_MODELS - rawCount) fail("模型列表超出条目限制，请手动添加。", catalog)
                rawCount += page.rawCount
                models.addAll(page.items)
                if (page.total != null) {
                    if (page.total !in 0..MAX_MODELS || fixedTotal != null && fixedTotal != page.total)
                        fail("模型列表分页总数无效或已变化，请重新获取。", catalog)
                    fixedTotal = page.total
                    if (rawCount > page.total) fail("模型列表分页条目数异常。", catalog)
                }
                val next: HttpUrl? = when (catalog.kind) {
                    AiProviderEndpoints.CatalogKind.QWEN -> {
                        val size = page.pageSize ?: fail("百炼模型列表缺少页大小。", catalog)
                        if (page.pageNo != index + 1 || size !in 1..100)
                            fail("百炼模型列表页码或页大小无效。", catalog)
                        if (rawCount >= checkNotNull(page.total)) null else {
                            if (page.rawCount != size)
                                fail("百炼模型列表分页提前结束。", catalog)
                            url.newBuilder().setQueryParameter("page_no", (index + 2).toString())
                                .setQueryParameter("page_size", size.toString()).build()
                        }
                    }
                    AiProviderEndpoints.CatalogKind.OPENROUTER -> {
                        // Official list supports offset/limit, but total_count is
                        // optional. Progress by *raw* rows, not filtered chat IDs.
                        if (openRouterExplicitMore && page.rawCount == 0)
                            fail("OpenRouter 模型列表续页提前结束。", catalog)
                        openRouterExplicitMore = page.hasMore
                        if (page.rawCount > OPENROUTER_PAGE_SIZE)
                            fail("OpenRouter 模型列表超出请求页大小。", catalog)
                        if (page.rawIdentities.any { !openRouterIdentities.add(it) })
                            fail("OpenRouter 模型列表返回重复分页或条目。", catalog)
                        val total = fixedTotal
                        if (total != null && rawCount > total)
                            fail("OpenRouter 模型列表分页条目数异常。", catalog)
                        if (total != null && rawCount == total && page.hasMore)
                            fail("OpenRouter 模型列表分页总数与续页标志冲突。", catalog)
                        val more = if (total != null) rawCount < total
                            else page.hasMore || page.rawCount == OPENROUTER_PAGE_SIZE
                        if (!more) null else {
                            if (page.rawCount == 0) fail("OpenRouter 模型列表分页提前结束。", catalog)
                            url.newBuilder().setQueryParameter("offset", rawCount.toString()).build()
                        }
                    }
                    AiProviderEndpoints.CatalogKind.OPENAI, AiProviderEndpoints.CatalogKind.CLAUDE -> {
                        if (!page.hasMore) null else {
                            val cursor = page.cursor?.takeIf { it.isNotBlank() && it.length <= 1024 }
                                ?: fail("模型列表缺少有效分页游标。", catalog)
                            if (!cursors.add(cursor) || page.rawCount == 0) fail("模型列表分页游标重复或提前结束。", catalog)
                            val param = if (catalog.kind == AiProviderEndpoints.CatalogKind.CLAUDE) "after_id" else "after"
                            url.newBuilder().setQueryParameter(param, cursor).build()
                        }
                    }
                    AiProviderEndpoints.CatalogKind.STANDARD -> {
                        if (page.hasMore || page.total?.let { rawCount < it } == true)
                            fail("该接口返回未完成的分页；未验证续页协议，请手动添加。", catalog)
                        null
                    }
                }
                // An unchanged page with an advancing or fabricated cursor cannot
                // be presented as a complete account list. Compare raw payload? no:
                // provider metadata may vary; use the actual raw model identity set.
                val pageIdentity = page.rawIdentities.sorted()
                if (page.rawCount > 0 && !pageContents.add(pageIdentity)) fail("模型列表返回重复分页。", catalog)
                if (next == null) return@withTimeoutOrNull models.toList()
                url = next
            }
            fail("模型列表超过分页限制，请手动添加。", catalog)
        } ?: throw AiChatException("获取模型列表超时，请稍后重试。", "model catalog timeout")

    private suspend fun request(client: OkHttpClient, url: HttpUrl, provider: AiProviderConfig,
        catalog: AiProviderEndpoints.Catalog, customHeaders: Map<String, String>): Payload =
        suspendCancellableCoroutine { continuation ->
            val builder = Request.Builder().url(url).get().header("Accept", "application/json")
            try {
                val customAuth = customHeaders.keys.any { it.equals("Authorization", true) ||
                    catalog.kind == AiProviderEndpoints.CatalogKind.CLAUDE && it.equals("x-api-key", true) }
                if (!customAuth) provider.apiKey.trim().takeIf { it.isNotBlank() }?.let { key ->
                    if (catalog.kind == AiProviderEndpoints.CatalogKind.CLAUDE) builder.header("x-api-key", key)
                    else builder.header("Authorization", "Bearer $key")
                }
                if (catalog.kind == AiProviderEndpoints.CatalogKind.CLAUDE) {
                    builder.header("anthropic-version", ANTHROPIC_VERSION)
                }
                customHeaders.forEach { (name, value) ->
                    // Host override could redirect credentials to a virtual host
                    // not selected by the user. Proxy auth and framing are transport-owned.
                    require(name.lowercase(Locale.ROOT) !in setOf("host", "proxy-authorization",
                        "content-length", "transfer-encoding", "connection")) { "模型列表请求包含不安全的自定义请求头" }
                    builder.header(name, value)
                }
                if (catalog.kind == AiProviderEndpoints.CatalogKind.CLAUDE) {
                    require(customHeaders.keys.none { it.equals("Authorization", true) } ||
                        customHeaders.keys.none { it.equals("x-api-key", true) }) { "Claude 请只配置一种认证请求头" }
                }
            } catch (_: IllegalArgumentException) {
                continuation.resumeWith(Result.failure(AiChatException("模型列表认证或自定义请求头无效。", "invalid catalog headers")))
                return@suspendCancellableCoroutine
            }
            val call = client.newCall(builder.build())
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) continuation.resumeWith(Result.failure(AiChatException(
                        "模型列表网络请求失败，请检查连接。", "catalog transport failure: ${e.javaClass.simpleName}")))
                }
                override fun onResponse(call: Call, response: Response) {
                    // The entire bounded read occurs before continuation resume:
                    // cancelling while body bytes are arriving cancels the real call.
                    val result = try {
                        Result.success(response.use { raw ->
                            if (!raw.isSuccessful) failHttp(raw.code, catalog)
                            val body = raw.body ?: fail("模型列表响应为空。", catalog)
                            if (body.contentLength() > MAX_PAGE_BYTES) fail("模型列表响应超出大小限制。", catalog)
                            val source = body.source()
                            if (source.request(MAX_PAGE_BYTES + 1)) fail("模型列表响应超出大小限制。", catalog)
                            val data = source.readByteArray()
                            Payload(data.toString(Charsets.UTF_8), data.size.toLong())
                        })
                    } catch (e: AiChatException) {
                        Result.failure(e)
                    } catch (_: Exception) {
                        Result.failure(AiChatException("模型列表响应读取失败。", "catalog body read failure"))
                    }
                    if (continuation.isActive) continuation.resumeWith(result)
                }
            })
        }

    private fun fail(message: String, catalog: AiProviderEndpoints.Catalog): Nothing =
        throw AiChatException(message, "model catalog ${catalog.presetId ?: "custom"} (${catalog.kind.name})")

    private fun failHttp(status: Int, catalog: AiProviderEndpoints.Catalog): Nothing = fail(when (status) {
        401 -> "模型列表认证失败（HTTP 401），请检查密钥。"
        403 -> "模型列表访问受限（HTTP 403），请检查账户权限。"
        404, 405, 501 -> "模型列表接口不可用（HTTP $status），请检查地址或手动添加。"
        429 -> "模型列表请求过于频繁（HTTP 429），请稍后重试。"
        in 300..399 -> "模型列表重定向已拒绝（HTTP $status），请直接填写正确的服务地址。"
        else -> "模型列表请求失败（HTTP $status）。"
    }, catalog)

    private fun parse(payload: String, catalog: AiProviderEndpoints.Catalog): Page {
        val parsed = try { JSONTokener(payload).nextValue() } catch (_: Exception) {
            fail("模型列表返回了无效 JSON。", catalog)
        }
        val root = parsed as? JSONObject
        val qwen = catalog.kind == AiProviderEndpoints.CatalogKind.QWEN
        if (qwen && root?.optBoolean("success", false) != true) fail("百炼模型列表返回失败，请检查空间及密钥。", catalog)
        if (!qwen && root?.has("error") == true && !root.isNull("error"))
            fail("供应商返回模型列表错误。", catalog)
        val output = if (qwen) root?.optJSONObject("output") else null
        val array = if (qwen) output?.optJSONArray("models") else
            (parsed as? JSONArray) ?: root?.optJSONArray("data") ?: root?.optJSONArray("models")
        if (array == null) fail("模型列表格式不受支持，请手动添加。", catalog)
        if (array.length() > MAX_MODELS) fail("模型列表条目超出限制。", catalog)
        val rawIdentities = mutableListOf<String>()
        val items = buildList {
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                val id = (if (qwen) item.opt("model") else item.opt("id")) as? String ?: continue
                if (id.isBlank() || id.length > 1024 || id.any { it.isISOControl() }) continue
                rawIdentities.add(id)
                if (!isExplicitNonChat(item, catalog.presetId)) add(id)
            }
        }
        if (array.length() > 0 && rawIdentities.size != array.length())
            fail("模型列表包含无效或缺失的模型 ID。", catalog)
        fun strictInt(obj: JSONObject?, key: String): Int? {
            if (obj == null || !obj.has(key) || obj.isNull(key)) return null
            val number = obj.opt(key) as? Number ?: fail("模型列表分页参数格式无效。", catalog)
            val value = number.toDouble()
            if (!value.isFinite() || value < 0 || value > Int.MAX_VALUE || value != value.toInt().toDouble())
                fail("模型列表分页参数格式无效。", catalog)
            return value.toInt()
        }
        val total = if (qwen) strictInt(output, "total") ?: fail("百炼模型列表缺少 total。", catalog)
            else strictInt(root, "total_count")
        val more = root?.opt("has_more")
        if (more != null && more != JSONObject.NULL && more !is Boolean) fail("模型列表 has_more 格式无效。", catalog)
        return Page(items, rawIdentities, array.length(), more == true, root?.opt("last_id") as? String,
            total, strictInt(output, "page_no"), strictInt(output, "page_size"))
    }

    private val explicitNonChatTypes = setOf("embedding", "embeddings", "rerank", "reranker", "reranking",
        "image", "image-generation", "text-to-image", "image-to-image", "text2image", "image2image", "video", "video-generation",
        "text-to-video", "text2video", "audio", "audio-generation", "speech", "tts", "asr", "speech-to-text",
        "text-to-speech", "moderation", "transcription")
    private val explicitNonTextOutputs = setOf("image", "audio", "video", "embedding", "embeddings", "vector", "speech", "3d")
    private fun isExplicitNonChat(item: JSONObject, presetId: String?): Boolean {
        // Mistral specifically documents this boolean; missing or unknown
        // metadata remains eligible for manual selection.
        if (presetId == "mistral" && item.optJSONObject("capabilities")?.opt("completion_chat") == false) return true
        // Only explicit metadata, never model-id prefix/marketing-name guesses.
        if (listOf("type", "sub_type", "model_type", "task").any {
                val value = (item.opt(it) as? String)?.lowercase(Locale.ROOT)?.replace('_', '-')
                value != null && value in explicitNonChatTypes
            }) return true
        val architecture = item.optJSONObject("architecture")
        val modalities = item.optJSONObject("modalities")
        val inference = item.optJSONObject("inference_metadata")
        val outputs = item.optJSONArray("output_modalities") ?: architecture?.optJSONArray("output_modalities")
            ?: modalities?.optJSONArray("output") ?: inference?.optJSONArray("response_modality")
        if (outputs != null && outputs.length() > 0) {
            val values = (0 until outputs.length()).map { (outputs.opt(it) as? String)?.lowercase(Locale.ROOT) }
            if (values.all { it != null && it in explicitNonTextOutputs }) return true
        }
        val modality = (architecture?.opt("modality") as? String)?.lowercase(Locale.ROOT)
        if (modality?.contains("->") == true) {
            val produced = modality.substringAfter("->").split("+", ",").map { it.trim() }
            if (produced.isNotEmpty() && produced.all { it in explicitNonTextOutputs }) return true
        }
        return false
    }
}
