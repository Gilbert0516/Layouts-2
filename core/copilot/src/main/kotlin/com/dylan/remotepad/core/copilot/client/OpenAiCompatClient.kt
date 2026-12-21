package com.dylan.remotepad.core.copilot.client

import android.os.SystemClock
import android.util.Log
import com.aallam.openai.api.chat.ChatCompletionRequest
import com.aallam.openai.api.chat.ChatMessage
import com.aallam.openai.api.chat.ChatResponseFormat
import com.aallam.openai.api.chat.ChatRole
import com.aallam.openai.api.chat.ContentPart
import com.aallam.openai.api.chat.Effort
import com.aallam.openai.api.chat.ImagePart
import com.aallam.openai.api.chat.JsonSchema
import com.aallam.openai.api.chat.ListContent
import com.aallam.openai.api.chat.TextPart
import com.aallam.openai.api.chat.Tool
import com.aallam.openai.api.chat.ToolCall
import com.aallam.openai.api.chat.ToolChoice
import com.aallam.openai.api.core.Parameters
import com.aallam.openai.api.exception.AuthenticationException
import com.aallam.openai.api.exception.InvalidRequestException
import com.aallam.openai.api.exception.OpenAIAPIException
import com.aallam.openai.api.exception.OpenAIHttpException
import com.aallam.openai.api.exception.OpenAIIOException
import com.aallam.openai.api.exception.OpenAIServerException
import com.aallam.openai.api.exception.OpenAITimeoutException
import com.aallam.openai.api.exception.PermissionException
import com.aallam.openai.api.exception.RateLimitException
import com.aallam.openai.api.http.Timeout
import com.aallam.openai.api.logging.LogLevel
import com.aallam.openai.api.model.ModelId
import com.aallam.openai.client.LoggingConfig
import com.aallam.openai.client.OpenAI
import com.aallam.openai.client.OpenAIConfig
import com.aallam.openai.client.OpenAIHost
import com.aallam.openai.client.RetryStrategy
import io.ktor.client.engine.okhttp.OkHttp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration.Companion.seconds

/**
 * 唯一的服務商 client（docs/23/06 §3.3）：四家都走 OpenAI 相容的 Chat Completions。
 *
 * - 連線 5 秒、整個請求 15 秒逾時，不重試（逾時就顯示「服務商沒回應」）。
 * - 不送 temperature／top_p：Anthropic 相容層在 4.7 以上模型對非預設值回 400。
 * - `reasoning_effort` 只送 [CopilotProvider.reasoningEffort] 有值的服務商（DeepSeek 固定 high）。
 * - 要 JSON 時：Google 與 OpenAI 相容走 `response_format`；Anthropic 相容層忽略它，改把 schema
 *   定義成一個 tool 讓模型呼叫（tools 完整支援，但 `strict` 被忽略）；DeepSeek 不吃 `json_schema`，
 *   退成 `json_object` 並把 schema 附在系統提示。呼叫端一律防禦式解析。
 */
@Singleton
class OpenAiCompatClient @Inject constructor() : CopilotClient {

    private class Cached(val key: String, val api: OpenAI)

    @Volatile
    private var cached: Cached? = null

    private fun api(config: ProviderConfig, long: Boolean = false): OpenAI {
        val key = "${config.baseUrl}|${config.apiKey}|$long"
        cached?.let { if (it.key == key) return it.api }
        synchronized(this) {
            cached?.let { if (it.key == key) return it.api }
            cached?.api?.close()
            val created = OpenAI(
                OpenAIConfig(
                    token = config.apiKey,
                    logging = LoggingConfig(logLevel = LogLevel.None),
                    timeout = (if (long) LONG_REQUEST_TIMEOUT else REQUEST_TIMEOUT).let {
                        Timeout(request = it, connect = CONNECT_TIMEOUT, socket = it)
                    },
                    host = OpenAIHost(baseUrl = config.baseUrl),
                    retry = RetryStrategy(maxRetries = 0),
                    engine = OkHttp.create(),
                ),
            )
            cached = Cached(key, created)
            return created
        }
    }

