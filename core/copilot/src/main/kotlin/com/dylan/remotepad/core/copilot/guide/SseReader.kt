package com.dylan.remotepad.core.copilot.guide

import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.preparePost
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.content.TextContent
import io.ktor.http.isSuccess
import io.ktor.utils.io.readAvailable
import kotlinx.serialization.json.JsonObject
import java.io.ByteArrayOutputStream

/** 一個 SSE 事件；[event] 沒有 `event:` 行就是 null。 */
data class SseEvent(val event: String?, val data: String)

/**
 * 純函式的 SSE 解析器（docs/23/08 §3.4）：餵進任意切割的字串片段，吐出完整事件。
 *
 * 只認 `event:`／`data:` 與空行分隔；多行 data 用 `\n` 接；`:` 開頭的註解、`id:`、`retry:` 忽略。
 * 行尾 `\n`、`\r\n`、`\r` 都認。沒有 data 的事件（只有 event 行）直接丟掉，跟瀏覽器 EventSource 一致。
 */
class SseParser {
    private val line = StringBuilder()
    private val data = StringBuilder()
    private var event: String? = null
    private var hasData = false
    private var lastWasCr = false

    fun feed(chunk: String): List<SseEvent> {
        val out = ArrayList<SseEvent>(2)
        for (c in chunk) {
            if (lastWasCr) {
                lastWasCr = false
                if (c == '\n') continue
            }
            when (c) {
                '\r' -> {
                    lastWasCr = true
                    endLine(out)
                }

                '\n' -> endLine(out)
                else -> line.append(c)
            }
        }
        return out
    }

    /** 串流結束：把最後一行與還沒遇到空行的事件吐出來（有些服務商最後一個事件後面不補空行）。 */
    fun finish(): List<SseEvent> {
        val out = ArrayList<SseEvent>(1)
        if (line.isNotEmpty()) endLine(out)
        dispatch(out)
        return out
    }

    private fun endLine(out: MutableList<SseEvent>) {
        val l = line.toString()
        line.setLength(0)
        if (l.isEmpty()) {
            dispatch(out)
            return
        }
        if (l.startsWith(':')) return
        val colon = l.indexOf(':')
        val field = if (colon < 0) l else l.substring(0, colon)
        var value = if (colon < 0) "" else l.substring(colon + 1)
        if (value.startsWith(' ')) value = value.substring(1)
        when (field) {
            "event" -> event = value
            "data" -> {
                if (hasData) data.append('\n')
                data.append(value)
                hasData = true
            }

            else -> Unit // id、retry 與不認得的欄位
        }
    }

    private fun dispatch(out: MutableList<SseEvent>) {
        if (hasData) out.add(SseEvent(event, data.toString()))
        event = null
        data.setLength(0)
        hasData = false
    }

    companion object {
        /** OpenAI 系的串流結束標記；Anthropic、Gemini、Responses 都不送，但出現了就當結束。 */
        const val DONE: String = "[DONE]"
    }
}

/** 非 2xx；[body] 是完整回應內容，只進 log 與錯誤分類，不給使用者看。 */
class GuideHttpException(val status: Int, val body: String) : Exception("HTTP $status")

/**
 * POST 一個 JSON body、逐段讀 SSE 回應。非 2xx 讀完 body 丟 [GuideHttpException]。
 *
 * 位元組在 `\n` 處切開再解 UTF-8：分隔符都是 ASCII，這樣多位元組字元不會被切成兩半。
 * `content-type` 由 body 本身帶，[headers] 裡同名的會被略過（Ktor 不准在 headers 設它）。
 */
suspend fun HttpClient.postSse(
    url: String,
    headers: Map<String, String>,
    body: JsonObject,
    onEvent: suspend (String?, String) -> Unit,
) {
    preparePost(url) {
        headers.forEach { (k, v) -> if (!k.equals(HttpHeaders.ContentType, ignoreCase = true)) header(k, v) }
        header(HttpHeaders.Accept, "text/event-stream")
        setBody(TextContent(body.toString(), ContentType.Application.Json))
    }.execute { response ->
        if (!response.status.isSuccess()) {
            throw GuideHttpException(response.status.value, runCatching { response.bodyAsText() }.getOrDefault(""))
        }
        val channel = response.bodyAsChannel()
        val parser = SseParser()
        val buffer = ByteArray(BUFFER_SIZE)
        val pending = ByteArrayOutputStream()

        suspend fun deliver(events: List<SseEvent>): Boolean {
            for (e in events) {
                if (e.data.trim() == SseParser.DONE) return false
                onEvent(e.event, e.data)
            }
            return true
        }

        while (true) {
            val n = channel.readAvailable(buffer, 0, buffer.size)
            if (n < 0) break
            if (n == 0) {
                if (channel.isClosedForRead) break
                continue
            }
            var lastNewline = -1
            for (i in n - 1 downTo 0) {
                if (buffer[i] == NEWLINE) {
                    lastNewline = i
                    break
                }
            }
            if (lastNewline < 0) {
                pending.write(buffer, 0, n)
                continue
            }
            pending.write(buffer, 0, lastNewline + 1)
            val text = pending.toString(Charsets.UTF_8.name())
            pending.reset()
            pending.write(buffer, lastNewline + 1, n - lastNewline - 1)
            if (!deliver(parser.feed(text))) return@execute
        }
        if (pending.size() > 0 && !deliver(parser.feed(pending.toString(Charsets.UTF_8.name())))) return@execute
        deliver(parser.finish())
    }
}

private const val BUFFER_SIZE = 8 * 1024
private const val NEWLINE: Byte = '\n'.code.toByte()
