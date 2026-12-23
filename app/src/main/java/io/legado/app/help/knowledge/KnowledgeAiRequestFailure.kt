package io.legado.app.help.knowledge

import io.legado.app.ui.main.ai.AiChatException
import kotlinx.coroutines.CancellationException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.io.IOException

/** User-visible diagnostics avoid printing URLs, keys, prompt content, or arbitrary provider payloads. */
internal fun knowledgeAiError(error: Throwable): String {
    val chain = generateSequence(error) { it.cause }.take(8).toList()
    chain.filterIsInstance<CancellationException>().firstOrNull()?.let { throw it }
    val status = chain.filterIsInstance<AiChatException>().firstNotNullOfOrNull {
        Regex("""(?m)^status=(\d{3})(?: |$)""").find(it.debugLog)?.groupValues?.getOrNull(1)
    }
    return when {
        status == "401" || status == "403" -> "AI 服务认证或权限失败（$status），请检查该供应商设置或更换模型。"
        status == "429" -> "AI 请求达到服务限制（429），稍后重试或更换模型。"
        status == "400" || status == "404" || status == "422" -> "AI 服务不接受本请求（$status），请核对模型及接口模式，或更换模型。"
        status != null -> "AI 服务请求未成功（$status），可稍后重试或更换模型。"
        chain.any { it is SocketTimeoutException } -> "AI 响应超时，请缩小分析范围或更换模型后重试。"
        chain.any { it is UnknownHostException } -> "无法连接 AI 服务，请检查网络、供应商地址后重试。"
        chain.any { it is IOException } -> "AI 服务连接中断，请检查网络后重试。"
        else -> "AI 识别未完成，请检查选定的模型、服务接口及工具调用支持后重试。"
    }
}
