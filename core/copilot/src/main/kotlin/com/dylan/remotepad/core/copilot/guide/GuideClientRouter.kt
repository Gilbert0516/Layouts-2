package com.dylan.remotepad.core.copilot.guide

import com.dylan.remotepad.core.copilot.client.CopilotProvider
import com.dylan.remotepad.core.copilot.client.ProviderConfig
import kotlinx.coroutines.flow.Flow
import java.net.URI
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 依服務商（與 base URL）選協定（docs/23/08 §3.1）：
 * Anthropic／DeepSeek → Messages；Google → Gemini；OpenAI 相容且 host 是 api.openai.com → Responses；
 * 其他自填端點 → Plain（知識模式，沒有搜尋）。Hilt 把 [GuideClient] 綁到這裡。
 */
@Singleton
class GuideClientRouter @Inject constructor(
    private val messages: MessagesGuideClient,
    private val gemini: GeminiGuideClient,
    private val responses: ResponsesGuideClient,
    private val plain: PlainGuideClient,
) : GuideClient {

    fun clientFor(config: ProviderConfig): GuideClient = when (protocolOf(config)) {
        GuideProtocol.MESSAGES -> messages
        GuideProtocol.GEMINI -> gemini
        GuideProtocol.RESPONSES -> responses
        GuideProtocol.PLAIN -> plain
    }

    /** 這份設定能不能搜網路；false 時 UI 標「知識模式」。 */
    fun supportsSearch(config: ProviderConfig): Boolean = protocolOf(config) != GuideProtocol.PLAIN

    override fun research(request: GuideRequest): Flow<GuideEvent> = clientFor(request.config).research(request)

    companion object {
        /** 純函式，單測用。host 用 java.net.URI 取，不靠 android.net.Uri。 */
        fun protocolOf(config: ProviderConfig): GuideProtocol = when (config.provider) {
            CopilotProvider.ANTHROPIC, CopilotProvider.DEEPSEEK -> GuideProtocol.MESSAGES
            CopilotProvider.GOOGLE -> GuideProtocol.GEMINI
            CopilotProvider.OPENAI_COMPAT ->
                if (hostOf(config.baseUrl).equals(OPENAI_HOST, ignoreCase = true)) GuideProtocol.RESPONSES
                else GuideProtocol.PLAIN
        }

        private fun hostOf(url: String): String? = try {
            URI(url.trim()).host
        } catch (_: Exception) {
            null
        }

        private const val OPENAI_HOST = "api.openai.com"
    }
}

enum class GuideProtocol { MESSAGES, GEMINI, RESPONSES, PLAIN }
