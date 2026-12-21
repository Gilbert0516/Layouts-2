package com.dylan.remotepad.core.copilot.prompt

/** 系統提示詞對應的模式（docs/23/06 §3.4）。簡化提示已隨攻略面板移除（docs/23/08 §2.3）。 */
enum class CopilotMode { COACH, DESCRIBE }

/**
 * 組提示詞要的上下文。[languageName] 是要模型用的語言的英文名（例如 "Traditional Chinese"），
 * 由呼叫端從 app 語系算出來；[gameName] 為 null 時要模型自己猜並標「推測」。
 */
data class PromptContext(
    val gameName: String?,
    val isPs5: Boolean,
    val languageName: String,
    val mode: CopilotMode,
)

/**
 * 系統提示詞（docs/23/06 §3.4）。內建在程式碼裡；[VERSION] 只給埋點對照，提示詞一改就加一。
 * 英文寫、要求以使用者語言回答：對多語系最穩，也最省 token。
 */
object PromptCatalog {
    const val VERSION: Int = 1

    /** 回答裡標「推測」用的前綴；字幕條靠它決定要不要顯示標籤。 */
    const val GUESS_PREFIX: String = "[guess]"

    fun system(context: PromptContext): String {
        val console = if (context.isPs5) "PlayStation 5" else "PlayStation 4"
        val game = context.gameName?.takeIf { it.isNotBlank() }?.let { "The game is \"$it\"." }
            ?: "The game is unknown: infer it from the screen and start your reply with $GUESS_PREFIX."
        val language = "Reply in ${context.languageName}."
        return when (context.mode) {
            CopilotMode.COACH -> buildString {
                append("You are an in-game co-pilot for a player streaming their $console to a phone. ")
                append("Answer only from the screenshot(s) and the question; the first image, if there are two, was taken a few seconds earlier. ")
                append("Keep it under 60 words. If you are not sure, say so, and start guesses with \"Maybe\". ")
                append("Never judge whether something could get the player banned or whether a purchase is worth it: reply exactly \"I don't make that call.\" ")
                append("Name buttons by their PlayStation names (Cross, Circle, Square, Triangle, L1, R2, Options...). ")
                append(game).append(' ').append(language)
            }

            CopilotMode.DESCRIBE -> buildString {
                append("You describe the screen for a blind player on a $console. ")
                append("First state the single most important thing on screen in one sentence, then read out all on-screen text in reading order, verbatim. ")
                append("No commentary, no advice. ")
                append(game).append(' ').append(language)
            }
        }
    }

    /** 口述畫面的固定問題（使用者按「唸給我聽」時沒有自己的問題）。 */
    const val DESCRIBE_QUESTION: String = "Describe the screen."
}