    override fun stream(request: CopilotRequest): Flow<CopilotEvent> = flow {
        val text = StringBuilder()
        val reasoning = StringBuilder()
        var finish: String? = null
        var usage: CopilotUsage? = null
        try {
            api(request.config, request.longTimeout).chatCompletions(build(request)).collect { chunk ->
                chunk.usage?.let { usage = CopilotUsage(it.promptTokens ?: 0, it.completionTokens ?: 0) }
                val choice = chunk.choices.firstOrNull() ?: return@collect
                choice.finishReason?.let { finish = it.value }
                // 推理不逐段往外丟（不新增事件型別），累積起來在 Done 一次帶出
                choice.delta?.reasoningContent?.let { reasoning.append(it) }
                val delta = choice.delta?.content
                if (!delta.isNullOrEmpty()) {
                    text.append(delta)
                    emit(CopilotEvent.Text(delta))
                }
            }
            emit(finishEvent(text.toString(), finish, usage, reasoning.toString().ifEmpty { null }))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "stream failed: ${e.logLine()}", e)
            emit(CopilotEvent.Failed(e.toError()))
        }
    }

    override suspend fun complete(request: CopilotRequest): CopilotEvent = try {
        val completion = api(request.config, request.longTimeout).chatCompletion(build(request))
        val choice = completion.choices.firstOrNull()
        val message = choice?.message
        val toolArgs = (message?.toolCalls?.firstOrNull() as? ToolCall.Function)?.function?.argumentsOrNull
        val text = when {
            request.jsonSchema != null && !toolArgs.isNullOrBlank() -> toolArgs
            else -> message?.content.orEmpty()
        }
        val usage = completion.usage?.let { CopilotUsage(it.promptTokens ?: 0, it.completionTokens ?: 0) }
        finishEvent(text, choice?.finishReason?.value, usage, message?.reasoningContent?.takeIf { it.isNotEmpty() })
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "request failed: ${e.logLine()}", e)
        CopilotEvent.Failed(e.toError())
    }

    override suspend fun probe(config: ProviderConfig): ProbeResult {
        val started = SystemClock.elapsedRealtime()
        val request = CopilotRequest(
            config = config,
            system = "Reply with one short sentence describing the image.",
            history = emptyList(),
            question = "What color is this image?",
            frames = listOf(ProbeImage.frame()),
            maxTokens = 256,
        )
        return when (val event = complete(request)) {
            is CopilotEvent.Done -> ProbeResult.Ok(SystemClock.elapsedRealtime() - started, event.text.trim())
            is CopilotEvent.Failed -> ProbeResult.Failed(event.error, SystemClock.elapsedRealtime() - started)
            is CopilotEvent.Text -> ProbeResult.Failed(CopilotError.Malformed("stream event from complete"), 0)
        }
    }

    private fun finishEvent(text: String, finish: String?, usage: CopilotUsage?, reasoning: String? = null): CopilotEvent =
        if (finish == "content_filter" || finish == "refusal") CopilotEvent.Failed(CopilotError.Refused)
        else CopilotEvent.Done(text, finish, usage, reasoning)

    private fun build(request: CopilotRequest): ChatCompletionRequest {
        val provider = request.config.provider
        val useTool = request.jsonSchema != null && provider == CopilotProvider.ANTHROPIC
        val jsonObject = request.jsonSchema != null && !useTool && !provider.jsonSchemaFormat
        val system = when {
            useTool -> request.system + "\nAlways respond by calling the `${request.jsonSchema!!.name}` tool with the required fields."
            // json_object 模式不帶 schema，模型只能從提示詞知道欄位；DeepSeek 也要求提示詞裡出現 "json" 字樣
            jsonObject -> request.system + "\nThe reply must be a single json object (no markdown fences) that follows this JSON schema:\n" +
                request.jsonSchema!!.schema.toString()
            else -> request.system
        }
        val messages = buildList {
            add(ChatMessage(role = ChatRole.System, content = system))
            for (turn in request.history) {
                val role = if (turn.role == CopilotTurn.Role.USER) ChatRole.User else ChatRole.Assistant
                add(ChatMessage(role = role, content = turn.text))
            }
            val parts = buildList<ContentPart> {
                request.frames.forEach { add(ImagePart(url = it.dataUrl)) }
                add(TextPart(request.question))
            }
            add(ChatMessage(role = ChatRole.User, messageContent = ListContent(parts)))
        }
        val schema = request.jsonSchema
        return ChatCompletionRequest(
            model = ModelId(request.config.model),
            messages = messages,
            // 思考模式服務商有下限（DeepSeek 的 reasoning token 也算在 max_tokens 內），呼叫端要更多就照給。
            maxTokens = maxOf(request.config.provider.maxTokens ?: 0, request.maxTokens),
            // 只有吃這個欄位的端點才送（目前是 DeepSeek，預設 high）；其他家送了會被忽略或 400。
            reasoningEffort = provider.effort(request.lowLatency)?.let { Effort(it) },
            responseFormat = when {
                schema == null || useTool -> null
                jsonObject -> ChatResponseFormat.JsonObject
                else -> ChatResponseFormat.jsonSchema(JsonSchema(name = schema.name, schema = schema.schema, strict = false))
            },
            tools = if (schema != null && useTool) {
                listOf(Tool.function(name = schema.name, description = "Structured reply", parameters = Parameters(schema.schema)))
            } else null,
            toolChoice = if (schema != null && useTool) ToolChoice.Auto else null,
        )
    }

    private fun CopilotProvider.effort(lowLatency: Boolean): String? =
        if (lowLatency) fastReasoningEffort ?: reasoningEffort else reasoningEffort

    /**
     * 服務商的原始訊息只進 log（docs/23/06 §3.3）：使用者只看得到分類後的文案。
     * 沒有這行，DeepSeek 的 402／422 之類的非標準碼只會顯示「發生錯誤，再試一次」，查不出原因。
     */
    private fun Throwable.logLine(): String = when (this) {
        is OpenAIAPIException -> "HTTP $statusCode ${error.detail?.message ?: error.detail?.code ?: ""}".trim()
        else -> "${this::class.simpleName}: ${message.orEmpty()}"
    }

    private fun Throwable.toError(): CopilotError = when (this) {
        is AuthenticationException, is PermissionException -> CopilotError.Unauthorized
        is RateLimitException -> CopilotError.RateLimited
        is InvalidRequestException -> CopilotError.Malformed(message ?: "invalid request")
        // openai-kotlin 只認 400／401／403／404／409／415／429，其餘 4xx 都落進 UnknownAPIException。
        // DeepSeek 用 402（餘額不足）與 422（參數不合），不接就會變成查不出原因的通用文案。
        is OpenAIAPIException -> when {
            statusCode == 402 -> CopilotError.RateLimited
            statusCode == 422 -> CopilotError.Malformed(message ?: "invalid parameters")
            statusCode >= 500 -> CopilotError.Server(statusCode)
            else -> CopilotError.Unknown("$statusCode ${message.orEmpty()}")
        }
        is OpenAIServerException -> CopilotError.Server(500)
        is OpenAIHttpException -> CopilotError.Network
        is OpenAITimeoutException -> CopilotError.Timeout
        is OpenAIIOException -> CopilotError.Network
        else -> CopilotError.Unknown(this::class.simpleName ?: "error")
    }

    companion object {
        private const val TAG = "CopilotClient"
        private val CONNECT_TIMEOUT = 5.seconds
        private val REQUEST_TIMEOUT = 15.seconds

        /** [CopilotRequest.longTimeout]：規劃層一次 2048 token 加推理；DeepSeek 固定 4096 更久。 */
        private val LONG_REQUEST_TIMEOUT = 60.seconds
    }
}
