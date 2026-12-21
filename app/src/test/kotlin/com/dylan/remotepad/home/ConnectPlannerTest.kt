package com.dylan.remotepad.home

import com.dylan.remotepad.core.data.repo.StoredAccountSummary
import com.dylan.remotepad.core.data.repo.StoredHostSummary
import com.dylan.remotepad.core.net.local.NetworkTransport
import com.dylan.remotepad.core.session.DiscoveredHost
import com.dylan.remotepad.core.session.HostState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 連線決策器（16 §6.1）與主機卡遠端入口（16 §6.3）。
 *
 * 六條規則各至少一個案例，另加兩個邊界：規則之間的**順序**才是這份決策器的重點，
 * 而順序錯了在真機上只會表現成「按了 Play 卻被送去登入」這種很難歸因的症狀。
 */
class ConnectPlannerTest {

    private fun stored(
        id: String = "a",
        nickname: String = "Living room",
        address: String? = "192.168.1.20",
        accountId: String? = "acc",
        psnDeviceUid: ByteArray? = ByteArray(32),
        remotePlayEnabled: Boolean? = true,
        lastConnectedAt: Long? = null,
    ) = StoredHostSummary(
        hostId = id,
        nickname = nickname,
        target = 0,
        isPs5 = true,
        lastAddress = address,
        systemVersion = "",
        accountId = accountId,
        psnDeviceUid = psnDeviceUid,
        remotePlayEnabled = remotePlayEnabled,
        pairedAt = 0L,
        lastConnectedAt = lastConnectedAt,
        lastRunningAppName = null,
    )

    private fun found(id: String?, state: HostState, address: String = "192.168.1.20", name: String = "Console") =
        DiscoveredHost(
            state = state,
            address = address,
            name = name,
            hostId = id,
            hostType = null,
            systemVersion = "",
            isPs5 = true,
            runningAppTitleId = null,
            runningAppName = null,
            requestPort = 997,
        )

    private fun account(hasToken: Boolean = true, tokenHasDuid: Boolean = true) = StoredAccountSummary(
        accountId = "acc",
        onlineId = "player",
        hasToken = hasToken,
        tokenExpiresAt = null,
        tokenHasDuid = tokenHasDuid,
        createdAt = 0L,
    )

    // ---- 規則 1：探到就走本地 ----

    @Test
    fun `規則1 探到就緒走本地不喚醒`() {
        assertEquals(
            ConnectPlan.Local("a", wakeFirst = false),
            planConnect(stored(), found("a", HostState.READY), account(), true, NetworkTransport.WIFI),
        )
    }

    @Test
    fun `規則1 探到待機走本地並先喚醒`() {
        assertEquals(
            ConnectPlan.Local("a", wakeFirst = true),
            planConnect(stored(), found("a", HostState.STANDBY), account(), true, NetworkTransport.WIFI),
        )
    }

    // ---- 規則 2：沒網路 ----

    @Test
    fun `規則2 沒探到又沒網路送醫生並說沒網路`() {
        assertEquals(
            ConnectPlan.Doctor("a", DoctorReason.NO_NETWORK),
            planConnect(stored(), null, account(), true, NetworkTransport.NONE),
        )
    }

    // ---- 規則 3：走遠端 ----

    @Test
    fun `規則3 沒探到但帳號與主機都備齊走遠端`() {
        assertEquals(
            ConnectPlan.Remote("a"),
            planConnect(stored(), null, account(), true, NetworkTransport.CELLULAR),
        )
    }

    // ---- 規則 4：缺帳號 ----

    @Test
    fun `規則4 沒有帳號要先去登入`() {
        assertEquals(
            ConnectPlan.NeedsAccount("a"),
            planConnect(stored(), null, null, true, NetworkTransport.CELLULAR),
        )
    }

