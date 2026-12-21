package com.dylan.remotepad.core.net.local

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * VPN 把底層網路藏起來時的傳輸型態判定（19 §3.4）。
 *
 * 判錯的代價：行動數據被當成 OTHER，行動數據降畫質不生效，使用者在外面串流時流量暴增。
 */
class NetworkTransportTest {

    @Test
    fun `active transport wins when the system reports it`() {
        assertEquals(
            NetworkTransport.CELLULAR,
            resolveTransport(NetworkTransport.CELLULAR, isVpn = true, underlying = listOf(NetworkTransport.WIFI)),
        )
        assertEquals(
            NetworkTransport.WIFI,
            resolveTransport(NetworkTransport.WIFI, isVpn = false, underlying = emptyList()),
        )
    }

    @Test
    fun `other without vpn stays other`() {
        assertEquals(
            NetworkTransport.OTHER,
            resolveTransport(NetworkTransport.OTHER, isVpn = false, underlying = listOf(NetworkTransport.CELLULAR)),
        )
    }

    @Test
    fun `vpn hiding cellular resolves to cellular`() {
        assertEquals(
            NetworkTransport.CELLULAR,
            resolveTransport(NetworkTransport.OTHER, isVpn = true, underlying = listOf(NetworkTransport.CELLULAR)),
        )
    }

    @Test
    fun `wifi beats cellular when both are up under a vpn`() {
        assertEquals(
            NetworkTransport.WIFI,
            resolveTransport(
                NetworkTransport.OTHER,
                isVpn = true,
                underlying = listOf(NetworkTransport.CELLULAR, NetworkTransport.WIFI),
            ),
        )
    }

    @Test
    fun `vpn with nothing underneath stays other`() {
        assertEquals(
            NetworkTransport.OTHER,
            resolveTransport(NetworkTransport.OTHER, isVpn = true, underlying = emptyList()),
        )
    }
}
