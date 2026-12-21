package com.dylan.remotepad.core.copilot.guide

import com.dylan.remotepad.core.copilot.client.CopilotError
import io.ktor.client.network.sockets.ConnectTimeoutException
import io.ktor.client.network.sockets.SocketTimeoutException
import io.ktor.client.plugins.HttpRequestTimeoutException
import kotlinx.coroutines.CancellationException
import java.io.IOException

/**
 * 攻略搜尋的錯誤分類（docs/23/08 §3.4）。服務商原始訊息只進 log，使用者只看分類後的文案。
 * [CancellationException] 一律往外丟：使用者按取消不是錯誤。
 */
fun Throwable.toGuideError(): CopilotError = when (this) {
    is CancellationException -> throw this
    is GuideHttpException -> httpError(status, body)
    // Ktor 的逾時例外都是 IOException 的子類，要排在 IOException 前面
    is HttpRequestTimeoutException, is ConnectTimeoutException, is SocketTimeoutException,
    is java.net.SocketTimeoutException -> CopilotError.Timeout
    is IOException -> CopilotError.Network
    else -> CopilotError.Unknown(this::class.simpleName ?: "error")
}

internal fun httpError(status: Int, body: String): CopilotError = when {
    status == 401 || status == 403 -> CopilotError.Unauthorized
    status == 429 || status == 402 -> CopilotError.RateLimited
    status == 400 && mentionsWebSearch(body) -> CopilotError.SearchDisabled
    status == 400 || status == 422 -> CopilotError.Malformed(body.take(MALFORMED_DETAIL_MAX))
    status >= 500 -> CopilotError.Server(status)
    else -> CopilotError.Unknown("$status ${body.take(MALFORMED_DETAIL_MAX)}".trim())
}

/** Anthropic 組織層關閉搜尋時回 400 invalid_request_error，訊息提到 web search。 */
internal fun mentionsWebSearch(text: String): Boolean {
    val lower = text.lowercase()
    return "web search" in lower || "web_search" in lower
}

private const val MALFORMED_DETAIL_MAX = 200
