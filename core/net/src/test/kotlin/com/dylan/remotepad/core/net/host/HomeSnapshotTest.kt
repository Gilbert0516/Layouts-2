package com.dylan.remotepad.core.net.host

import com.dylan.remotepad.core.net.stun.NatProfile
import com.dylan.remotepad.core.net.stun.PortAllocation
import com.dylan.remotepad.core.net.upnp.UpnpProbe
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * [HostNetworkProfiler.snapshotOf] 的單測：醫生與背景量測共用這一份組法，
 * 欄位判錯會讓醫生叫人去開一個早就開著的 UPnP，或把 VPN 擋掉的 SSDP 記成「路由器沒開」。
 */
class HomeSnapshotTest {

    private val at = 1_800_000_000_000L

    private fun upnp(status: Int, wan: String? = null) = UpnpProbe(
        available = status == 1,
        igdStatus = status,
        lanAddress = "192.168.1.1",
        wanAddress = wan,
        behindAnotherNat = status == 2,
    )

    private val stun = NatProfile(
        publicIpv4 = "203.0.113.10",
        cgnat = false,
        symmetric = false,
        allocation = PortAllocation.SEQUENTIAL,
        respondedServers = 3,
    )

    @Test
    fun `connected igd is upnp on with its wan address`() {
        val snapshot = HostNetworkProfiler.snapshotOf(at, upnp(1, wan = "203.0.113.10"), stun)!!
        assertEquals(true, snapshot.upnpAvailable)
        assertEquals("203.0.113.10", snapshot.upnpExternalIp)
        assertEquals(false, snapshot.upnpBehindAnotherNat)
        assertEquals(false, snapshot.randomAllocation)
    }

    /** igd_status == 2：路由器有開 UPnP，只是上面還有一層 NAT。 */
    @Test
    fun `reserved wan igd is upnp on behind another nat`() {
        val snapshot = HostNetworkProfiler.snapshotOf(at, upnp(2), null)!!
        assertEquals(true, snapshot.upnpAvailable)
        assertEquals(true, snapshot.upnpBehindAnotherNat)
        assertNull(snapshot.upnpExternalIp)
        val reach = HostReachabilityEvaluator.evaluate(HostNetworkProfile(snapshot, null), at)
        assertEquals(RouterUpnpStatus.OK, reach.routerUpnp)
        assertEquals(PublicAddressStatus.DOUBLE_NAT, reach.publicAddress)
    }

    @Test
    fun `no igd is upnp off without vpn but unknown with vpn`() {
        assertEquals(false, HostNetworkProfiler.snapshotOf(at, upnp(0), stun)!!.upnpAvailable)
        // VPN 開著時 SSDP 沒綁實體網路，沒人回不代表路由器沒開
        assertNull(HostNetworkProfiler.snapshotOf(at, upnp(0), stun, vpnActive = true)!!.upnpAvailable)
        assertNull(HostNetworkProfiler.snapshotOf(at, upnp(0), null, vpnActive = true))
        // 有開的結論在 VPN 下照收
        assertEquals(true, HostNetworkProfiler.snapshotOf(at, upnp(1), null, vpnActive = true)!!.upnpAvailable)
    }

    @Test
    fun `nothing measured is no snapshot`() {
        assertNull(HostNetworkProfiler.snapshotOf(at, null, null))
        val silent = stun.copy(publicIpv4 = null, respondedServers = 0)
        assertNull(HostNetworkProfiler.snapshotOf(at, null, silent))
        // 原生配置失敗（負值）是量測出錯，不是「沒開」
        assertNull(HostNetworkProfiler.snapshotOf(at, upnp(-1), null))
    }

    @Test
    fun `shared stun address is flagged`() {
        val snapshot = HostNetworkProfiler.snapshotOf(at, null, stun.copy(publicIpv4 = "100.72.1.1"))!!
        assertTrue(snapshot.cgnatByStun)
        assertNull(snapshot.upnpAvailable)
        assertNull(snapshot.upnpBehindAnotherNat)
    }
}
