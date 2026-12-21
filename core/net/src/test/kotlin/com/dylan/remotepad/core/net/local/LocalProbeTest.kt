package com.dylan.remotepad.core.net.local

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WifiBandTest {

    @Test
    fun `frequency maps to band`() {
        assertEquals(WifiBand.GHZ_2_4, WifiBand.fromFrequencyMhz(2412))
        assertEquals(WifiBand.GHZ_2_4, WifiBand.fromFrequencyMhz(2484))
        assertEquals(WifiBand.GHZ_5, WifiBand.fromFrequencyMhz(5180))
        assertEquals(WifiBand.GHZ_5, WifiBand.fromFrequencyMhz(5825))
        assertEquals(WifiBand.GHZ_6, WifiBand.fromFrequencyMhz(5955))
        assertEquals(WifiBand.GHZ_6, WifiBand.fromFrequencyMhz(7115))
    }

    @Test
    fun `out of range frequency is unknown`() {
        assertEquals(WifiBand.UNKNOWN, WifiBand.fromFrequencyMhz(0))
        assertEquals(WifiBand.UNKNOWN, WifiBand.fromFrequencyMhz(-1))
        assertEquals(WifiBand.UNKNOWN, WifiBand.fromFrequencyMhz(900))
        // 5895 到 5925 之間是空檔，兩邊都不算
        assertEquals(WifiBand.UNKNOWN, WifiBand.fromFrequencyMhz(5900))
        assertEquals(WifiBand.UNKNOWN, WifiBand.fromFrequencyMhz(8000))
    }

    @Test
    fun `only two point four is crowded`() {
        assertTrue(WifiBand.GHZ_2_4.isCrowded)
        assertFalse(WifiBand.GHZ_5.isCrowded)
        assertFalse(WifiBand.GHZ_6.isCrowded)
        assertFalse(WifiBand.UNKNOWN.isCrowded)
    }
}

class SubnetTest {

    @Test
    fun `parses dotted quad`() {
        assertEquals(0, ipv4ToInt("0.0.0.0"))
        assertEquals(-1, ipv4ToInt("255.255.255.255"))
        assertEquals(0xC0A80101.toInt(), ipv4ToInt("192.168.1.1"))
    }

    @Test
    fun `rejects malformed addresses`() {
        assertNull(ipv4ToInt(""))
        assertNull(ipv4ToInt("192.168.1"))
        assertNull(ipv4ToInt("192.168.1.1.1"))
        assertNull(ipv4ToInt("192.168.1.256"))
        assertNull(ipv4ToInt("192.168.1.-1"))
        assertNull(ipv4ToInt("192.168.1.a"))
        assertNull(ipv4ToInt("fe80::1"))
    }

    @Test
    fun `same slash twenty four network`() {
        assertTrue(sameSubnet("192.168.1.20", 24, "192.168.1.30"))
        assertFalse(sameSubnet("192.168.1.20", 24, "192.168.2.30"))
    }

    @Test
    fun `wider prefix pulls both sides in`() {
        assertFalse(sameSubnet("192.168.1.20", 24, "192.168.2.30"))
        assertTrue(sameSubnet("192.168.1.20", 16, "192.168.2.30"))
        assertTrue(sameSubnet("10.0.0.1", 8, "10.9.9.9"))
        assertFalse(sameSubnet("10.0.0.1", 8, "11.9.9.9"))
    }

    @Test
    fun `zero prefix matches everything and bad input is false`() {
        assertTrue(sameSubnet("192.168.1.20", 0, "8.8.8.8"))
        assertFalse(sameSubnet("192.168.1.20", 33, "192.168.1.21"))
        assertFalse(sameSubnet("192.168.1.20", -1, "192.168.1.21"))
        assertFalse(sameSubnet("not-an-ip", 24, "192.168.1.21"))
        assertFalse(sameSubnet("192.168.1.20", 24, "not-an-ip"))
    }
}

/**
 * [confirmedOnHostLan]：量家裡路由器、在路由器上開埠之前的最後一道判斷。
 * 判成「在家」而其實在咖啡店，代價是把別人的路由器記到主機名下、或在別人的路由器上開洞。
 */
class HostLanTest {

    @Test
    fun `same subnet alone is not enough`() {
        // 咖啡店也是 192.168.1.0/24：沒有主機的探索回應就不算
        assertFalse(confirmedOnHostLan(hostDiscovered = false, viaBroadcast = false, vpnActive = false, sameLan = true))
        assertTrue(confirmedOnHostLan(hostDiscovered = true, viaBroadcast = false, vpnActive = false, sameLan = true))
        assertFalse(confirmedOnHostLan(hostDiscovered = true, viaBroadcast = true, vpnActive = false, sameLan = false))
        assertFalse(confirmedOnHostLan(hostDiscovered = true, viaBroadcast = true, vpnActive = false, sameLan = null))
    }

    @Test
    fun `with a vpn only a broadcast answer counts`() {
        // Tailscale 子網路由下單播穿隧道也找得到主機，人卻在外面
        assertFalse(confirmedOnHostLan(hostDiscovered = true, viaBroadcast = false, vpnActive = true, sameLan = true))
        assertTrue(confirmedOnHostLan(hostDiscovered = true, viaBroadcast = true, vpnActive = true, sameLan = true))
        assertFalse(confirmedOnHostLan(hostDiscovered = true, viaBroadcast = true, vpnActive = true, sameLan = false))
    }
}

class RttStatsTest {

    @Test
    fun `no answer means full loss and zero stats`() {
        val sample = RttStats.of(emptyList(), attempts = 10)
        assertEquals(10, sample.lossCount)
        assertEquals(0.0, sample.avg)
        assertEquals(0.0, sample.jitter)
    }

    @Test
    fun `min avg max come from the samples`() {
        val sample = RttStats.of(listOf(10.0, 20.0, 30.0), attempts = 3)
        assertEquals(10.0, sample.min)
        assertEquals(20.0, sample.avg)
        assertEquals(30.0, sample.max)
        assertEquals(0, sample.lossCount)
    }

    @Test
    fun `jitter is the mean absolute step between consecutive samples`() {
        // 步進 10、10 → 抖動 10
        assertEquals(10.0, RttStats.of(listOf(10.0, 20.0, 30.0), attempts = 3).jitter)
        // 步進 10、10（一上一下）→ 仍是 10
        assertEquals(10.0, RttStats.of(listOf(10.0, 20.0, 10.0), attempts = 3).jitter)
        // 只有一筆沒得比
        assertEquals(0.0, RttStats.of(listOf(12.0), attempts = 10).jitter)
        assertEquals(9, RttStats.of(listOf(12.0), attempts = 10).lossCount)
    }

    @Test
    fun `loss never goes negative`() {
        assertEquals(0, RttStats.of(listOf(1.0, 2.0, 3.0), attempts = 2).lossCount)
    }
}

class BandwidthTest {

    @Test
    fun `kbps converts to mbps`() {
        assertEquals(15.0, kbpsToMbps(15_000))
        assertEquals(0.5, kbpsToMbps(500))
    }

    @Test
    fun `unknown link reports nothing`() {
        assertTrue(LinkBandwidth.Unknown.isUnknown)
        assertNull(LinkBandwidth.Unknown.downstreamMbps)
        assertNull(LinkBandwidth.Unknown.upstreamMbps)
        assertEquals(20.0, LinkBandwidth(20_000, 5_000).downstreamMbps)
        assertEquals(5.0, LinkBandwidth(20_000, 5_000).upstreamMbps)
    }
}
