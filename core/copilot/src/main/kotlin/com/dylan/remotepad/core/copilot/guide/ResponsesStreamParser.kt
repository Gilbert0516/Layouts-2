package com.dylan.remotepad.core.copilot.guide

import com.dylan.remotepad.core.copilot.client.CopilotError
import com.dylan.remotepad.core.copilot.client.CopilotUsage
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * OpenAI Responses API 串流的解析（docs/23/08 §3.4）。純 Kotlin，可單測。
 *
 * - `web_search_call` 的 query 可能在 `output_item.added` 就有，也可能到 `output_item.done` 才有；
 *   同一個 item id 只發一次 Searching。`action.type` 是 open_page／find_in_page 的不算搜尋，不發。
 * - `response.completed` 再掃一次 `output[]` 補收 web_search_call 數與 annotations（防漏事件）。
 * - `response.incomplete` 因 `max_output_tokens` 截斷而且已有文字時當完成（跟 Messages 的 max_tokens 一致），
 *   其餘原因當失敗。
 */
class ResponsesStreamParser(private val emit: (GuideEvent) -> Unit) {

    private val text = StringBuilder()
    private val sources = SourceCollector()
    private val searchCalls = LinkedHashSet<String>()
    private val searchEmitted = HashSet<String>()
    private var usage: CopilotUsage? = null
    private var refused = false

    /** 串流走到 `response.completed`（或可接受的 incomplete）。 */
    var completed: Boolean = false
        private set

    var error: CopilotError? = null
        private set

    val textSoFar: String get() = text.toString()

    fun onEvent(event: String?, data: String) {
        val obj = parseJsonObject(data) ?: return
        when (obj.str("type") ?: event) {
            "response.output_item.added" -> obj.obj("item")?.let { onSearchItem(it, done = false) }
            "response.output_item.done" -> obj.obj("item")?.let { onSearchItem(it, done = true) }
            "response.output_text.delta" -> obj.str("delta")?.takeIf { it.isNotEmpty() }?.let {
                text.append(it)
                emit(GuideEvent.Text(it))
            }

            "response.output_text.annotation.added" -> obj.obj("annotation")?.let { onAnnotation(it) }
            "response.refusal.delta", "response.refusal.done" -> refused = true
            "response.completed" -> {
                completed = true
                obj.obj("response")?.let { onFinalResponse(it) }
            }

            "response.incomplete" -> {
                val response = obj.obj("response")
                response?.let { onFinalResponse(it) }
                val reason = response?.obj("incomplete_details")?.str("reason")
                if (reason == "max_output_tokens" && text.isNotBlank()) completed = true
                else error = if (reason == "content_filter") CopilotError.Refused else CopilotError.Unknown("incomplete ${reason.orEmpty()}".trim())
            }

            "response.failed" -> error = errorOf(obj.obj("response")?.obj("error"))
            "error" -> error = errorOf(obj.obj("error") ?: obj)
            else -> Unit
        }
    }

    private fun onSearchItem(item: JsonObject, done: Boolean) {
        if (item.str("type") != "web_search_call") return
        val id = item.str("id") ?: return
        val action = item.obj("action")
        val actionType = action?.str("type")
        if (actionType != null && actionType != "search") return
        searchCalls += id
        if (id in searchEmitted) return
        val query = action?.str("query")?.takeIf { it.isNotBlank() }
            ?: action?.arr("queries")?.firstOrNull()?.let { (it as? JsonPrimitive)?.content }
        if (query == null && !done) return
        searchEmitted += id
        emit(GuideEvent.Searching(query))
    }

    private fun onAnnotation(annotation: JsonObject) {
        if (annotation.str("type") == "url_citation") sources.add(annotation.str("url"), annotation.str("title"))
    }

    private fun onFinalResponse(response: JsonObject) {
        response.obj("usage")?.let { usage = CopilotUsage(it.int("input_tokens") ?: 0, it.int("output_tokens") ?: 0) }
        val fallback = StringBuilder()
        response.arr("output")?.objects()?.forEach { item ->
            when (item.str("type")) {
                "web_search_call" -> {
                    val actionType = item.obj("action")?.str("type")
                    if (actionType == null || actionType == "search") item.str("id")?.let { searchCalls += it }
                }

                "message" -> item.arr("content")?.objects()?.forEach { part ->
                    when (part.str("type")) {
                        "output_text" -> {
                            part.str("text")?.let { fallback.append(it) }
                            part.arr("annotations")?.objects()?.forEach { onAnnotation(it) }
                        }

                        "refusal" -> refused = true
                    }
                }
            }
        }
        // 漏了 delta 事件（或代理吃掉）時，用最終 output 的全文補上
        if (text.isEmpty() && fallback.isNotEmpty()) {
            text.append(fallback)
            emit(GuideEvent.Text(fallback.toString()))
        }
    }

    /** 拒答（refusal 內容）優先於其他錯誤。 */
    val finalError: CopilotError?
        get() = if (refused && text.isBlank()) CopilotError.Refused else error

    fun finish(): GuideResult = GuideResult(
        markdown = text.toString(),
        sources = sources.list(),
        searchCount = searchCalls.size,
        usage = usage,
        searchSuggestionsHtml = null,
        searched = true,
    )

    private companion object {
        fun errorOf(error: JsonObject?): CopilotError {
            val code = error?.str("code").orEmpty()
            val message = error?.str("message").orEmpty()
            return when {
                "rate" in code || "quota" in code -> CopilotError.RateLimited
                code == "server_error" || code.isEmpty() -> CopilotError.Server(500)
                else -> CopilotError.Unknown("$code ${message.take(200)}".trim())
            }
        }
    }
}
