package com.dylan.remotepad.core.session

/**
 * 主機待機時的自動喚醒與重連策略（01 §5.2）。純 Kotlin，可單測。
 *
 * 第一次連線失敗且原因像「主機沒醒」時送喚醒封包，之後每隔 [retryIntervalMs] 重試，
 * 總時間超過 [maxTotalMs] 就放棄；其他原因一律不重試。
 *
 * 原本放在 feature-controller；TV 串流頁（docs/11 批次 9）也要同一套喚醒節奏，
 * 而 feature-stream 看不到 feature-controller，所以搬到兩邊都依賴的 core-session。
 */
class WakeRetryPolicy(
    private val retryIntervalMs: Long = 3_000L,
    private val maxTotalMs: Long = 30_000L,
) {
    sealed interface Decision {
        /** 送喚醒封包，等 [delayMs] 後重試。 */
        data class WakeAndRetry(val delayMs: Long) : Decision

        /** 直接等 [delayMs] 後重試。 */
        data class Retry(val delayMs: Long) : Decision

        data object GiveUp : Decision
    }

    fun decide(reason: QuitReason, attempt: Int, elapsedMs: Long): Decision {
        if (!reason.isWakeable) return Decision.GiveUp
        if (elapsedMs + retryIntervalMs > maxTotalMs) return Decision.GiveUp
        return if (attempt == 0) Decision.WakeAndRetry(retryIntervalMs) else Decision.Retry(retryIntervalMs)
    }

    private val QuitReason.isWakeable: Boolean
        get() = this == QuitReason.CTRL_CONNECT_FAILED ||
            this == QuitReason.CTRL_CONNECTION_REFUSED ||
            this == QuitReason.SESSION_REQUEST_CONNECTION_REFUSED ||
            this == QuitReason.SESSION_REQUEST_UNKNOWN
}
