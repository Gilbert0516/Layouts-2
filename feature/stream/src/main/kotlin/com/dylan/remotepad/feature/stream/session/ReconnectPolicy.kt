package com.dylan.remotepad.feature.stream.session

import com.dylan.remotepad.core.session.QuitReason

/**
 * 串流斷線後的自動重連策略（01 §4.3、§5.5，02 §7）。
 *
 * 純 Kotlin，不碰 Android 也不碰原生層（不使用 [QuitReason.isError]），可以直接單測。
 *
 * 規則：只有清單裡的原因才重試，最多 [maxAttempts] 次，指數退避 2s → 4s → 8s，
 * 且「從第一次斷線起算」的總時間不超過 [maxTotalMs]（30 秒）。
 * 主機被佔用、主機關機、使用者主動結束與版本不符一律不重試。
 */
class ReconnectPolicy(
    val maxAttempts: Int = DEFAULT_MAX_ATTEMPTS,
    private val baseDelayMs: Long = DEFAULT_BASE_DELAY_MS,
    private val maxTotalMs: Long = DEFAULT_MAX_TOTAL_MS,
) {

    sealed interface Decision {
        /** 等 [delayMs] 後重連；[attempt] 是這次重連的序號（1 起算）。 */
        data class Retry(val delayMs: Long, val attempt: Int) : Decision

        /** 原因可重試，但次數或總時間已經用完。 */
        data object GiveUp : Decision

        /** 這個原因本來就不重試（重連也沒用）。 */
        data object NoRetry : Decision
    }

    /**
     * @param reason 這次結束的原因。
     * @param attempts 已經重試過的次數（第一次斷線時為 0）。
     * @param elapsedMs 從第一次斷線到現在經過的毫秒數。
     */
    fun decide(reason: QuitReason, attempts: Int, elapsedMs: Long = 0L): Decision {
        if (reason !in RetryableReasons) return Decision.NoRetry
        if (attempts >= maxAttempts) return Decision.GiveUp
        val delay = delayFor(attempts)
        if (elapsedMs + delay > maxTotalMs) return Decision.GiveUp
        return Decision.Retry(delay, attempts + 1)
    }

    /** 第 [attempts] 次（0 起算）之後要等的毫秒數：2s、4s、8s…… */
    fun delayFor(attempts: Int): Long {
        val step = attempts.coerceIn(0, MAX_BACKOFF_SHIFT)
        return baseDelayMs shl step
    }

    companion object {
        const val DEFAULT_MAX_ATTEMPTS: Int = 3
        const val DEFAULT_BASE_DELAY_MS: Long = 2_000L
        const val DEFAULT_MAX_TOTAL_MS: Long = 30_000L

        /** 退避最多左移這麼多位，避免次數被外部亂帶時溢位。 */
        private const val MAX_BACKOFF_SHIFT: Int = 10

        /**
         * 可重試的結束原因（02 §7）。
         * `SESSION_REQUEST_RP_IN_USE`、`STREAM_CONNECTION_REMOTE_SHUTDOWN`、`STOPPED`
         * 與 `SESSION_REQUEST_RP_VERSION_MISMATCH` 刻意不在其中。
         */
        val RetryableReasons: Set<QuitReason> = setOf(
            QuitReason.CTRL_UNKNOWN,
            QuitReason.CTRL_CONNECT_FAILED,
            QuitReason.CTRL_CONNECTION_REFUSED,
            QuitReason.SESSION_REQUEST_CONNECTION_REFUSED,
            QuitReason.STREAM_CONNECTION_UNKNOWN,
            QuitReason.STREAM_CONNECTION_REMOTE_DISCONNECTED,
        )
    }
}
