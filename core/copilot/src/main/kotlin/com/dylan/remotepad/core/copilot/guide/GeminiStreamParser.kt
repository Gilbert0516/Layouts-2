package com.dylan.remotepad.core.copilot.guide

import com.dylan.remotepad.core.copilot.client.CopilotError
import com.dylan.remotepad.core.copilot.client.CopilotUsage

/**
 * Gemini `streamGenerateContent?alt=sse` 的解析（docs/23/08 §3.4）。純 Kotlin，可單測。
 *
 * 每個 chunk 是一份完整的 GenerateContentResponse；文字在 `candidates[0].content.parts[].text`，
 * 搜尋沒有逐次事件（client 在送出時發一次 Searching(null)）。`groundingMetadata` 以最後一個為準。
 * `thought: true` 的 part 是思考摘要，不吐給使用者。
 */
class GeminiStreamParser(private val emit: (GuideEvent) -> Unit) {

    private val text = StringBuilder()
    private var sources: List<GuideSource> = emptyList()
    private var searchCount = 0
    private var suggestionsHtml: String? = null
    private var usage: CopilotUsage? = null

    /** 被安全過濾擋下或串流裡的 error 物件；非 null 時 client 發 Failed。 */
    var error: CopilotError? = null
        private set

    val textSoFar: String get() = text.toString()

    fun onEvent(@Suppress("UNUSED_PARAMETER") event: String?, data: String) {
        val obj = parseJsonObject(data) ?: return
        obj.obj("error")?.let { err ->
            error = when (val code = err.int("code") ?: 0) {
                401, 403 -> CopilotError.Unauthorized
                429 -> CopilotError.RateLimited
                in 500..599 -> CopilotError.Server(code)
                else -> CopilotError.Unknown("$code ${err.str("status").orEmpty()}".trim())
            }
            return
        }
        obj.obj("promptFeedback")?.str("blockReason")?.let {
            error = CopilotError.Refused
            return
        }
        obj.obj("usageMetadata")?.let { meta ->
            val prompt = meta.int("promptTokenCount") ?: 0
            // 2.5 系列的思考 token 照輸出計價，一起算進 completion
            val completion = (meta.int("candidatesTokenCount") ?: 0) + (meta.int("thoughtsTokenCount") ?: 0)
            usage = CopilotUsage(prompt, completion)
        }
        val candidate = obj.arr("candidates")?.objects()?.firstOrNull() ?: return
        candidate.obj("content")?.arr("parts")?.objects()?.forEach { part ->
            if (part.bool("thought") == true) return@forEach
            val delta = part.str("text")
            if (!delta.isNullOrEmpty()) {
                text.append(delta)
                emit(GuideEvent.Text(delta))
            }
        }
        candidate.obj("groundingMetadata")?.let { meta ->
            val collector = SourceCollector()
            meta.arr("groundingChunks")?.objects()?.forEach { chunk ->
                chunk.obj("web")?.let { collector.add(it.str("uri"), it.str("title")) }
            }
            // 後面的 chunk 可能只帶部分欄位：有值才覆蓋
            if (collector.size > 0) sources = collector.list()
            meta.arr("webSearchQueries")?.let { if (it.size > 0 || searchCount == 0) searchCount = it.size }
            meta.obj("searchEntryPoint")?.str("renderedContent")?.takeIf { it.isNotBlank() }?.let { suggestionsHtml = it }
        }
        if (candidate.str("finishReason") in BLOCKED_FINISH) error = CopilotError.Refused
    }

    fun finish(): GuideResult = GuideResult(
        markdown = text.toString(),
        sources = sources,
        searchCount = searchCount,
        usage = usage,
        searchSuggestionsHtml = suggestionsHtml,
        searched = true,
    )

    private companion object {
        val BLOCKED_FINISH = setOf("SAFETY", "PROHIBITED_CONTENT", "BLOCKLIST", "SPII")
    }
}
