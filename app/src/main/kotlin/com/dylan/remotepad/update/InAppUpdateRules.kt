package com.dylan.remotepad.update

/**
 * 應用內更新什麼時候該叫出 Play 的對話框（docs/38 A2），抽成純函式好單測。
 *
 * 三個條件都要成立：Play 說有新版、這次更新允許走 flexible、距上次提示滿 [PROMPT_INTERVAL_MS]。
 * 上次提示時間比現在還晚（改過時鐘）時視為已滿，免得一個往回調的時鐘讓人永遠收不到提示。
 */
internal object InAppUpdateRules {

    /** 兩次提示至少隔 7 天：flexible 不擋人，但每次冷啟動都彈一次會很煩。 */
    const val PROMPT_INTERVAL_MS: Long = 7L * 24 * 60 * 60 * 1000

    fun shouldPrompt(
        updateAvailable: Boolean,
        flexibleAllowed: Boolean,
        nowMs: Long,
        lastPromptMs: Long,
    ): Boolean {
        if (!updateAvailable || !flexibleAllowed) return false
        if (lastPromptMs <= 0L || lastPromptMs > nowMs) return true
        return nowMs - lastPromptMs >= PROMPT_INTERVAL_MS
    }
}
