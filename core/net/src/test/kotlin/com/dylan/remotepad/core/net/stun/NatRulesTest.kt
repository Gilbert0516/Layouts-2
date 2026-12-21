package com.dylan.remotepad.core.net.stun

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * NAT 判定規則（07 §6.2）。
 *
 * 這些判定直接決定連線醫生給使用者的建議，判錯的代價是「叫他去換網路」或「叫他別試了」，
 * 兩種都是使用者無法自行驗證的結論，所以用單測把它們釘死。
 */
class NatRulesTest {

    // ---- CGNAT -----------------------------------------------------------

    @Test
    fun `shared address space is 100_64_slash_10`() {
        assertTrue(NatRules.isSharedAddressSpace("100.64.0.0"))
        assertTrue(NatRules.isSharedAddressSpace("100.64.0.1"))
        assertTrue(NatRules.isSharedAddressSpace("100.100.100.100"))
        assertTrue(NatRules.isSharedAddressSpace("100.127.255.255"))

        // 邊界外
        assertFalse(NatRules.isSharedAddressSpace("100.63.255.255"))
        assertFalse(NatRules.isSharedAddressSpace("100.128.0.0"))
        assertFalse(NatRules.isSharedAddressSpace("192.168.1.1"))
        assertFalse(NatRules.isSharedAddressSpace("8.8.8.8"))
    }

    @Test
    fun `malformed addresses are not shared address space`() {
        assertFalse(NatRules.isSharedAddressSpace(null))
        assertFalse(NatRules.isSharedAddressSpace(""))
        assertFalse(NatRules.isSharedAddressSpace("100.64.0"))
        assertFalse(NatRules.isSharedAddressSpace("100.64.0.256"))
        assertFalse(NatRules.isSharedAddressSpace("100.64.0.-1"))
        assertFalse(NatRules.isSharedAddressSpace("not.an.ip.addr"))
    }

    @Test
    fun `cgnat is detected by any of the three signals`() {
        // 訊號 ①：落在共享位址空間
        assertTrue(NatRules.isCgnat(publicIpv4 = "100.64.1.2", routerWanIpv4 = null))
        // 訊號 ②：STUN 看到的位址跟路由器自己的 WAN IP 不同，代表上面還有一層 NAT
        assertTrue(NatRules.isCgnat(publicIpv4 = "203.0.113.7", routerWanIpv4 = "198.51.100.4"))
        // 訊號 ③：UPnP 回報 igd_status == 2，路由器自己的 WAN 就是保留位址；
        // 這種情況下路由器根本不會回報 wanaddr，所以訊號 ② 沒有輸入，只能靠這一條
        assertTrue(
            NatRules.isCgnat(
                publicIpv4 = "203.0.113.7",
                routerWanIpv4 = null,
                routerBehindAnotherNat = true,
            ),
        )
        // 三個訊號都沒有
        assertFalse(NatRules.isCgnat(publicIpv4 = "203.0.113.7", routerWanIpv4 = "203.0.113.7"))
    }

    @Test
    fun `vpn makes the address mismatch signal unusable`() {
        // VPN 開著時 STUN 看到的是 VPN 出口，跟路由器的 WAN IP 本來就不一樣，不能算 CGNAT
        assertFalse(
            NatRules.isCgnat(
                publicIpv4 = "203.0.113.7",
                routerWanIpv4 = "198.51.100.4",
                vpnActive = true,
            ),
        )
        // 但訊號 ① 與 ③ 與 VPN 無關，照樣命中
        assertTrue(NatRules.isCgnat(publicIpv4 = "100.64.1.2", routerWanIpv4 = null, vpnActive = true))
        assertTrue(
            NatRules.isCgnat(
                publicIpv4 = "203.0.113.7",
                routerWanIpv4 = "198.51.100.4",
                routerBehindAnotherNat = true,
                vpnActive = true,
            ),
        )
    }

    @Test
    fun `address mismatch is compared numerically`() {
        // 兩邊來源不同（STUN 封包解碼 vs 路由器 SOAP 回應的字串），字串比較會被空白與前導零騙倒
        assertFalse(NatRules.isCgnat(publicIpv4 = "203.0.113.7", routerWanIpv4 = " 203.0.113.7"))
        assertFalse(NatRules.isCgnat(publicIpv4 = "203.0.113.7", routerWanIpv4 = "203.0.113.007"))
        // 真的不同才算命中
        assertTrue(NatRules.isCgnat(publicIpv4 = "203.0.113.7", routerWanIpv4 = "203.0.113.8"))
    }

