package com.dylan.remotepad.core.copilot.guide

import com.dylan.remotepad.core.copilot.client.CopilotError
import com.dylan.remotepad.core.copilot.client.CopilotUsage
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Anthropic Messages 協定的串流解析（docs/23/08 §3.4），Anthropic 與 DeepSeek 共用。純 Kotlin，可單測。
 *
 * 一條串流叫一「輪」；`stop_reason == pause_turn` 時 client 把 [roundContent] 原樣送回再開一輪，
 * 文字、來源、用量跨輪累積，[finish] 給全部加總。
 *
 * - `server_tool_use` block 的 `input_json_delta` 在 `content_block_stop` 時解析出 query，發 [GuideEvent.Searching]。
 * - `web_search_tool_result` 收 url／title；content 是 `web_search_tool_result_error` 時不算失敗，只標 [GuideResult.searchIncomplete]。
 * - `citations_delta` 的 url／title 也收，而且排在搜尋結果前面（文中真的引用的比較重要）。
 * - `thinking` block（DeepSeek 思考模式）不吐字，但重組時保留 thinking 與 signature，續輪要原樣送回。
 */
class MessagesStreamParser(private val emit: (GuideEvent) -> Unit) {

    private class Block(val start: JsonObject) {
        val type: String? = start.str("type")
        val text = StringBuilder()
        val inputJson = StringBuilder()
        val thinking = StringBuilder()
        var signature: String? = null
        var searchEmitted = false
    }

    /** 這一輪的 content blocks，依 index。 */
    private val blocks = sortedMapOf<Int, Block>()

    private val text = StringBuilder()
    private val cited = SourceCollector()
    private val results = SourceCollector()
    private var inputTokens = 0
    private var outputTokens = 0
    private var roundInput = 0
    private var roundOutput = 0
    private var roundSearches = 0
    private var searchesBefore = 0
    private var sawUsage = false
    private var searchIncomplete = false

    /** 這一輪的 `stop_reason`；串流沒走到 `message_delta` 就是 null。 */
    var stopReason: String? = null
        private set

    /** `error` 事件；非 null 時 client 發 Failed。 */
    var error: CopilotError? = null
        private set

    /** 目前為止累積的文字（跨輪）。 */
    val textSoFar: String get() = text.toString()

    /** 開新的一輪（續 pause_turn 前呼叫）：清掉這一輪的 blocks，文字、來源、用量保留。 */
    fun beginRound() {
        blocks.clear()
        stopReason = null
        inputTokens += roundInput
        outputTokens += roundOutput
        searchesBefore += roundSearches
        roundInput = 0
        roundOutput = 0
        roundSearches = 0
    }

    fun onEvent(event: String?, data: String) {
        val obj = parseJsonObject(data) ?: return
        when (obj.str("type") ?: event) {
            "message_start" -> obj.obj("message")?.obj("usage")?.let { usage ->
                sawUsage = true
                usage.int("input_tokens")?.let { roundInput = it }
                usage.int("output_tokens")?.let { roundOutput = it }
            }

            "content_block_start" -> onBlockStart(obj)
            "content_block_delta" -> onBlockDelta(obj)
            "content_block_stop" -> obj.int("index")?.let { blocks[it] }?.let { onBlockStop(it) }
            "message_delta" -> {
                obj.obj("delta")?.str("stop_reason")?.let { stopReason = it }
                obj.obj("usage")?.let { usage ->
                    sawUsage = true
                    // message_delta 的 usage 是這一輪的累計值，不是增量
                    usage.int("output_tokens")?.let { roundOutput = it }
                    usage.int("input_tokens")?.let { if (it > roundInput) roundInput = it }
                    usage.obj("server_tool_use")?.int("web_search_requests")?.let { roundSearches = it }
                }
            }

            "error" -> error = errorOf(obj.obj("error"))
            else -> Unit // ping、message_stop
        }
    }

    private fun onBlockStart(obj: JsonObject) {
        val index = obj.int("index") ?: return
        val start = obj.obj("content_block") ?: return
        val block = Block(start)
        blocks[index] = block
        when (block.type) {
            "text" -> {
                start.str("text")?.takeIf { it.isNotEmpty() }?.let { appendText(block, it) }
                start.arr("citations")?.objects()?.forEach { cited.add(it.str("url"), it.str("title")) }
            }

            "web_search_tool_result" -> when (val content = start["content"]) {
                is JsonArray -> content.objects().forEach { results.add(it.str("url"), it.str("title")) }
                is JsonObject -> if (content.str("type") == "web_search_tool_result_error") searchIncomplete = true
                else -> Unit
            }

            "thinking" -> {
                start.str("thinking")?.let { block.thinking.append(it) }
                block.signature = start.str("signature")
            }

            else -> Unit
        }
    }

