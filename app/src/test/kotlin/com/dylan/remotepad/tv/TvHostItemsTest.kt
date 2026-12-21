package com.dylan.remotepad.tv

import com.dylan.remotepad.core.data.repo.StoredHostSummary
import com.dylan.remotepad.core.session.DiscoveredHost
import com.dylan.remotepad.core.session.HostState
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.Test

class TvHostItemsTest {

    @Test
    fun `就緒的主機帶出正在執行的遊戲名`() {
        val items = tvHostItems(listOf(host("a")), listOf(found("a", HostState.READY, app = "Game")), scanning = false)
        assertEquals(TvHostStatus.READY, items.single().status)
        assertEquals("Game", items.single().runningAppName)
    }

    @Test
    fun `待機的主機不顯示舊的遊戲名`() {
        val items = tvHostItems(listOf(host("a")), listOf(found("a", HostState.STANDBY, app = "Game")), scanning = false)
        assertEquals(TvHostStatus.STANDBY, items.single().status)
        assertNull(items.single().runningAppName)
    }

    @Test
    fun `沒探索到時搜尋中與離線依寬限期區分`() {
        assertEquals(TvHostStatus.SEARCHING, tvHostItems(listOf(host("a")), emptyList(), scanning = true).single().status)
        assertEquals(TvHostStatus.OFFLINE, tvHostItems(listOf(host("a")), emptyList(), scanning = false).single().status)
    }

    @Test
    fun `探索回應沒有 host id 時以最後位址對應`() {
        val stored = host("a", address = "192.168.1.9")
        val reply = found(null, HostState.READY, address = "192.168.1.9")
        assertEquals(TvHostStatus.READY, tvHostItems(listOf(stored), listOf(reply), scanning = false).single().status)
    }

    private fun host(id: String, address: String? = null) = StoredHostSummary(
        hostId = id,
        nickname = "Console $id",
        target = 0,
        isPs5 = true,
        lastAddress = address,
        systemVersion = "",
        accountId = null,
        psnDeviceUid = null,
        remotePlayEnabled = null,
        pairedAt = 0L,
        lastConnectedAt = null,
        lastRunningAppName = null,
    )

    private fun found(id: String?, state: HostState, app: String? = null, address: String = "10.0.0.2") = DiscoveredHost(
        state = state,
        address = address,
        name = "Console",
        hostId = id,
        hostType = null,
        systemVersion = "",
        isPs5 = true,
        runningAppTitleId = null,
        runningAppName = app,
        requestPort = 0,
    )
}