    @Test
    fun `規則4 token 沒帶 duid 的帳號等於沒帳號`() {
        assertEquals(
            ConnectPlan.NeedsAccount("a"),
            planConnect(stored(), null, account(tokenHasDuid = false), true, NetworkTransport.CELLULAR),
        )
    }

    // ---- 規則 5：缺主機對應 ----

    @Test
    fun `規則5 帳號有了但主機沒對應要先去對應`() {
        assertEquals(
            ConnectPlan.NeedsPsnBinding("a"),
            planConnect(stored(psnDeviceUid = null), null, account(), true, NetworkTransport.CELLULAR),
        )
    }

    // ---- 規則 6：其餘送醫生 ----

    @Test
    fun `規則6 主機端關了遠端遊玩時送醫生`() {
        assertEquals(
            ConnectPlan.Doctor("a", DoctorReason.NOT_FOUND),
            planConnect(stored(remotePlayEnabled = false), null, account(), true, NetworkTransport.WIFI),
        )
    }

    // ---- 邊界 ----

    @Test
    fun `邊界 探到就緒但未登入仍然走本地`() {
        // 人就在主機旁邊，遠端那一整套前置條件在這一刻不相干；規則 1 必須排在規則 4 前面
        assertEquals(
            ConnectPlan.Local("a", wakeFirst = false),
            planConnect(
                stored(accountId = null, psnDeviceUid = null),
                found("a", HostState.READY),
                null,
                remoteEnabled = true,
                network = NetworkTransport.WIFI,
            ),
        )
    }

    @Test
    fun `邊界 沒探到且遠端被關掉時走醫生而不是遠端`() {
        assertEquals(
            ConnectPlan.Doctor("a", DoctorReason.NOT_FOUND),
            planConnect(stored(), null, account(), remoteEnabled = false, network = NetworkTransport.WIFI),
        )
    }

    @Test
    fun `狀態不明視同沒探到`() {
        assertEquals(
            ConnectPlan.Remote("a"),
            planConnect(stored(), found("a", HostState.UNKNOWN), account(), true, NetworkTransport.WIFI),
        )
    }

    @Test
    fun `埋點參數涵蓋每一種落點`() {
        assertEquals("local", ConnectPlan.Local("a", wakeFirst = false).analyticsKey)
        assertEquals("local_wake", ConnectPlan.Local("a", wakeFirst = true).analyticsKey)
        assertEquals("remote", ConnectPlan.Remote("a").analyticsKey)
        assertEquals("needs_account", ConnectPlan.NeedsAccount("a").analyticsKey)
        assertEquals("needs_binding", ConnectPlan.NeedsPsnBinding("a").analyticsKey)
        assertEquals("doctor_no_network", ConnectPlan.Doctor("a", DoctorReason.NO_NETWORK).analyticsKey)
        assertEquals("doctor_not_found", ConnectPlan.Doctor("a", DoctorReason.NOT_FOUND).analyticsKey)
    }

    // ---- 探索結果比對 ----

    @Test
    fun `探索回應沒帶 host id 時退回比對位址`() {
        assertEquals(
            "10.0.0.5",
            discoveredMatch(stored(address = "10.0.0.5"), listOf(found(null, HostState.READY, address = "10.0.0.5")))?.address,
        )
    }

    @Test
    fun `帶了別的 host id 的回應不會因位址相同被誤認`() {
        assertNull(
            discoveredMatch(stored(address = "10.0.0.5"), listOf(found("other", HostState.READY, address = "10.0.0.5"))),
        )
    }

    // ---- 主機卡選遠端：在區網時自動改走本地 ----

    @Test
    fun `remote entry on local network goes local when preferred`() {
        assertEquals(
            ConnectPlan.Local("a", wakeFirst = false),
            planRemoteEntry("a", found("a", HostState.READY), preferLocal = true),
        )
    }

    @Test
    fun `remote entry wakes a standby console before streaming locally`() {
        assertEquals(
            ConnectPlan.Local("a", wakeFirst = true),
            planRemoteEntry("a", found("a", HostState.STANDBY), preferLocal = true),
        )
    }

