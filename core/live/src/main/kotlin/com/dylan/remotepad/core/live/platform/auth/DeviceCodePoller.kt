package com.dylan.remotepad.core.live.platform.auth

/** 一次 token 輪詢的結果（RFC 8628 §3.5 的分類）。 */
internal sealed interface DevicePoll {
    data class Done(val tokens: OAuthTokens) : DevicePoll

    /** 使用者還沒按授權。 */
    data object Pending : DevicePoll

    /** 問太快了，間隔加 5 秒（RFC 8628 §3.5）。 */
    data object SlowDown : DevicePoll

    /** 裝置碼過期或已經用過。 */
    data object Expired : DevicePoll

    /** 使用者在授權頁按了拒絕。 */
    data object Denied : DevicePoll

    /** 網路斷了、5xx：繼續輪詢到過期為止。 */
    data object Transient : DevicePoll

    /** 其他錯誤（client id 不對之類），不會自己好。[reason] 是平台給的錯誤字串，不含使用者資料。 */
    data class Fatal(val reason: String) : DevicePoll
}

internal sealed interface DeviceOutcome {
    data class Authorized(val tokens: OAuthTokens) : DeviceOutcome
    data object Expired : DeviceOutcome
    data object Denied : DeviceOutcome
    data class Failed(val reason: String) : DeviceOutcome
}

/** token 端點的成功回應。 */
internal class OAuthTokens(
    val accessToken: String,
    val refreshToken: String?,
    val expiresInSec: Long,
    val scopes: List<String>,
) {
    override fun toString(): String = "OAuthTokens(***)"
}

/**
 * Device Code Flow 的輪詢（docs/28 §6.2）：照伺服器給的 `interval` 問，`slow_down` 加 5 秒，
 * 到 `expires_in` 就停。網路錯誤不算失敗（使用者這時多半正切到瀏覽器，app 在背景網路可能被限）。
 *
 * 時間與睡眠都可替換，單測不用真的等。協程取消（使用者關掉登入頁）會在 [sleep] 或 [poll] 裡丟
 * CancellationException 出去，這裡不吃掉它。
 */
internal class DeviceCodePoller(
    private val clock: () -> Long,
    private val sleep: suspend (Long) -> Unit,
) {

    suspend fun run(intervalSec: Int, expiresAtMs: Long, poll: suspend () -> DevicePoll): DeviceOutcome {
        var intervalMs = intervalSec.coerceIn(MIN_INTERVAL_SEC, MAX_INTERVAL_SEC) * 1000L
        while (true) {
            // 先等再問：伺服器剛發完碼，使用者不可能已經按完授權，馬上問只會吃一次 pending
            val now = clock()
            if (now >= expiresAtMs) return DeviceOutcome.Expired
            sleep(minOf(intervalMs, expiresAtMs - now))
            if (clock() >= expiresAtMs) return DeviceOutcome.Expired
            when (val result = poll()) {
                is DevicePoll.Done -> return DeviceOutcome.Authorized(result.tokens)
                DevicePoll.Pending, DevicePoll.Transient -> Unit
                DevicePoll.SlowDown -> intervalMs = (intervalMs + SLOW_DOWN_STEP_MS).coerceAtMost(MAX_INTERVAL_SEC * 1000L)
                DevicePoll.Expired -> return DeviceOutcome.Expired
                DevicePoll.Denied -> return DeviceOutcome.Denied
                is DevicePoll.Fatal -> return DeviceOutcome.Failed(result.reason)
            }
        }
    }

    companion object {
        const val MIN_INTERVAL_SEC = 1
        const val MAX_INTERVAL_SEC = 60
        const val SLOW_DOWN_STEP_MS = 5_000L
    }
}
