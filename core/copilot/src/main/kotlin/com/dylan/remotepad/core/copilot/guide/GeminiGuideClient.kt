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
import kotlinx.serialization.json.putJsonObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Gemini 原生 `streamGenerateContent`＋Grounding with Google Search（docs/23/08 §3.2、§3.4）。
 * OpenAI 相容層要 extra_body 才能開搜尋，openai-kotlin 不支援，所以直打原生端點。
 *
 * 服務條款要求顯示 Search Suggestions：`searchEntryPoint.renderedContent` 隨 [GuideResult.searchSuggestionsHtml] 給 UI。
 */
@Singleton
class GeminiGuideClient @Inject constructor(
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
        val model = request.config.model.removePrefix("models/")
        val url = "${GEMINI_BASE_URL}models/$model:streamGenerateContent?alt=sse"
        val headers = mapOf("x-goog-api-key" to request.config.apiKey)
        val pending = ArrayList<GuideEvent>()
        val parser = GeminiStreamParser { pending += it }
        // Gemini 沒有逐次搜尋事件：送出就先亮「搜尋中」
        send(GuideEvent.Searching(null))
        http.postSse(url, headers, body(request)) { event, data ->
            parser.onEvent(event, data)
            for (e in pending) send(e)
            pending.clear()
        }
        val error = parser.error
        when {
            error != null -> send(GuideEvent.Failed(error))
            parser.textSoFar.isBlank() -> send(GuideEvent.Failed(CopilotError.Malformed("empty response")))
            else -> send(GuideEvent.Done(parser.finish()))
        }
    }

    private fun body(request: GuideRequest): JsonObject = buildJsonObject {
        putJsonObject("system_instruction") {
            putJsonArray("parts") { addJsonObject { put("text", GuidePrompts.system(request)) } }
        }
        putJsonArray("contents") {
            addJsonObject {
                put("role", "user")
                putJsonArray("parts") {
                    addJsonObject { put("text", GuidePrompts.userMessage(request)) }
                    request.frame?.let { frame ->
                        addJsonObject {
                            putJsonObject("inline_data") {
                                put("mime_type", "image/jpeg")
                                put("data", frame.jpegBase64)
                            }
                        }
                    }
                }
            }
        }
        putJsonArray("tools") { addJsonObject { putJsonObject("google_search") {} } }
        putJsonObject("generationConfig") { put("maxOutputTokens", MAX_OUTPUT_TOKENS) }
    }

    companion object {
        private const val TAG = "GuideGemini"

        /** 原生端點；[com.dylan.remotepad.core.copilot.client.CopilotProvider.GOOGLE] 的 fixedBaseUrl 是 OpenAI 相容層，不能用。 */
        const val GEMINI_BASE_URL: String = "https://generativelanguage.googleapis.com/v1beta/"
        private const val MAX_OUTPUT_TOKENS = 4096
    }
}