    @Test
    fun `unknown inputs never produce a cgnat verdict`() {
        assertFalse(NatRules.isCgnat(publicIpv4 = null, routerWanIpv4 = "203.0.113.7"))
        assertFalse(NatRules.isCgnat(publicIpv4 = "", routerWanIpv4 = ""))
        // 沒有 UPnP 資訊時，訊號 ② 不能用，不能把「不知道」講成「是」
        assertFalse(NatRules.isCgnat(publicIpv4 = "203.0.113.7", routerWanIpv4 = null))
    }

    // ---- 對稱 NAT --------------------------------------------------------

    @Test
    fun `stable external port across servers is not symmetric`() {
        assertEquals(false, NatRules.isSymmetric(listOf(51820, 51820, 51820)))
    }

    @Test
    fun `changing external port across servers is symmetric`() {
        assertEquals(true, NatRules.isSymmetric(listOf(51820, 51821, 51822)))
    }

    @Test
    fun `one answer is not enough to judge`() {
        assertNull(NatRules.isSymmetric(emptyList()))
        assertNull(NatRules.isSymmetric(listOf(51820)))
    }

    // ---- 埠分配 ----------------------------------------------------------

    @Test
    fun `constant increment is sequential`() {
        assertEquals(PortAllocation.SEQUENTIAL, NatRules.classifyAllocation(listOf(40000, 40001, 40002)))
        assertEquals(PortAllocation.SEQUENTIAL, NatRules.classifyAllocation(listOf(40000, 40010, 40020)))
    }

    @Test
    fun `the same port every time is sequential too`() {
        // 連開三個 socket 拿到同一個外部埠＝錐形 NAT，最好打洞的一種，不需要埠猜測
        assertEquals(PortAllocation.SEQUENTIAL, NatRules.classifyAllocation(listOf(51820, 51820, 51820)))
        assertEquals(PortAllocation.SEQUENTIAL, NatRules.classifyAllocation(listOf(51820, 51820)))
    }

    @Test
    fun `samples are read in sampling order not sorted`() {
        // 取樣順序是 40020 → 40000 → 40010：排序後看起來是等差，照順序看則是往回跳，
        // 埠猜測（往上加）猜不到這種 NAT，所以必須判成 RANDOM
        assertEquals(PortAllocation.RANDOM, NatRules.classifyAllocation(listOf(40020, 40000, 40010)))
        // 固定往下減也一樣：規律歸規律，猜測的方向是反的
        assertEquals(PortAllocation.RANDOM, NatRules.classifyAllocation(listOf(40002, 40001, 40000)))
    }

    @Test
    fun `uneven increments are random`() {
        assertEquals(PortAllocation.RANDOM, NatRules.classifyAllocation(listOf(40000, 40001, 40050)))
        assertEquals(PortAllocation.RANDOM, NatRules.classifyAllocation(listOf(40000, 40003, 40004)))
    }

    @Test
    fun `fewer than two samples is unknown`() {
        assertEquals(PortAllocation.UNKNOWN, NatRules.classifyAllocation(emptyList()))
        assertEquals(PortAllocation.UNKNOWN, NatRules.classifyAllocation(listOf(40000)))
    }

    // ---- profile 的衍生結論 ----------------------------------------------

    @Test
    fun `profile decides port guessing and pre-connection red light`() {
        val cgnat = NatProfile(
            publicIpv4 = "100.64.1.2",
            cgnat = true,
            symmetric = true,
            allocation = PortAllocation.RANDOM,
            respondedServers = 3,
        )
        assertTrue(cgnat.measured)
        assertTrue(cgnat.hasIpv4)
        assertTrue(cgnat.needsPortGuessing)
        assertTrue(cgnat.likelyUnreachable)

        val healthy = NatProfile(
            publicIpv4 = "203.0.113.7",
            cgnat = false,
            symmetric = false,
            allocation = PortAllocation.SEQUENTIAL,
            respondedServers = 3,
        )
        assertFalse(healthy.needsPortGuessing)
        assertFalse(healthy.likelyUnreachable)
    }

    @Test
    fun `no answer at all is not measured but also not a port guessing trigger`() {
        val silent = NatProfile(
            publicIpv4 = null,
            cgnat = false,
            symmetric = null,
            allocation = PortAllocation.UNKNOWN,
            respondedServers = 0,
        )
        assertFalse(silent.measured)
        assertFalse(silent.hasIpv4)
        // 量不到就先不開埠猜測：開 250 個 socket 有成本，留給「首次失敗再自動開」那條退路
        assertFalse(silent.needsPortGuessing)
    }
}
