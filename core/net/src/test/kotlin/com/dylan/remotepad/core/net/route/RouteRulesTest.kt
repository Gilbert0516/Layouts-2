package com.dylan.remotepad.core.net.route

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 路由與 PSN 可達性的純規則。 */
class RouteRulesTest {

    @Test
    fun `validated network beats an unvalidated wifi`() {
        // 沒驗證過的 Wi-Fi（要網頁登入、或根本沒外網）綁上去 UDP 一個封包也出不去
        assertTrue(
            rankPhysical(validated = true, wifiOrEthernet = false, declaredByVpn = false) >
                rankPhysical(validated = false, wifiOrEthernet = true, declaredByVpn = true),
        )
        // 同樣驗證過：Wi-Fi 勝過行動數據，免得串流改走流量
        assertTrue(
            rankPhysical(validated = true, wifiOrEthernet = true, declaredByVpn = false) >
                rankPhysical(validated = true, wifiOrEthernet = false, declaredByVpn = true),
        )
    }

    @Test
    fun `reach verdict needs both endpoints`() {
        fun reach(ok: Boolean, ms: Long) = PsnEndpointReach(url = "https://example/", reachable = ok, elapsedMs = ms)

        assertEquals(PsnReachVerdict.OK, PsnReachProbe.verdictOf(listOf(reach(true, 200), reach(true, 900))))
        assertEquals(PsnReachVerdict.SLOW, PsnReachProbe.verdictOf(listOf(reach(true, 200), reach(true, 3_500))))
        assertEquals(PsnReachVerdict.FAIL, PsnReachProbe.verdictOf(listOf(reach(true, 200), reach(false, 8_000))))
        assertEquals(PsnReachVerdict.FAIL, PsnReachProbe.verdictOf(emptyList()))
    }
}
