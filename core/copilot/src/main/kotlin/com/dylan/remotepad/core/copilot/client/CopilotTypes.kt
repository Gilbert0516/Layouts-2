package com.dylan.remotepad.core.copilot.client

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.JsonObject

/**
 * 服務商。四家只差 base URL、key、模型名、推理強度與輸出上限（docs/23/06 §3.3）：
 * Anthropic、Google、DeepSeek 都走各自的 OpenAI 相容端點，第四種讓使用者自己填。
 *
 * @param reasoningEffort 這家端點吃的 `reasoning_effort`；null 表示不吃（送了只會被忽略或 400）。
 * @param maxTokens 這家的輸出上限下限：實際送 max(這個值, [CopilotRequest.maxTokens])；null 表示照呼叫端給的值。
 * @param fastReasoningEffort [CopilotRequest.lowLatency] 時改送的推理強度；null 表示照 [reasoningEffort]。
 * @param jsonSchemaFormat 這家吃不吃 `response_format: json_schema`；false 時退成 `json_object`，schema 改寫進系統提示。
 * @param messagesBaseUrl 原生 Anthropic Messages 協定的 base URL（攻略搜尋的 web_search server tool 只在這條協定上，
 *   docs/23/08 §3.2）；null 表示這家不走 Messages。以 `/` 結尾。
 */
enum class CopilotProvider(
    val id: String,
    val fixedBaseUrl: String?,
    val reasoningEffort: String? = null,
    val maxTokens: Int? = null,
    val fastReasoningEffort: String? = null,
    val jsonSchemaFormat: Boolean = true,
    val messagesBaseUrl: String? = null,
) {
    ANTHROPIC("anthropic", "https://api.anthropic.com/v1/", messagesBaseUrl = "https://api.anthropic.com/v1/"),
    GOOGLE("google", "https://generativelanguage.googleapis.com/v1beta/openai/"),

    /**
     * V4.1 Flash（官方模型名 `deepseek-flash`）預設就開思考模式、預設強度 `high`；
     * 這裡明送一次，遠端哪天改預設也不會影響已經在用的版本。
     * 上限放到 4096：reasoning token 也算在 `max_tokens` 內，1024 會讓答案被截斷（`finish_reason=length`）。
     * `json_schema` 實測回 400「This response_format type is unavailable now」（2026-10-13），只能用 `json_object`。
     */
    DEEPSEEK(
        "deepseek",
        "https://api.deepseek.com/",
        reasoningEffort = DEEPSEEK_EFFORT_HIGH,
        maxTokens = DEEPSEEK_MAX_TOKENS,
        fastReasoningEffort = DEEPSEEK_EFFORT_LOW,
        jsonSchemaFormat = false,
        messagesBaseUrl = "https://api.deepseek.com/anthropic/v1/",
    ),
    OPENAI_COMPAT("openai", null);

    companion object {
        fun fromId(id: String?): CopilotProvider? = entries.firstOrNull { it.id == id }
    }
}

/** DeepSeek 的推理強度階梯是 none／low／high／max，官方預設 high。 */
private const val DEEPSEEK_EFFORT_HIGH: String = "high"

/** 代操作執行層與判官用：high 實測單步 3 到 8 秒、偶爾超過 15 秒逾時，跟不上每 2 秒一次的意圖更新。 */
private const val DEEPSEEK_EFFORT_LOW: String = "low"

/**
 * DeepSeek 思考模式的輸出上限下限：留給 reasoning + 答案，最壞情況約 0.005 美元一次。
 * 只是下限：代操作規劃層要的更多（Planner.MAX_TOKENS），4096 實測會被推理吃光、答案空白。
 */
private const val DEEPSEEK_MAX_TOKENS: Int = 4096

/** 一次請求用的完整服務商設定；[baseUrl] 一定以 `/` 結尾。 */
data class ProviderConfig(
    val provider: CopilotProvider,
    val apiKey: String,
    val model: String,
    val baseUrl: String,
)

/** 一張已編成 JPEG 並 base64 的幀。 */
data class CopilotFrame(val jpegBase64: String, val width: Int, val height: Int) {
    val dataUrl: String get() = "data:image/jpeg;base64,$jpegBase64"
}