    private fun onBlockDelta(obj: JsonObject) {
        val block = obj.int("index")?.let { blocks[it] } ?: return
        val delta = obj.obj("delta") ?: return
        when (delta.str("type")) {
            "text_delta" -> delta.str("text")?.takeIf { it.isNotEmpty() }?.let { appendText(block, it) }
            "input_json_delta" -> delta.str("partial_json")?.let { block.inputJson.append(it) }
            "citations_delta" -> delta.obj("citation")?.let { cited.add(it.str("url"), it.str("title")) }
            "thinking_delta" -> delta.str("thinking")?.let { block.thinking.append(it) }
            "signature_delta" -> delta.str("signature")?.let { block.signature = it }
            else -> Unit
        }
    }

    private fun onBlockStop(block: Block) {
        if (block.type != "server_tool_use" || block.searchEmitted) return
        block.searchEmitted = true
        val query = (toolInput(block) as? JsonObject)?.str("query")?.takeIf { it.isNotBlank() }
        emit(GuideEvent.Searching(query))
    }

    private fun appendText(block: Block, delta: String) {
        block.text.append(delta)
        text.append(delta)
        emit(GuideEvent.Text(delta))
    }

    /** server_tool_use 的 input：有串流的 partial_json 就用它，否則用 start 帶的 input。 */
    private fun toolInput(block: Block): JsonElement {
        val partial = block.inputJson.toString()
        if (partial.isNotBlank()) {
            try {
                return Json.parseToJsonElement(partial)
            } catch (_: Exception) {
                // 半截 JSON：退回 start 的 input
            }
        }
        return block.start["input"] ?: JsonObject(emptyMap())
    }

    /**
     * 這一輪收到的 content blocks，重組成可以原樣送回的 JSON（pause_turn 續輪用）。
     * text 只留 `{type, text}`（空的丟掉，Anthropic 不收空 text block；最後一個 text 去尾端空白）；
     * server_tool_use 補上解析後的 input；thinking 帶 signature；其餘（web_search_tool_result 含
     * encrypted_content）原樣。
     */
    fun roundContent(): JsonArray {
        val rebuilt = blocks.values.mapNotNull { block ->
            when (block.type) {
                "text" -> block.text.toString().takeIf { it.isNotEmpty() }?.let { t ->
                    buildJsonObject {
                        put("type", "text")
                        put("text", t)
                    }
                }

                "server_tool_use" -> buildJsonObject {
                    put("type", "server_tool_use")
                    block.start["id"]?.let { put("id", it) }
                    put("name", block.start.str("name") ?: "web_search")
                    put("input", toolInput(block))
                }

                "thinking" -> buildJsonObject {
                    put("type", "thinking")
                    put("thinking", block.thinking.toString())
                    block.signature?.let { put("signature", it) }
                }

                else -> block.start
            }
        }
        val lastIndex = rebuilt.indexOfLast { it.str("type") == "text" }
        return buildJsonArray {
            rebuilt.forEachIndexed { i, item ->
                if (i == lastIndex && i == rebuilt.lastIndex) {
                    val trimmed = item.str("text").orEmpty().trimEnd()
                    if (trimmed.isNotEmpty()) {
                        add(buildJsonObject {
                            put("type", "text")
                            put("text", trimmed)
                        })
                    }
                } else {
                    add(item)
                }
            }
        }
    }

    fun finish(): GuideResult {
        val sources = SourceCollector()
        cited.list().forEach { sources.add(it.url, it.title) }
        results.list().forEach { sources.add(it.url, it.title) }
        val searches = searchesBefore + roundSearches
        return GuideResult(
            markdown = text.toString(),
            sources = sources.list(),
            searchCount = searches,
            usage = if (sawUsage) CopilotUsage(inputTokens + roundInput, outputTokens + roundOutput) else null,
            searchSuggestionsHtml = null,
            searched = true,
            searchIncomplete = searchIncomplete,
        )
    }

    companion object {
        /** `error` 事件的 error 物件 → 分類。 */
        internal fun errorOf(error: JsonObject?): CopilotError {
            val type = error?.str("type")
            val message = error?.str("message").orEmpty()
            return when (type) {
                "overloaded_error" -> CopilotError.Server(529)
                "api_error" -> CopilotError.Server(500)
                "rate_limit_error" -> CopilotError.RateLimited
                "authentication_error", "permission_error" -> CopilotError.Unauthorized
                "invalid_request_error" ->
                    if (mentionsWebSearch(message)) CopilotError.SearchDisabled else CopilotError.Malformed(message.take(200))

                else -> CopilotError.Unknown("${type ?: "error"} ${message.take(200)}".trim())
            }
        }
    }
}
