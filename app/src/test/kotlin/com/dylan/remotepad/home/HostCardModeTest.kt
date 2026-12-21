package com.dylan.remotepad.home

import com.dylan.remotepad.core.data.prefs.AppMode
import com.dylan.remotepad.core.data.repo.StoredHostSummary
import com.dylan.remotepad.core.session.HostState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 主機卡三段切換的預設選擇與說明行（16 §6.3）。
 *
 * 預設選錯的代價是使用者多點一下，但選錯的方向很要緊：人在家卻停在遠端，按下去會先彈付費牆；
 * 人在外面卻停在串流，按下去會白找三秒。每條規則至少一個案例。
 */
class HostCardModeTest {

    private fun host(
        psnDeviceUid: ByteArray? = null,
        remotePlayEnabled: Boolean? = null,
        lastConnectedAt: Long? = null,
    ) = StoredHostSummary(
        hostId = "a",
        nickname = "Living room",
        target = 0,
        isPs5 = true,
        lastAddress = "192.168.1.20",
        systemVersion = "",
        accountId = null,
        psnDeviceUid = psnDeviceUid,
        remotePlayEnabled = remotePlayEnabled,
        pairedAt = 0L,
        lastConnectedAt = lastConnectedAt,
        lastRunningAppName = null,
    )

    private fun auto(
        remembered: HostCardMode? = null,
        live: HostState? = null,
        discovering: Boolean = false,
        host: StoredHostSummary = host(),
        remoteEnabled: Boolean = true,
        preferLocal: Boolean = true,
    ) = autoCardMode(remembered, live, discovering, host, remoteEnabled, preferLocal)

    // ---- 規則 1：手柄不自動換 ----

    @Test
    fun `上次用手柄就停在手柄，不管在不在區網`() {
        assertEquals(HostCardMode.CONTROLLER, auto(remembered = HostCardMode.CONTROLLER, live = HostState.READY))
        assertEquals(HostCardMode.CONTROLLER, auto(remembered = HostCardMode.CONTROLLER, host = host(lastConnectedAt = 1L)))
    }

    // ---- 規則 2：探到就串流 ----

    @Test
    fun `探到開機或待機選串流`() {
        assertEquals(HostCardMode.STREAM, auto(live = HostState.READY))
        assertEquals(HostCardMode.STREAM, auto(live = HostState.STANDBY))
    }

    @Test
    fun `上次選遠端、在家也探到，自動改路開著時換成串流`() {
        assertEquals(HostCardMode.STREAM, auto(remembered = HostCardMode.REMOTE, live = HostState.READY))
    }

    @Test
    fun `上次選遠端又關了自動改路，探到也留在遠端`() {
        assertEquals(
            HostCardMode.REMOTE,
            auto(remembered = HostCardMode.REMOTE, live = HostState.READY, preferLocal = false),
        )
    }

    // ---- 規則 3：探索還在跑 ----

    @Test
    fun `探索中先照上次，沒紀錄就串流`() {
        assertEquals(HostCardMode.REMOTE, auto(remembered = HostCardMode.REMOTE, discovering = true))
        assertEquals(HostCardMode.STREAM, auto(discovering = true, host = host(lastConnectedAt = 1L)))
    }

    // ---- 規則 4：沒探到 ----

    @Test
    fun `沒探到、連過或對好 PSN 就選遠端`() {
        assertEquals(HostCardMode.REMOTE, auto(host = host(lastConnectedAt = 1L)))
        assertEquals(HostCardMode.REMOTE, auto(host = host(psnDeviceUid = ByteArray(32))))
        assertEquals(HostCardMode.REMOTE, auto(remembered = HostCardMode.STREAM, host = host(lastConnectedAt = 1L)))
    }

    @Test
    fun `沒探到但遠端被後台關掉，照上次或串流`() {
        assertEquals(HostCardMode.STREAM, auto(host = host(lastConnectedAt = 1L), remoteEnabled = false))
    }

