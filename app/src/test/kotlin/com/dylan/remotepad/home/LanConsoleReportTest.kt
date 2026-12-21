package com.dylan.remotepad.home

import com.dylan.remotepad.core.net.local.NetworkStatus
import com.dylan.remotepad.core.net.local.NetworkTransport
import com.dylan.remotepad.core.session.DiscoveredHost
import com.dylan.remotepad.core.session.HostState
import com.dylan.remotepad.home.LanConsoleReport.Decision
import com.dylan.remotepad.home.LanConsoleReport.Seen
import com.dylan.remotepad.home.LanConsoleReport.Stage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `lan_console`（27 B2）：每次安裝只報一次，報過 `none`／`no_wifi` 的之後第一次看到主機補報一次世代。
 * 報錯的代價是分母失真——有主機的人被算進沒主機那邊，B2 要回答的問題就答反了。
 */
class LanConsoleReportTest {

    private val wifi = NetworkStatus(NetworkTransport.WIFI, isVpn = false)
    private val ethernet = NetworkStatus(NetworkTransport.ETHERNET, isVpn = false)
    private val wifiVpn = NetworkStatus(NetworkTransport.WIFI, isVpn = true)
    private val cellular = NetworkStatus(NetworkTransport.CELLULAR, isVpn = false)
    private val offline = NetworkStatus(NetworkTransport.NONE, isVpn = false)

    private fun host(isPs5: Boolean, state: HostState = HostState.READY) = DiscoveredHost(
        state = state,
        address = "192.168.1.20",
        name = "Living room",
        hostId = if (isPs5) "a" else "b",
        hostType = null,
        systemVersion = "",
        isPs5 = isPs5,
        runningAppTitleId = null,
        runningAppName = null,
        requestPort = 997,
    )

    // ---- 能不能下「沒有主機」的結論 ----

    @Test
    fun `wifi and ethernet without vpn can conclude none`() {
        assertTrue(LanConsoleReport.canConcludeNone(wifi))
        assertTrue(LanConsoleReport.canConcludeNone(ethernet))
    }

    @Test
    fun `vpn cellular offline or unknown cannot conclude none`() {
        assertFalse(LanConsoleReport.canConcludeNone(wifiVpn))
        assertFalse(LanConsoleReport.canConcludeNone(cellular))
        assertFalse(LanConsoleReport.canConcludeNone(offline))
        assertFalse(LanConsoleReport.canConcludeNone(null))
    }

    // ---- 看到了哪幾代 ----

    @Test
    fun `seen collects generations and ignores unknown state`() {
        val seen = Seen()
            .plus(listOf(host(isPs5 = false, state = HostState.STANDBY)))
            .plus(listOf(host(isPs5 = true, state = HostState.UNKNOWN)))
        assertTrue(seen.ps4)
        assertFalse(seen.ps5)
        assertTrue(seen.plus(listOf(host(isPs5 = true))).ps5)
        assertFalse(Seen().plus(emptyList()).any)
    }

    // ---- 第一次報 ----

    @Test
    fun `first round with a ps5 reports ps5 and is done`() {
        val decision = LanConsoleReport.decide(Stage.NEVER, Seen(ps5 = true), completed = true, network = wifi)
        assertEquals(Decision(LanConsoleReport.VALUE_PS5, Stage.DONE), decision)
    }

    @Test
    fun `both generations report ps5`() {
        val decision = LanConsoleReport.decide(Stage.NEVER, Seen(ps5 = true, ps4 = true), completed = true, network = wifi)
        assertEquals(LanConsoleReport.VALUE_PS5, decision?.value)
    }

    @Test
    fun `only ps4 reports ps4`() {
        val decision = LanConsoleReport.decide(Stage.NEVER, Seen(ps4 = true), completed = true, network = wifi)
        assertEquals(Decision(LanConsoleReport.VALUE_PS4, Stage.DONE), decision)
    }

    @Test
    fun `completed empty round on wifi reports none`() {
        val decision = LanConsoleReport.decide(Stage.NEVER, Seen(), completed = true, network = wifi)
        assertEquals(Decision(LanConsoleReport.VALUE_NONE, Stage.PROVISIONAL), decision)
    }

    @Test
    fun `completed empty round off wifi or on vpn reports no_wifi`() {
        listOf(cellular, offline, wifiVpn, null).forEach { network ->
            val decision = LanConsoleReport.decide(Stage.NEVER, Seen(), completed = true, network = network)
            assertEquals(Decision(LanConsoleReport.VALUE_NO_WIFI, Stage.PROVISIONAL), decision)
        }
    }

    @Test
    fun `interrupted empty round reports nothing`() {
        assertNull(LanConsoleReport.decide(Stage.NEVER, Seen(), completed = false, network = wifi))
    }

    @Test
    fun `interrupted round that saw a console still counts`() {
        val decision = LanConsoleReport.decide(Stage.NEVER, Seen(ps4 = true), completed = false, network = cellular)
        assertEquals(Decision(LanConsoleReport.VALUE_PS4, Stage.DONE), decision)
    }

    // ---- 補報與永不再報 ----

    @Test
    fun `provisional upgrades once when a console shows up`() {
        val decision = LanConsoleReport.decide(Stage.PROVISIONAL, Seen(ps5 = true), completed = false, network = null)
        assertEquals(Decision(LanConsoleReport.VALUE_PS5, Stage.DONE), decision)
    }

    @Test
    fun `provisional does not report none or no_wifi again`() {
        assertNull(LanConsoleReport.decide(Stage.PROVISIONAL, Seen(), completed = true, network = wifi))
        assertNull(LanConsoleReport.decide(Stage.PROVISIONAL, Seen(), completed = true, network = cellular))
    }

    @Test
    fun `done never reports`() {
        assertNull(LanConsoleReport.decide(Stage.DONE, Seen(ps5 = true), completed = true, network = wifi))
        assertNull(LanConsoleReport.decide(Stage.DONE, Seen(), completed = true, network = wifi))
    }

    @Test
    fun `stage storage keys round trip and unknown means never`() {
        Stage.entries.forEach { assertEquals(it, Stage.fromStorageKey(it.storageKey)) }
        assertEquals(Stage.NEVER, Stage.fromStorageKey(null))
        assertEquals(Stage.NEVER, Stage.fromStorageKey("garbage"))
    }
}
