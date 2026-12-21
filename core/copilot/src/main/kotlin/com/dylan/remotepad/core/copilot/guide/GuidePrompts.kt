package com.dylan.remotepad.core.copilot.guide

import com.dylan.remotepad.core.copilot.client.CopilotTurn

/**
 * 攻略搜尋的提示詞（docs/23/08 §3.5）。英文寫、要求以使用者語言回答；[VERSION] 只給埋點對照，一改就加一。
 *
 * 版型三個 `##` 節的標題由 [GuideRequest.sections] 帶當地語言進來（summary 是引用行，只給 UI 用、不進提示詞）；
 * app 解析時以順序判定節，不比對文字。
 * 追問不走原生多輪：上一版攻略與最近問答以純文字放進 user 訊息（§3.4），三家行為一致。
 */
object GuidePrompts {
    const val VERSION: Int = 1

    /** 追問短答的字數上限（CJK 以字計）。 */
    private const val SHORT_ANSWER_MAX = 120

    /** 整份攻略的字數上限（CJK 以字計）。 */
    private const val GUIDE_MAX = 600

    fun system(request: GuideRequest): String = buildString {
        val console = if (request.isPs5) "PS5" else "PS4"
        val sections = request.sections
        append("You are a PlayStation game walkthrough researcher. ")
        append("Your reader is playing the game on their $console right now and will follow your guide step by step while playing. ")
        append("Name buttons by their PlayStation names (Cross, Circle, Square, Triangle, L1, R2, Options, touch pad...).\n\n")

        append("Search rules:\n")
        append("- Search the web before answering. Make at least one search with English keywords.\n")
        if (request.languageName != "English" && request.searchInEnglishToo) {
            append("- Also make at least one search in ${request.languageName}.\n")
        } else if (request.languageName != "English") {
            append("- Prefer sources written in ${request.languageName}.\n")
        }
        append("- Use at most ${request.depth.maxUses} searches.\n")
        append("- Prefer wikis and written walkthroughs with concrete steps; do not rely on videos alone.\n")
        append("- If sources disagree or you are not sure, say that sources disagree instead of guessing.\n\n")

        append("Content rules:\n")
        append("- Never suggest irreversible actions such as deleting save data, trading items away, or spending real money.\n")
        append("- Never judge whether something could get the player banned or whether a purchase is worth it.\n")
        append("- Do not write a sources or references section; the app builds it from your citations.\n")
        append("- Keep the whole guide under $GUIDE_MAX words (count each CJK character as one word).\n\n")

        append("Use exactly this Markdown layout, with these section headings verbatim:\n")
        append("# <title: game name + topic>\n")
        append("> <one-sentence conclusion; mention the platform ($console) and game version if the sources say>\n")
        append("## ${sections.prep}\n")
        append("- <bullets: level, gear, consumables, prerequisite quests>\n")
        append("## ${sections.steps}\n")
        append("1. <imperative sentence, one action per step>\n")
        append("2. ...\n")
        append("## ${sections.pitfalls}\n")
        append("- <symptom> → <fix>\n")

        if (request.followUp != null) {
            append("\nThis is a follow-up about the current guide, which is given in the user message. ")
            append("If the player asks to change the build, difficulty or game version, or points out a wrong step, ")
            append("output the whole revised guide in the same layout, starting with \"# \". ")
            append("Otherwise answer directly in at most $SHORT_ANSWER_MAX words and do not start with \"#\".\n")
            if (request.frame != null) {
                append("The attached image is the player's screen right now, showing their current progress.\n")
            }
        } else if (request.frame != null) {
            append("\nThe attached image is the player's screen right now.\n")
        }

        append("\nReply in ${request.languageName}.")
    }

    fun userMessage(request: GuideRequest): String {
        val followUp = request.followUp
        if (followUp == null) {
            val game = request.gameName?.takeIf { it.isNotBlank() } ?: "unknown"
            return "Game: $game\nTopic: ${request.topic}"
        }
        return buildString {
            request.priorGuide?.takeIf { it.isNotBlank() }?.let {
                append("Current guide:\n").append(it.trim()).append("\n\n")
            }
            if (request.priorFollowUps.isNotEmpty()) {
                append("Recent questions:\n")
                for (turn in request.priorFollowUps) {
                    append(if (turn.role == CopilotTurn.Role.USER) "Q: " else "A: ")
                    append(turn.text.trim()).append('\n')
                }
                append('\n')
            }
            append("Follow-up: ").append(followUp)
        }
    }

    /** 追問的回應以 `# ` 開頭就是整份新版攻略，否則是短答。 */
    fun isRevision(markdown: String): Boolean = markdown.trimStart().startsWith("# ")
}
