package com.dylan.remotepad.core.session

/**
 * 主機回「Remote Play 使用中」（`RP_IN_USE`）時的寬限重試。純 Kotlin，可單測。
 *
 * 最常見的來源不是別人在用，而是**自己上一場剛關**：從串流切到控制器（或反過來）、
 * 串流中換畫質重連時，舊會話已經送出 DISCONNECT，但主機要幾秒才會放出名額。
 * 這段時間連過去一律被回忙碌，以前直接跳「主機忙碌中」，只能回首頁重進（實機回饋）。
 *
 * 規則：從第一次被回忙碌起算，[windowMs] 內每隔 [retryIntervalMs] 安靜重試；
 * 超過期限才交回呼叫端照原本的結束流程。真的有別人在玩時，使用者只是多等這一段。
 * 連上之後呼叫 [reset]，下一次忙碌重新計時。
 */
class HostBusyRetry(
    private val retryIntervalMs: Long = DEFAULT_RETRY_INTERVAL_MS,
    private val windowMs: Long = DEFAULT_WINDOW_MS,
) {
    private var firstBusyAt = 0L

    /**
     * @param now 單調時鐘（`SystemClock.uptimeMillis()`）。
     * @return 要等多少毫秒再重連；null 代表不歸這裡管（不是忙碌，或寬限已用完）。
     */
    fun decide(reason: QuitReason, now: Long): Long? {
        if (reason != QuitReason.SESSION_REQUEST_RP_IN_USE) return null
        if (firstBusyAt == 0L) firstBusyAt = now
        if (now - firstBusyAt + retryIntervalMs > windowMs) return null
        return retryIntervalMs
    }

    /** 連上了，或這一頁要重新開始計時。 */
    fun reset() {
        firstBusyAt = 0L
    }

    companion object {
        const val DEFAULT_RETRY_INTERVAL_MS: Long = 2_000L
        const val DEFAULT_WINDOW_MS: Long = 20_000L
    }
}
