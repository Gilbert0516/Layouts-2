package com.dylan.remotepad.core.copilot.guide

import com.dylan.remotepad.core.copilot.client.CopilotFrame
import com.dylan.remotepad.core.copilot.client.CopilotTurn
import com.dylan.remotepad.core.copilot.client.ProviderConfig
import kotlinx.coroutines.flow.Flow
import java.util.UUID
import javax.inject.Inject

/**
 * 一份攻略的 thread 邏輯（docs/23/08 §3.4）：不持狀態、不持 UI 狀態，只給 ViewModel 組請求與併結果。
 * 追問上下文 = 最新版攻略全文 ＋ 最近 [MAX_FOLLOW_UPS] 則問答，以純文字送出。
 */
class GuideSession @Inject constructor(
    private val client: GuideClient,
) {
    fun research(request: GuideRequest): Flow<GuideEvent> = client.research(request)

    /**
     * 把一次 Done 併進 Guide：
     * - `followUp == null`（首次或重新研究）→ 新 Guide，或在既有 Guide 加一版並清勾選；
     * - 追問且回應是整份新版（[GuidePrompts.isRevision]）→ 加一版並清 checkedSteps；
     * - 其餘追問 → 加一則 [GuideFollowUp]。
     */
    fun merge(existing: Guide?, request: GuideRequest, result: GuideResult, now: Long): Guide {
        val version = GuideVersion(
            markdown = result.markdown,
            sources = result.sources,
            createdAt = now,
            searched = result.searched,
            searchSuggestionsHtml = result.searchSuggestionsHtml,
        )
        val followUp = request.followUp
        if (existing == null) {
            return Guide(
                id = UUID.randomUUID().toString(),
                gameName = request.gameName?.takeIf { it.isNotBlank() },
                topic = request.topic,
                providerId = request.config.provider.id,
                model = request.config.model,
                createdAt = now,
                updatedAt = now,
                versions = listOf(version),
                followUps = emptyList(),
                checkedSteps = emptySet(),
            )
        }
        if (followUp == null || GuidePrompts.isRevision(result.markdown)) {
            return existing.copy(
                providerId = request.config.provider.id,
                model = request.config.model,
                updatedAt = now,
                versions = existing.versions + version,
                checkedSteps = emptySet(),
            )
        }
        return existing.copy(
            updatedAt = now,
            followUps = existing.followUps + GuideFollowUp(
                question = followUp,
                answer = result.markdown.trim(),
                withFrame = request.frame != null,
                createdAt = now,
            ),
        )
    }

    fun buildRequest(
        config: ProviderConfig,
        guide: Guide?,
        topic: String,
        gameName: String?,
        isPs5: Boolean,
        languageName: String,
        sections: GuideSections,
        depth: GuideDepth,
        english: Boolean,
        followUp: String?,
        frame: CopilotFrame?,
    ): GuideRequest {
        val isFollowUp = followUp != null && guide != null
        return GuideRequest(
            config = config,
            topic = topic,
            gameName = gameName,
            isPs5 = isPs5,
            languageName = languageName,
            sections = sections,
            depth = depth,
            searchInEnglishToo = english,
            priorGuide = if (isFollowUp) guide?.latest?.markdown else null,
            priorFollowUps = if (isFollowUp) recentTurns(guide!!) else emptyList(),
            followUp = followUp,
            frame = frame,
        )
    }

    private fun recentTurns(guide: Guide): List<CopilotTurn> =
        guide.followUps.takeLast(MAX_FOLLOW_UPS).flatMap {
            listOf(CopilotTurn(CopilotTurn.Role.USER, it.question), CopilotTurn(CopilotTurn.Role.ASSISTANT, it.answer))
        }

    companion object {
        /** 追問帶最近幾則問答（每則一問一答）。 */
        const val MAX_FOLLOW_UPS: Int = 4
    }
}
