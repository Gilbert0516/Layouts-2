package com.dylan.remotepad.core.copilot.guide

import android.util.Log
import com.dylan.remotepad.core.copilot.client.CopilotError
import io.ktor.client.HttpClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.ProducerScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import javax.inject.Inject
import javax.inject.Singleton

/**
 * OpenAI Responses API（docs/23/08 §3.2、§3.4）：只給 base URL 是 api.openai.com 的「OpenAI 相容」設定。
 * openai-kotlin 的 Responses 沒有串流，所以自己打 SSE。
 */
@Singleton
class ResponsesGuideClient @Inject constructor(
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
        val url = request.config.baseUrl + "responses"
        val headers = mapOf("Authorization" to "Bearer ${request.config.apiKey}")
        val pending = ArrayList<GuideEvent>()
        val parser = ResponsesStreamParser { pending += it }
        http.postSse(url, headers, body(request)) { event, data ->
            parser.onEvent(event, data)
            for (e in pending) send(e)
            pending.clear()
        }
        val error = parser.finalError
        when {
            error != null -> send(GuideEvent.Failed(error))
            !parser.completed && parser.textSoFar.isBlank() ->
                send(GuideEvent.Failed(CopilotError.Malformed("stream ended early")))

            else -> send(GuideEvent.Done(parser.finish()))
        }
    }

    private fun body(request: GuideRequest): JsonObject = buildJsonObject {
        put("model", request.config.model)
        put("stream", true)
        put("instructions", GuidePrompts.system(request))
        putJsonArray("input") {
            addJsonObject {
                put("role", "user")
                putJsonArray("content") {
                    addJsonObject {
                        put("type", "input_text")
                        put("text", GuidePrompts.userMessage(request))
                    }
                    request.frame?.let { frame ->
                        addJsonObject {
                            put("type", "input_image")
                            put("image_url", frame.dataUrl)
                        }
                    }
                }
            }
        }
        putJsonArray("tools") {
            addJsonObject {
                put("type", "web_search")
                put("search_context_size", request.depth.contextSize)
            }
        }
        put("max_output_tokens", MAX_OUTPUT_TOKENS)
    }

    companion object {
        private const val TAG = "GuideResponses"
        private const val MAX_OUTPUT_TOKENS = 4096
    }
}
