package com.dylan.remotepad.core.session

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * 免 PIN 註冊的失敗翻譯（16 §4）。
 *
 * 這兩張表決定「註冊失敗時我們對使用者說什麼」，而每一種情境在真機上都要湊環境才重現
 * （非主要主機的 PS4、關機的主機、對稱 NAT）。翻錯的代價很具體：把「這台主機不吃免 PIN
 * 註冊，改用 PIN」講成「再試一次」，使用者只會原地重試到放棄——03 §3.2 說那正是差評主因。
 */
class PsnRegistFailuresTest {

    // ---- QuitReason → PsnRegistFailure ----

    @Test
    fun `psn regist failed is the console rejecting us`() {
        // 洞打通了、主機也收到請求，是主機說不。重試沒有意義，只能改走 PIN 配對
        assertEquals(
            PsnRegistFailure.REGIST_REJECTED,
            PsnRegistFailures.fromQuitReason(QuitReason.PSN_REGIST_FAILED),
        )
    }

    @Test
    fun `a stopped session without a success event is not a success`() {
        // STOPPED 同時是「註冊成功後 lib 主動收工」的原因（session.c:481-486）。走到這張表
        // 代表 AutoRegistered 根本沒來過，那就不能把它當成功，也沒有線索可以細分
        assertEquals(
            PsnRegistFailure.UNKNOWN,
            PsnRegistFailures.fromQuitReason(QuitReason.STOPPED),
        )
    }

    @Test
    fun `a session that never started is unknown rather than a network verdict`() {
        // RemoteSession.start() 建不起來時補的那一則 Quit 用的是 NONE；那時連 CTRL 都還沒碰到
        assertEquals(
            PsnRegistFailure.UNKNOWN,
            PsnRegistFailures.fromQuitReason(QuitReason.NONE),
        )
    }

    @Test
    fun `ctrl failures mean the hole is not really open`() {
        // 免 PIN 註冊走的是打通的那條 RUDP；CTRL 這一段掛掉就是直連其實沒成立
        listOf(
            QuitReason.CTRL_UNKNOWN,
            QuitReason.CTRL_CONNECT_FAILED,
            QuitReason.CTRL_CONNECTION_REFUSED,
        ).forEach { reason ->
            assertEquals(
                PsnRegistFailure.PUNCH_FAILED,
                PsnRegistFailures.fromQuitReason(reason),
                "$reason 應該歸成打洞失敗",
            )
        }
    }

    @Test
    fun `a refused session request means the console did not take us`() {
        assertEquals(
            PsnRegistFailure.HOST_OFFLINE,
            PsnRegistFailures.fromQuitReason(QuitReason.SESSION_REQUEST_CONNECTION_REFUSED),
        )
    }

    @Test
    fun `every quit reason has a verdict`() {
        // when 沒有 else，漏一種就編不過；這條守的是「有沒有哪一種被隨手丟進 UNKNOWN
        // 卻其實講得出原因」——數量對不上時要回來看一次
        QuitReason.entries.forEach { reason ->
            PsnRegistFailures.fromQuitReason(reason)
        }
        assertEquals(15, QuitReason.entries.size)
    }

    // ---- RemoteFailure → PsnRegistFailure ----

    @Test
    fun `the three nat verdicts collapse into one on the regist path`() {
        // 串流那條路還能建議開埠猜測或跑醫生；註冊這條路使用者的下一步只有一個：改用 PIN
        listOf(
            RemoteFailure.NAT_SYMMETRIC,
            RemoteFailure.CGNAT,
            RemoteFailure.PUNCH_FAILED,
            RemoteFailure.HOST_NETWORK_STRICT,
            RemoteFailure.VPN_BLOCKING,
        ).forEach { failure ->
            assertEquals(
                PsnRegistFailure.PUNCH_FAILED,
                PsnRegistFailures.fromRemoteFailure(failure),
                "$failure 在註冊路徑上應該合成同一種",
            )
        }
    }

    @Test
    fun `account and login problems keep their own verdict`() {
        // 這三種的下一步各不相同（去加帳號／去重新登入／等一下再試），合併等於白講
        assertEquals(
            PsnRegistFailure.NEEDS_ACCOUNT,
            PsnRegistFailures.fromRemoteFailure(RemoteFailure.NEEDS_ACCOUNT),
        )
        assertEquals(
            PsnRegistFailure.NEEDS_RELOGIN,
            PsnRegistFailures.fromRemoteFailure(RemoteFailure.NEEDS_RELOGIN),
        )
        assertEquals(
            PsnRegistFailure.PSN_UNREACHABLE,
            PsnRegistFailures.fromRemoteFailure(RemoteFailure.PSN_UNREACHABLE),
        )
    }

    @Test
    fun `a psn relaying timeout is the psn side on the regist path`() {
        // 洞還沒開始打，改用 PIN 不是唯一的路；等一下再試才是
        assertEquals(
            PsnRegistFailure.PSN_UNREACHABLE,
            PsnRegistFailures.fromRemoteFailure(RemoteFailure.SIGNALING_TIMEOUT),
        )
    }

    @Test
    fun `the remote kill switch keeps its own verdict`() {
        // 功能被後台關掉時不該顯示成「網路打不通」，那會讓使用者去換 Wi-Fi 白忙
        assertEquals(
            PsnRegistFailure.DISABLED,
            PsnRegistFailures.fromRemoteFailure(RemoteFailure.DISABLED),
        )
    }

    @Test
    fun `host offline survives the translation`() {
        assertEquals(
            PsnRegistFailure.HOST_OFFLINE,
            PsnRegistFailures.fromRemoteFailure(RemoteFailure.HOST_OFFLINE),
        )
    }

    @Test
    fun `local-side failures cannot happen here and are not dressed up`() {
        // 註冊的對象來自 PSN 帳號清單，本來就沒有本地金鑰也還沒對應；這三種出現代表
        // 呼叫端傳錯東西，硬翻成某個網路說法只會讓人往錯的方向查
        listOf(
            RemoteFailure.NEEDS_MATCH,
            RemoteFailure.NEEDS_PAIRING,
            RemoteFailure.HOST_REMOTE_OFF,
            RemoteFailure.UNKNOWN,
        ).forEach { failure ->
            assertEquals(PsnRegistFailure.UNKNOWN, PsnRegistFailures.fromRemoteFailure(failure))
        }
    }

    @Test
    fun `cancellation is not a failure reason`() {
        // 取消要走 PsnRegistResult.Cancelled；翻進失敗表只是為了 when 的完整性，
        // 真的用到它就代表呼叫端把取消當失敗處理了
        assertEquals(
            PsnRegistFailure.UNKNOWN,
            PsnRegistFailures.fromRemoteFailure(RemoteFailure.CANCELLED),
        )
    }
}
