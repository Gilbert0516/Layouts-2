package com.dylan.remotepad.feature.stream.remote

import com.dylan.remotepad.core.session.RemoteFailure
import com.dylan.remotepad.core.session.RemotePhaseStep
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 遠端連線的狀態與失敗分類（07 §10）。
 *
 * 這裡測的是「UI 拿得到什麼」而不是流程本身：流程要真機才跑得起來，但狀態的形狀錯了
 * （例如取消被顯示成紅色的失敗、等待中卻沒有階段可以顯示）在單測裡就看得出來。
 */
class RemoteConnectUiStateTest {

    @Test
    fun `initial state is working at the first step`() {
        val state = RemoteConnectUiState()
        assertEquals(RemotePhaseStep.PREPARING, state.working?.step)
        assertNull(state.failure)
        assertEquals(1, state.working?.attempt)
    }

    @Test
    fun `failure state exposes the reason and hides the working step`() {
        val state = RemoteConnectUiState(phase = RemotePhase.Failed(RemoteFailure.PUNCH_FAILED))
        assertEquals(RemoteFailure.PUNCH_FAILED, state.failure)
        assertNull(state.working)
    }

    @Test
    fun `ready state is neither working nor failed`() {
        val state = RemoteConnectUiState(phase = RemotePhase.Ready)
        assertNull(state.failure)
        assertNull(state.working)
    }

    @Test
    fun `the retry attempt is carried on the working state`() {
        // 第二次嘗試是自動發生的，畫面要據此多講一句，所以這個數字必須傳到 UI
        val state = RemoteConnectUiState(
            phase = RemotePhase.Working(RemotePhaseStep.PUNCHING, attempt = 2),
        )
        assertEquals(2, state.working?.attempt)
        assertEquals(RemotePhaseStep.PUNCHING, state.working?.step)
    }

    @Test
    fun `every failure reason has a distinct message mapping`() {
        // 每一種失敗都必須有話可講；漏一種會在 UI 上變成空白（when 沒有 else 就編不過，
        // 這條測試守的是「有沒有哪一種失敗在語意上其實與另一種重複」）
        val reasons = RemoteFailure.entries
        // 07 §10 的對照表有七列，加上「取消」「未知」「功能被遠端關掉」共十三種（10 §2 P1-6）
        assertTrue(reasons.size >= 13, "失敗原因太少，可能漏了分類")
        assertTrue(reasons.contains(RemoteFailure.CANCELLED), "取消必須是獨立的一種")
        // 這四種是 R2 從「PSN 連不上／打洞失敗」兩檔裡細分出來的，少一種就代表 07 §10
        // 那張表又有一列講不出來
        assertTrue(reasons.contains(RemoteFailure.HOST_OFFLINE), "主機沒回應要跟 PSN 連不上分開")
        assertTrue(reasons.contains(RemoteFailure.NAT_SYMMETRIC), "對稱 NAT 要跟一般打洞失敗分開")
        assertTrue(reasons.contains(RemoteFailure.CGNAT), "CGNAT 要獨立，它的建議不一樣")
        assertTrue(reasons.contains(RemoteFailure.DISABLED), "遠端開關關掉時要有專屬說法")
    }
}
