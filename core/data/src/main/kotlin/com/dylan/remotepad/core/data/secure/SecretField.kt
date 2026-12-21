package com.dylan.remotepad.core.data.secure

/**
 * AAD 用的欄位識別。
 *
 * 每個欄位的密文綁定自己的名字，把 A 欄位的密文複製到 B 欄位後解不開，
 * 避免有人直接改資料庫互換密文。
 */
object SecretField {
    const val HOST_REGIST_KEY: String = "host.regist_key"
    const val HOST_RP_KEY: String = "host.rp_key"
    const val ACCOUNT_TOKEN: String = "account.oauth_token"

    /**
     * refresh token 單獨一組 AAD：它比 access token 長壽得多（數十天量級），
     * 兩者的密文若被互換，症狀是「拿 refresh token 當 access token 用」這種查不出來的失敗。
     */
    const val ACCOUNT_REFRESH_TOKEN: String = "account.oauth_refresh_token"

    /** AI 副駕駛的使用者自填 API key（docs/23/06 §3.6），一家一組 AAD，貼錯家的密文互換也解不開。 */
    const val COPILOT_KEY_ANTHROPIC: String = "copilot.key.anthropic"
    const val COPILOT_KEY_GOOGLE: String = "copilot.key.google"
    const val COPILOT_KEY_DEEPSEEK: String = "copilot.key.deepseek"
    const val COPILOT_KEY_OPENAI: String = "copilot.key.openai"
}