    @Test
    fun `沒探到又從沒連過也沒對應，留在串流`() {
        assertEquals(HostCardMode.STREAM, auto())
    }

    @Test
    fun `狀態不明視同沒探到`() {
        // ViewModel 會把 UNKNOWN 轉成 null 再傳進來；這裡直接驗 null 路徑
        assertEquals(HostCardMode.REMOTE, auto(live = null, host = host(lastConnectedAt = 1L)))
    }

    // ---- 舊紀錄繼承 ----

    @Test
    fun `舊的全域紀錄只把手柄繼承給同一台主機`() {
        assertEquals(HostCardMode.CONTROLLER, legacyCardMode("a", "a", AppMode.CONTROLLER))
        assertNull(legacyCardMode("b", "a", AppMode.CONTROLLER))
        assertNull(legacyCardMode("a", "a", AppMode.STREAM))
        assertNull(legacyCardMode("a", null, AppMode.CONTROLLER))
    }

    // ---- 說明行 ----

    private fun hint(
        mode: HostCardMode,
        live: HostState? = null,
        discovering: Boolean = false,
        host: StoredHostSummary = host(psnDeviceUid = ByteArray(32), remotePlayEnabled = true),
        remoteEnabled: Boolean = true,
        preferLocal: Boolean = true,
        fellBack: Boolean = false,
    ) = cardHint(mode, live, discovering, host, remoteEnabled, preferLocal, fellBack)

    @Test
    fun `串流的說明行跟著探索結果`() {
        assertEquals(CardHint.STREAM_READY, hint(HostCardMode.STREAM, live = HostState.READY))
        assertEquals(CardHint.STANDBY_WAKE, hint(HostCardMode.STREAM, live = HostState.STANDBY))
        assertNull(hint(HostCardMode.STREAM, discovering = true))
        assertEquals(CardHint.STREAM_AWAY, hint(HostCardMode.STREAM))
    }

    @Test
    fun `手柄的說明行跟著探索結果`() {
        assertEquals(CardHint.PAD_READY, hint(HostCardMode.CONTROLLER, live = HostState.READY))
        assertEquals(CardHint.STANDBY_WAKE, hint(HostCardMode.CONTROLLER, live = HostState.STANDBY))
        assertNull(hint(HostCardMode.CONTROLLER, discovering = true))
        assertEquals(CardHint.PAD_AWAY, hint(HostCardMode.CONTROLLER))
    }

    @Test
    fun `遠端被後台關掉最優先`() {
        assertEquals(
            CardHint.REMOTE_DISABLED,
            hint(HostCardMode.REMOTE, live = HostState.READY, remoteEnabled = false, fellBack = true),
        )
    }

    @Test
    fun `在區網且會自動改路時先講會走區網`() {
        assertEquals(
            CardHint.REMOTE_LOCAL_AUTO,
            hint(HostCardMode.REMOTE, live = HostState.READY, host = host()),
        )
    }

    @Test
    fun `串流找不到切過來時講清楚為什麼選了遠端`() {
        assertEquals(CardHint.REMOTE_FALLBACK, hint(HostCardMode.REMOTE, fellBack = true, host = host()))
    }

    @Test
    fun `遠端前置條件依序：對應、主機端開關、區網提示、一般`() {
        assertEquals(CardHint.REMOTE_NEEDS_MATCH, hint(HostCardMode.REMOTE, host = host()))
        assertEquals(
            CardHint.REMOTE_HOST_OFF,
            hint(HostCardMode.REMOTE, host = host(psnDeviceUid = ByteArray(32), remotePlayEnabled = false)),
        )
        assertEquals(
            CardHint.REMOTE_LOCAL_HINT,
            hint(HostCardMode.REMOTE, live = HostState.READY, preferLocal = false),
        )
        assertEquals(CardHint.REMOTE_READY, hint(HostCardMode.REMOTE))
    }
}
