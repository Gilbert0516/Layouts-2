package com.dylan.remotepad.core.live.engine

import com.dylan.remotepad.core.live.api.PublishError

/**
 * 推流斷線重連的規則（docs/28 §5.3「斷線重連」）。純函式。
 *
 * 退避 1、2、4、8、15 秒，之後每 15 秒一次，從這一輪第一次失敗起算約 2 分鐘放棄。
 * 2 分鐘是平台那一側的經驗值：Twitch／YouTube 斷流超過一兩分鐘就把直播判定結束，
 * 再連上去也是新的一場，不如讓使用者知道。
 */
internal object ReconnectPolicy {

    private val BACKOFF_MS = longArrayOf(1_000, 2_000, 4_000, 8_000, 15_000)

    const val GIVE_UP_AFTER_MS = 120_000L

    /** 這一場推成功過的那一路，重連時 REJECTED 最多連續重試幾次。 */
    const val MAX_REJECTED_RETRIES = 3

    /**
     * 哪些錯誤值得重試。REJECTED／BAD_URL／HANDSHAKE／TLS 是設定問題（金鑰、位址、憑證），
     * 重試只會一直被拒，還可能讓平台把這把金鑰暫時封鎖，所以直接停在 FAILED 讓畫面講原因。
     *
     * 例外是 REJECTED 而且這一路這一場**推成功過**（[publishedBefore]）：金鑰顯然是對的，被拒多半是平台還沒
     * 判定上一條連線結束（斷線後短時間內用同一把金鑰重新 publish，有些平台會拒）。這種照可重試的錯誤走退避，
     * 但連續被拒 [MAX_REJECTED_RETRIES] 次就停，免得真的被撤銷的金鑰一直敲門。
     *
     * @param rejectedRetries 這一路已經因為 REJECTED 連續重試了幾次（成功推上去或遇到別的錯誤就歸零）
     */
    fun retryable(error: PublishError?, publishedBefore: Boolean = false, rejectedRetries: Int = 0): Boolean = when (error) {
        PublishError.NETWORK_LOST,
        PublishError.CONNECT_TIMEOUT,
        PublishError.DNS,
        PublishError.CLOSED_BY_SERVER,
        PublishError.UNKNOWN,
        null,
        -> true
        PublishError.REJECTED -> publishedBefore && rejectedRetries < MAX_REJECTED_RETRIES
        PublishError.BAD_URL,
        PublishError.HANDSHAKE,
        PublishError.TLS,
        // 沒有金鑰：重試也變不出來，要使用者重貼
        PublishError.MISSING_KEY,
        -> false
    }

    /** 第 [attempt] 次重連（從 0 起算）之前要等多久。 */
    fun delayMs(attempt: Int): Long = BACKOFF_MS[attempt.coerceIn(0, BACKOFF_MS.lastIndex)]

    /**
     * 要不要再排一次重連。
     *
     * @param streakStartMs 這一輪第一次失敗的時間
     * @return 下一次要等的毫秒數；超過放棄時限回 null
     */
    fun next(attempt: Int, streakStartMs: Long, nowMs: Long): Long? {
        val delay = delayMs(attempt)
        return if (nowMs + delay - streakStartMs > GIVE_UP_AFTER_MS) null else delay
    }
}
