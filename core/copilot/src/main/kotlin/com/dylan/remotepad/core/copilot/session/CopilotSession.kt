package com.dylan.remotepad.core.copilot.session

import com.dylan.remotepad.core.copilot.client.CopilotClient
import com.dylan.remotepad.core.copilot.client.CopilotEvent
import com.dylan.remotepad.core.copilot.client.CopilotFrame
import com.dylan.remotepad.core.copilot.client.CopilotRequest
import com.dylan.remotepad.core.copilot.client.CopilotTurn
import com.dylan.remotepad.core.copilot.client.ProviderConfig
import com.dylan.remotepad.core.copilot.prompt.PromptCatalog
import com.dylan.remotepad.core.copilot.prompt.PromptContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.onEach

/**
 * 一條對話 thread（docs/23/06 §3.3）：保留最近 [MAX_ROUNDS] 輪的文字，追問時只帶新取的幀。
 * 一個串流會話一個 session；離開串流頁丟掉。
 */
class CopilotSession(private val client: CopilotClient) {

    private val history = ArrayDeque<CopilotTurn>()

    val rounds: Int get() = history.size / 2

    fun clear() = history.clear()

    fun ask(
        config: ProviderConfig,
        context: PromptContext,
        question: String,
        frames: List<CopilotFrame>,
    ): Flow<CopilotEvent> {
        val request = CopilotRequest(
            config = config,
            system = PromptCatalog.system(context),
            history = history.toList(),
            question = question,
            frames = frames,
        )
        return client.stream(request).onEach { event ->
            if (event is CopilotEvent.Done && event.text.isNotBlank()) {
                history.addLast(CopilotTurn(CopilotTurn.Role.USER, question))
                history.addLast(CopilotTurn(CopilotTurn.Role.ASSISTANT, event.text))
                while (history.size > MAX_ROUNDS * 2) {
                    history.removeFirst()
                    history.removeFirst()
                }
            }
        }
    }

    companion object {
        const val MAX_ROUNDS: Int = 3
    }
}