    @Test
    fun `remote entry stays remote when auto switch is off even on local network`() {
        assertEquals(
            ConnectPlan.Remote("a"),
            planRemoteEntry("a", found("a", HostState.READY), preferLocal = false),
        )
    }

    @Test
    fun `remote entry stays remote when console is not found or state is unknown`() {
        assertEquals(ConnectPlan.Remote("a"), planRemoteEntry("a", null, preferLocal = true))
        assertEquals(
            ConnectPlan.Remote("a"),
            planRemoteEntry("a", found("a", HostState.UNKNOWN), preferLocal = true),
        )
    }

    // ---- 探索：廣播之外對已知位址單播（19 A4） ----

    @Test
    fun `unicast targets are the known addresses of paired consoles`() {
        val hosts = listOf(
            stored(id = "a", address = "10.8.0.20"),
            stored(id = "b", address = " 192.168.1.30 "),
        )
        assertEquals(listOf("10.8.0.20", "192.168.1.30"), unicastProbeAddresses(hosts))
    }

    @Test
    fun `unicast targets skip missing, blank, duplicate and broadcast addresses`() {
        val hosts = listOf(
            stored(id = "a", address = null),
            stored(id = "b", address = "  "),
            stored(id = "c", address = "192.168.1.20"),
            stored(id = "d", address = "192.168.1.20"),
            stored(id = "e", address = "255.255.255.255"),
        )
        assertEquals(listOf("192.168.1.20"), unicastProbeAddresses(hosts))
        assertEquals(emptyList<String>(), unicastProbeAddresses(emptyList()))
    }

    @Test
    fun `unicast result is added when broadcast did not see the console`() {
        // VPN 開著：廣播什麼都沒收到，單播直接問到主機
        val viaVpn = found("a", HostState.READY, address = "10.8.0.20")
        val merged = mergeDiscovered(broadcast = emptyList(), unicast = listOf(viaVpn))
        assertEquals(listOf(viaVpn), merged)
        assertEquals(viaVpn, discoveredMatch(stored(id = "a", address = "10.8.0.20"), merged))
    }

    @Test
    fun `broadcast entry wins when both paths see the same console`() {
        val broadcast = listOf(found("a", HostState.READY), found("b", HostState.STANDBY, address = "192.168.1.31"))
        val unicast = listOf(found("a", HostState.STANDBY))
        assertEquals(broadcast, mergeDiscovered(broadcast, unicast))
    }

    @Test
    fun `unicast never drops what broadcast already found`() {
        // 單播只補不蓋：以前整批覆寫 discovered，單播那條流的結果會把廣播清單洗掉
        val broadcast = listOf(found("b", HostState.READY, address = "192.168.1.31"))
        val unicast = listOf(found("a", HostState.STANDBY, address = "10.8.0.20"))
        val merged = mergeDiscovered(broadcast, unicast)
        assertEquals(2, merged.size)
        assertEquals(broadcast.first(), merged.first())
    }

    @Test
    fun `unicast reply from a different console does not match the paired one`() {
        // 那個 IP 現在是另一台主機：host id 不符就不算這台
        val other = found("other", HostState.READY, address = "10.8.0.20")
        val merged = mergeDiscovered(emptyList(), listOf(other))
        assertNull(discoveredMatch(stored(id = "a", address = "10.8.0.20"), merged))
    }

    @Test
    fun `replies without host id are deduplicated by address`() {
        val broadcast = listOf(found(null, HostState.READY, address = "192.168.1.20"))
        val unicast = listOf(
            found(null, HostState.READY, address = "192.168.1.20"),
            found(null, HostState.READY, address = "10.8.0.20"),
        )
        assertEquals(
            listOf("192.168.1.20", "10.8.0.20"),
            mergeDiscovered(broadcast, unicast).map { it.address },
        )
    }
}
