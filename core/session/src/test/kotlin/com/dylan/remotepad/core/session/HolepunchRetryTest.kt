package com.dylan.remotepad.core.session

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 「第一次打不通要不要開埠猜測再試一次」（07 §16 決策 4）。
 *
 * 兩個方向的錯都很貴：不該重試卻重試，使用者白等 30 秒才看到同一個失敗；該重試卻不重試，
 * 就少掉唯一一次能救回隨機埠分配網路的機會（07 §3.6）。真機要湊出這種 NAT 得換路由器或
 * 拿另一支手機開熱點，所以規則本身鎖在 JVM。
 */
class HolepunchRetryTest {

    @Test
    fun `a punch timeout without port guessing is worth one more try`() {
        assertTrue(
            HolepunchRetry.shouldRetryWithPortGuessing(
                portGuessingUsed = false,
                failure = RemoteFailure.PUNCH_FAILED,
            ),
        )
    }

    @Test
    fun `random port allocation is exactly what port guessing is for`() {
        // R2 把「隨機埠分配」從 PUNCH_FAILED 細分出去之後，這一種反而是最該重試的
        assertTrue(
            HolepunchRetry.shouldRetryWithPortGuessing(
                portGuessingUsed = false,
                failure = RemoteFailure.NAT_SYMMETRIC,
            ),
        )
    }

    @Test
    fun `retrying with the same setting only wastes thirty seconds`() {
        // 第一次就開著埠猜測還打不通，第二次會得到一模一樣的結果
        listOf(RemoteFailure.PUNCH_FAILED, RemoteFailure.NAT_SYMMETRIC).forEach { failure ->
            assertFalse(
                HolepunchRetry.shouldRetryWithPortGuessing(portGuessingUsed = true, failure = failure),
                "$failure 在已經開過埠猜測時不該再試",
            )
        }
    }

    @Test
    fun `nothing outside the punch step is retryable`() {
        // token 被拒、主機關機、CGNAT、功能被關掉⋯換成開埠猜測都不會變。
        // CGNAT 特別要擋：它的外部埠可能是規律的，但那一層 NAT 根本不在使用者手上
        val notRetryable = RemoteFailure.entries - RemoteFailure.PUNCH_FAILED - RemoteFailure.NAT_SYMMETRIC
        notRetryable.forEach { failure ->
            assertFalse(
                HolepunchRetry.shouldRetryWithPortGuessing(portGuessingUsed = false, failure = failure),
                "$failure 不該觸發自動重試",
            )
        }
    }

    @Test
    fun `cancellation never triggers a second attempt`() {
        // 使用者按了取消還自動再打一次，是最糟的那一種：畫面已經在收尾了
        assertFalse(
            HolepunchRetry.shouldRetryWithPortGuessing(
                portGuessingUsed = false,
                failure = RemoteFailure.CANCELLED,
            ),
        )
    }
}
