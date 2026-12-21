package com.dylan.remotepad.core.copilot.guide

import com.dylan.remotepad.core.copilot.client.CopilotError
import com.dylan.remotepad.core.copilot.client.CopilotFrame
import com.dylan.remotepad.core.copilot.client.CopilotTurn
import com.dylan.remotepad.core.copilot.client.CopilotUsage
import com.dylan.remotepad.core.copilot.client.ProviderConfig
import kotlinx.coroutines.flow.Flow

/**
 * 搜尋深度（docs/23/08 §3.4）：Messages 協定對應 `max_uses`、Responses 對應 `search_context_size`，
 * Gemini 沒有對應參數，只靠提示詞裡的搜尋次數上限。
 */
enum class GuideDepth(val id: String, val maxUses: Int, val contextSize: String) {
    LOW("low", 3, "low"),
    MEDIUM("medium", 5, "medium"),
    HIGH("high", 8, "high");

    companion object {
        fun fromId(id: String?): GuideDepth = entries.firstOrNull { it.id == id } ?: MEDIUM
    }
}

/** 一個來源；[title] 服務商沒給就是 null，UI 改顯示網域。 */
data class GuideSource(val url: String, val title: String?)

/** 版型四節的當地語言標題，由 UI 從字串資源帶進來（解析時以順序不以文字判定節）。 */
data class GuideSections(val summary: String, val prep: String, val steps: String, val pitfalls: String)

/** 一次研究或追問（docs/23/08 §3.4）。每次都是獨立請求，追問的上下文以純文字放進 user 訊息。 */
data class GuideRequest(
    val config: ProviderConfig,
    val topic: String,
    val gameName: String?,
    val isPs5: Boolean,
    /** 要模型用的語言的英文名，例如 "Traditional Chinese"。 */
    val languageName: String,
    val sections: GuideSections,
    val depth: GuideDepth,
    val searchInEnglishToo: Boolean,
    /** 追問時帶上一版攻略全文。 */
    val priorGuide: String? = null,
    /** 最近幾則問答（USER／ASSISTANT 交錯）。 */
    val priorFollowUps: List<CopilotTurn> = emptyList(),
    /** null = 首次研究；非 null = 追問文字。 */
    val followUp: String? = null,
    val frame: CopilotFrame? = null,
)

/**
 * 一次研究的結果，隨 [GuideEvent.Done] 給。
 *
 * @param sources 去重、保序；Messages 協定把文中引用的排前面，其餘搜尋結果在後。
 * @param searched 走的是有搜尋工具的協定（Plain 為 false）；不代表模型真的搜了，那要看 [searchCount]。
 * @param searchIncomplete 部分搜尋失敗但仍拿到文字（Anthropic 的 `web_search_tool_result_error`），面板加一行提示。
 */
data class GuideResult(
    val markdown: String,
    val sources: List<GuideSource>,
    val searchCount: Int,
    val usage: CopilotUsage?,
    val searchSuggestionsHtml: String?,
    val searched: Boolean,
    val searchIncomplete: Boolean = false,
)

sealed interface GuideEvent {
    /** 一次搜尋開始；[query] 拿不到（Gemini）就是 null。 */
    data class Searching(val query: String?) : GuideEvent

    data class Text(val delta: String) : GuideEvent
    data class Done(val result: GuideResult) : GuideEvent
    data class Failed(val error: CopilotError) : GuideEvent
}

interface GuideClient {
    /** 零到多個 [GuideEvent.Searching]／[GuideEvent.Text]，最後一個 [GuideEvent.Done] 或 [GuideEvent.Failed]。 */
    fun research(request: GuideRequest): Flow<GuideEvent>
}

/** 來源收集：以 url 去重、保序；同一個 url 後來才拿到標題時補上。 */
internal class SourceCollector {
    private val map = LinkedHashMap<String, GuideSource>()

    fun add(url: String?, title: String?) {
        val u = url?.trim()?.takeIf { it.isNotEmpty() } ?: return
        val t = title?.trim()?.takeIf { it.isNotEmpty() }
        val existing = map[u]
        if (existing == null) map[u] = GuideSource(u, t)
        else if (existing.title == null && t != null) map[u] = GuideSource(u, t)
    }

    val size: Int get() = map.size

    fun list(): List<GuideSource> = map.values.toList()
}
