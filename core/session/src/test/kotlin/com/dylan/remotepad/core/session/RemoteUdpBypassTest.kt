package com.dylan.remotepad.core.session

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 路由 lease 的世代規則（[RemoteUdpBypass]）。
 *
 * JVM 上沒有原生庫，原生設定會被吞掉；這裡只驗「誰的 release 會清掉設定」——
 * 規則錯了的後果是：舊的遠端連線晚一步收尾，把新一輪剛綁好的 UDP 清掉，新一輪的串流又進了 VPN。
 */
class RemoteUdpBypassTest {

    private val vpnRoute = RemoteRoute.DIRECT.copy(
        vpnActive = true,
        bypassNetworkHandle = 42L,
        bypassInterface = "wlan0",
    )

    private val localBase = RemoteRoute.DIRECT.copy(
        vpnActive = true,
        bypassNetworkHandle = 7L,
        bypassInterface = "wlan0",
        bindLanTcp = true,
    )

    @AfterTest
    fun clearBaseRoute() {
        // 基底路由是行程層的狀態；不清理會漏到同一 JVM 的其他測試
        RemoteUdpBypass.setBaseRoute(null)
        RemoteUdpBypass.clearForLocalSession()
    }

    @Test
    fun `an old lease released late does not clear the new one`() {
        val old = RemoteUdpBypass.acquire(vpnRoute)
        val fresh = RemoteUdpBypass.acquire(vpnRoute)
        assertFalse(RemoteUdpBypass.isActive(old))
        assertTrue(RemoteUdpBypass.isActive(fresh))

        old.release()
        assertTrue(RemoteUdpBypass.isActive(fresh))

        fresh.release()
        assertFalse(RemoteUdpBypass.isActive(fresh))
    }

    @Test
    fun `release is idempotent`() {
        val lease = RemoteUdpBypass.acquire(vpnRoute)
        lease.release()
        lease.release()
        assertTrue(lease.isReleased)
        // 放過的 lease 之後再 acquire 一個新的，舊的 release 不能把它清掉
        val next = RemoteUdpBypass.acquire(vpnRoute)
        lease.release()
        assertTrue(RemoteUdpBypass.isActive(next))
        next.release()
    }

    @Test
    fun `a local session clears whatever lease is active`() {
        val lease = RemoteUdpBypass.acquire(vpnRoute)
        RemoteUdpBypass.clearForLocalSession()
        assertFalse(RemoteUdpBypass.isActive(lease))
        // 之後才放的 release 不會出錯，也不會影響別人
        lease.release()
    }

    @Test
    fun `the lease carries the route it applied`() {
        val lease = RemoteUdpBypass.acquire(vpnRoute)
        assertEquals(vpnRoute, lease.route)
        lease.release()
    }

    @Test
    fun `stats without the native library read as nothing`() {
        assertEquals(UdpBypassStats.NONE, RemoteUdpBypass.stats())
    }

    @Test
    fun `setting a base route does not replace an active remote lease`() {
        val lease = RemoteUdpBypass.acquire(vpnRoute)
        RemoteUdpBypass.setBaseRoute(localBase)

        assertTrue(RemoteUdpBypass.isActive(lease))
        assertEquals(vpnRoute, RemoteUdpBypass.currentRoute())
    }

    @Test
    fun `local session falls back to the base route after taking over a remote lease`() {
        RemoteUdpBypass.setBaseRoute(localBase)
        val remote = RemoteUdpBypass.acquire(vpnRoute)

        RemoteUdpBypass.clearForLocalSession()

        assertFalse(RemoteUdpBypass.isActive(remote))
        assertEquals(localBase, RemoteUdpBypass.currentRoute())
    }

    @Test
    fun `releasing a remote lease returns to the base route`() {
        RemoteUdpBypass.setBaseRoute(localBase)
        val remote = RemoteUdpBypass.acquire(vpnRoute)

        remote.release()

        assertEquals(localBase, RemoteUdpBypass.currentRoute())
    }

    @Test
    fun `clearing the base route leaves local sessions on the default route`() {
        RemoteUdpBypass.setBaseRoute(localBase)
        RemoteUdpBypass.setBaseRoute(null)

        assertNull(RemoteUdpBypass.currentRoute())
    }
}