/** thread 裡的一個文字回合；追問時只回傳文字，不回傳舊圖。 */
data class CopilotTurn(val role: Role, val text: String) {
    enum class Role { USER, ASSISTANT }
}

/** 要模型回 JSON 時的 schema；Anthropic 相容層忽略 response_format，client 會改用 tool call 拿同一份結構。 */
data class JsonSchemaSpec(val name: String, val schema: JsonObject)

data class CopilotRequest(
    val config: ProviderConfig,
    val system: String,
    val history: List<CopilotTurn>,
    val question: String,
    val frames: List<CopilotFrame>,
    val maxTokens: Int = DEFAULT_MAX_TOKENS,
    val jsonSchema: JsonSchemaSpec? = null,
    /**
     * 允許長回應（lab 代理的規劃層：2048 token 加推理，15 秒會逾時）；client 另開一個 60 秒逾時的連線。
     * 問畫面與語音指令不用，維持 15 秒讓使用者不會等太久。
     */
    val longTimeout: Boolean = false,
    /** 要快不要深（lab 代理的執行層與判官）：思考模式服務商改送 [CopilotProvider.fastReasoningEffort]。 */
    val lowLatency: Boolean = false,
) {
    companion object {
        /**
         * 不是 300：Anthropic 5.x 的 thinking token 也算在 max_tokens 內，回答長度靠提示詞限制。
         * 少數服務商有自己的下限，見 [CopilotProvider.maxTokens]。
         */
        const val DEFAULT_MAX_TOKENS: Int = 1024
    }
}

data class CopilotUsage(val promptTokens: Int, val completionTokens: Int)

sealed interface CopilotEvent {
    /** 串流中的一段文字。 */
    data class Text(val delta: String) : CopilotEvent

    /**
     * 整輪結束；[text] 是全文（JSON 模式時是 JSON 字串）。
     * [reasoning] 是思考模式服務商（DeepSeek 的 `reasoning_content`）回的推理全文；沒有就是 null。
     * 放在 Done 而不是另開子型別：feature/stream 對 CopilotEvent 有 exhaustive when，加子型別會連帶改產品端。
     */
    data class Done(
        val text: String,
        val finishReason: String?,
        val usage: CopilotUsage?,
        val reasoning: String? = null,
    ) : CopilotEvent

    data class Failed(val error: CopilotError) : CopilotEvent
}

/** 錯誤分類（docs/23/06 §3.3）：每一種對應一條字幕條文案；服務商的原始訊息只進 log。 */
sealed interface CopilotError {
    data object NoKey : CopilotError
    data object Unauthorized : CopilotError
    data object RateLimited : CopilotError
    data object Timeout : CopilotError
    data object Network : CopilotError
    data object Refused : CopilotError
    data class Server(val status: Int) : CopilotError
    data class Malformed(val detail: String) : CopilotError
    data class Unknown(val detail: String) : CopilotError

    /** 服務商組織層關閉了網路搜尋（Anthropic 回 400 且訊息提到 web search，docs/23/08 §3.4）；只有攻略搜尋會遇到。 */
    data object SearchDisabled : CopilotError

    /** 埋點用的短代號。 */
    val tag: String
        get() = when (this) {
            NoKey -> "no_key"
            Unauthorized -> "unauthorized"
            RateLimited -> "rate_limited"
            Timeout -> "timeout"
            Network -> "network"
            Refused -> "refused"
            is Server -> "server"
            is Malformed -> "malformed"
            is Unknown -> "unknown"
            SearchDisabled -> "search_disabled"
        }
}

sealed interface ProbeResult {
    data class Ok(val latencyMs: Long, val reply: String) : ProbeResult
    data class Failed(val error: CopilotError, val latencyMs: Long) : ProbeResult
}

interface CopilotClient {
    /** 串流回覆：零到多個 [CopilotEvent.Text]，最後一個 [CopilotEvent.Done] 或 [CopilotEvent.Failed]。 */
    fun stream(request: CopilotRequest): Flow<CopilotEvent>

    /** 非串流；給要整份 JSON 的呼叫端（演示工具）。回 [CopilotEvent.Done] 或 [CopilotEvent.Failed]。 */
    suspend fun complete(request: CopilotRequest): CopilotEvent

    /** 測試連線：送一張小測試圖，量延遲。 */
    suspend fun probe(config: ProviderConfig): ProbeResult
}
