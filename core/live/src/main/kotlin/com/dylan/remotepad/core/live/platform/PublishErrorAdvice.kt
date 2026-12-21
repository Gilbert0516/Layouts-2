package com.dylan.remotepad.core.live.platform

import com.dylan.remotepad.core.live.api.PublishError

/** 錯誤頁上的動作按鈕（docs/28 §4.6「每種錯誤對應一個動作按鈕」）。[labelKey] 是按鈕字的字串資源名。 */
enum class AdviceAction(val labelKey: String) {
    /** 回目的地編輯，焦點在金鑰欄。 */
    REPASTE_KEY("live_error_action_repaste_key"),

    /** 回目的地編輯，焦點在伺服器位址欄。 */
    EDIT_SERVER("live_error_action_edit_server"),

    /** 打開系統的網路設定，或只是提示看一下 Wi-Fi。 */
    CHECK_NETWORK("live_error_action_check_network"),

    /** 打開該平台的資格門檻說明（目錄的 requirementKey），平台沒有門檻時不會出現。 */
    SEE_REQUIREMENTS("live_error_action_see_requirements"),

    RETRY("live_error_action_retry"),
}

/**
 * 把 [PublishError] 翻成人話與動作（docs/28 §4.6）。純資料，畫面用 `getIdentifier` 或對照表取字。
 *
 * @param messageKey 說明文字的字串資源名
 * @param actions 依重要程度排序，第一個是主按鈕
 */
data class PublishErrorAdvice(
    val messageKey: String,
    val actions: List<AdviceAction>,
) {
    companion object {

        /**
         * @param platform 出錯的那個目的地所屬的平台；帶了才會在「被拒」時多一顆看資格門檻的按鈕
         *   （TikTok、B站這類帳號沒資格時，平台回的也只是 publish 被拒，分不出是金鑰錯還是沒資格）。
         */
        fun of(error: PublishError, platform: PlatformEntry? = null): PublishErrorAdvice {
            val hasRequirement = platform?.requirementKey != null
            return when (error) {
                PublishError.BAD_URL -> PublishErrorAdvice(messageKey(error), listOf(AdviceAction.EDIT_SERVER))
                PublishError.DNS -> PublishErrorAdvice(messageKey(error), listOf(AdviceAction.EDIT_SERVER, AdviceAction.CHECK_NETWORK))
                PublishError.CONNECT_TIMEOUT -> PublishErrorAdvice(messageKey(error), listOf(AdviceAction.CHECK_NETWORK, AdviceAction.RETRY))
                // 憑證錯多半是位址打錯（rtmps 連到不收 TLS 的埠）或手機時間不對
                PublishError.TLS -> PublishErrorAdvice(messageKey(error), listOf(AdviceAction.EDIT_SERVER, AdviceAction.RETRY))
                PublishError.HANDSHAKE -> PublishErrorAdvice(messageKey(error), listOf(AdviceAction.EDIT_SERVER, AdviceAction.RETRY))
                PublishError.REJECTED -> PublishErrorAdvice(
                    messageKey(error),
                    if (hasRequirement) {
                        listOf(AdviceAction.REPASTE_KEY, AdviceAction.SEE_REQUIREMENTS)
                    } else {
                        listOf(AdviceAction.REPASTE_KEY)
                    },
                )
                PublishError.NETWORK_LOST -> PublishErrorAdvice(messageKey(error), listOf(AdviceAction.CHECK_NETWORK, AdviceAction.RETRY))
                // 同一把金鑰在別處開播、平台端按了結束：重試就好，重試再被關多半是金鑰被別人用了
                PublishError.CLOSED_BY_SERVER -> PublishErrorAdvice(messageKey(error), listOf(AdviceAction.RETRY, AdviceAction.REPASTE_KEY))
                // 根本沒連線：存下來的金鑰不見了或解不開（換機還原、系統清掉 Keystore），只能重貼
                PublishError.MISSING_KEY -> PublishErrorAdvice(messageKey(error), listOf(AdviceAction.REPASTE_KEY))
                PublishError.UNKNOWN -> PublishErrorAdvice(messageKey(error), listOf(AdviceAction.RETRY))
            }
        }

        /** 每種錯誤的說明字串名：`live_error_` 加列舉名的小寫。新增列舉值就要在 strings 檔補一條。 */
        fun messageKey(error: PublishError): String = "live_error_" + error.name.lowercase()
    }
}
