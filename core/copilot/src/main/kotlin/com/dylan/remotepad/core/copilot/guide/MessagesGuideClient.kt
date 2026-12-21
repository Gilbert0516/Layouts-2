package com.dylan.remotepad.core.copilot.guide

import android.util.Log
import com.dylan.remotepad.core.copilot.client.CopilotError
import io.ktor.client.HttpClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.ProducerScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Anthropic Messages 協定（docs/23/08 §3.2、§3.4）：Anthropic 與 DeepSeek（`/anthropic/v1`）共用。
 *
 * 一律單則 user 訊息；追問上下文由 [GuidePrompts.userMessage] 以純文字組進去，不送原生多輪，
 * 避開 `encrypted_content` 回傳。唯一的例外是 `pause_turn`：把這一輪的 content 原樣接成一則
 * assistant 訊息再開一條串流，最多續 [MAX_CONTINUATIONS] 次，超過就以目前文字當完成。
 */
@Singleton
class MessagesGuideClient @Inject constructor(
    @param:GuideHttp private val http: HttpClient,
) : GuideClient {

    override fun research(request: GuideRequest): Flow<GuideEvent> = channelFlow {
        try {
            run(request)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "research failed: ${e.logLine()}", e)
            send(GuideEvent.Failed(e.toGuideError()))
        }
    }

    private suspend fun ProducerScope<GuideEvent>.run(request: GuideRequest) {
        val config = request.config
        val base = config.provider.messagesBaseUrl ?: config.baseUrl
        val url = base + "messages"
        val headers = mapOf(
            "x-api-key" to config.apiKey,
            "anthropic-version" to ANTHROPIC_VERSION,
        )
        val system = GuidePrompts.system(request)
        val user = userMessage(request)
        val pending = ArrayList<GuideEvent>()
        val parser = MessagesStreamParser { pending += it }
        // 續 pause_turn 時累積的 assistant content（多輪續接都併在同一則 assistant 訊息裡）
        val assistant = ArrayList<JsonObject>()
        var continuations = 0
        while (true) {
            parser.beginRound()
            val body = body(request, system, user, assistant)
            http.postSse(url, headers, body) { event, data ->
                parser.onEvent(event, data)
                for (e in pending) send(e)
                pending.clear()
            }
            parser.error?.let {
                Log.w(TAG, "stream error event: ${it.tag}")
                send(GuideEvent.Failed(it))
                return
            }
            if (parser.stopReason == STOP_PAUSE_TURN && continuations < MAX_CONTINUATIONS) {
                continuations++
                parser.roundContent().forEach { (it as? JsonObject)?.let(assistant::add) }
                continue
            }
            break
        }
        when {
            parser.stopReason == STOP_REFUSAL -> send(GuideEvent.Failed(CopilotError.Refused))
            parser.stopReason == null && parser.textSoFar.isBlank() ->
                send(GuideEvent.Failed(CopilotError.Malformed("stream ended early")))

            else -> send(GuideEvent.Done(parser.finish()))
        }
    }

    private fun userMessage(request: GuideRequest): JsonObject = buildJsonObject {
        put("role", "user")
        putJsonArray("content") {
            request.frame?.let { frame ->
                addJsonObject {
                    put("type", "image")
                    putJsonObject("source") {
                        put("type", "base64")
                        put("media_type", "image/jpeg")
                        put("data", frame.jpegBase64)
                    }
                }
            }
            addJsonObject {
                put("type", "text")
                put("text", GuidePrompts.userMessage(request))
            }
        }
    }

    private fun body(request: GuideRequest, system: String, user: JsonObject, assistant: List<JsonObject>): JsonObject =
        buildJsonObject {
            put("model", request.config.model)
            put("max_tokens", MAX_TOKENS)
            put("stream", true)
            put("system", system)
            putJsonArray("messages") {
                add(user)
                if (assistant.isNotEmpty()) {
                    addJsonObject {
                        put("role", "assistant")
                        put("content", JsonArray(assistant))
                    }
                }
            }
            putJsonArray("tools") {
                addJsonObject {
                    put("type", WEB_SEARCH_TOOL)
                    put("name", "web_search")
                    put("max_uses", request.depth.maxUses)
                }
            }
        }

    companion object {
        private const val TAG = "GuideMessages"
        private const val ANTHROPIC_VERSION = "2023-06-01"

        /** 基本版；`20260209` 的 dynamic filtering 要 4.6+ 模型且預設走 code execution，v1 不用（§3.5）。 */
        private const val WEB_SEARCH_TOOL = "web_search_20250305"
        private const val MAX_TOKENS = 4096
        private const val MAX_CONTINUATIONS = 2
        private const val STOP_PAUSE_TURN = "pause_turn"
        private const val STOP_REFUSAL = "refusal"
    }
}

/** 服務商原始訊息只進 log。 */
internal fun Throwable.logLine(): String = when (this) {
    is GuideHttpException -> "HTTP $status ${body.take(300)}"
    else -> "${this::class.simpleName}: ${message.orEmpty()}"
}
