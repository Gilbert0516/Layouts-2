package com.dylan.remotepad.core.copilot.guide

import com.dylan.remotepad.core.copilot.client.CopilotClient
import com.dylan.remotepad.core.copilot.client.CopilotEvent
import com.dylan.remotepad.core.copilot.client.CopilotRequest
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 知識模式（docs/23/08 §3.2）：自填的 OpenAI 相容端點（OpenRouter、Ollama…）沒有可靠的搜尋工具，
 * 包既有 [CopilotClient.stream]，提示詞同一份，結果標 `searched = false`、沒有來源。
 */
@Singleton
class PlainGuideClient @Inject constructor(
    private val client: CopilotClient,
) : GuideClient {

    override fun research(request: GuideRequest): Flow<GuideEvent> {
        val copilotRequest = CopilotRequest(
            config = request.config,
            system = GuidePrompts.system(request),
            history = emptyList(),
            question = GuidePrompts.userMessage(request),
            frames = listOfNotNull(request.frame),
            maxTokens = MAX_TOKENS,
            longTimeout = true,
        )
        return client.stream(copilotRequest).map { event ->
            when (event) {
                is CopilotEvent.Text -> GuideEvent.Text(event.delta)
                is CopilotEvent.Done -> GuideEvent.Done(
                    GuideResult(
                        markdown = event.text,
                        sources = emptyList(),
                        searchCount = 0,
                        usage = event.usage,
                        searchSuggestionsHtml = null,
                        searched = false,
                    ),
                )

                is CopilotEvent.Failed -> GuideEvent.Failed(event.error)
            }
        }
    }

    private companion object {
        const val MAX_TOKENS = 4096
    }
}
