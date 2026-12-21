package com.dylan.remotepad.core.net.host

import com.dylan.remotepad.core.session.ConsoleCandidate
import com.dylan.remotepad.core.session.ConsoleNetworkObservation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * 主機可達性判讀的單測。
 *
 * 這些組合在真機上湊不出來（要換電信商、把光貓改橋接再改回來），而判錯的代價是醫生叫使用者
 * 去開一個根本救不了問題的埠轉發，或對一個好好的網路亮紅燈。
 */
class HostReachabilityEvaluatorTest {

    private val now = 1_800_000_000_000L
    private val hour = 60 * 60 * 1000L

    private fun home(
        at: Long = now - hour,
        publicIpv4: String? = "203.0.113.10",
        symmetric: Boolean? = false,
        randomAllocation: Boolean? = false,
        cgnatByStun: Boolean = false,
        upnpAvailable: Boolean? = true,
        upnpExternalIp: String? = "203.0.113.10",
        upnpBehindAnotherNat: Boolean? = false,
    ) = HomeNetworkSnapshot(
        measuredAtMillis = at,
        publicIpv4 = publicIpv4,
        symmetric = symmetric,
        randomAllocation = randomAllocation,
        cgnatByStun = cgnatByStun,
        upnpAvailable = upnpAvailable,
        upnpExternalIp = upnpExternalIp,
        upnpBehindAnotherNat = upnpBehindAnotherNat,
    )

    private fun console(at: Long = now - hour, vararg candidates: ConsoleCandidate) =
        ConsoleNetworkObservation(observedAtMillis = at, candidates = candidates.toList(), natType = null)

    private fun candidate(type: ConsoleCandidate.Type, address: String, port: Int = 9303) =
        ConsoleCandidate(type = type, address = address, port = port, mappedAddress = null, mappedPort = 0)

    @Test
    fun `nothing measured is unknown everywhere`() {
        val result = HostReachabilityEvaluator.evaluate(null, now)
        assertEquals(PublicAddressStatus.UNKNOWN, result.publicAddress)
        assertEquals(RouterUpnpStatus.UNKNOWN, result.routerUpnp)
        assertEquals(NatBehaviorStatus.UNKNOWN, result.natBehavior)
        assertEquals(HostReachabilityOverall.UNKNOWN, result.overall)
        assertNull(result.measuredAtMillis)
    }

    @Test
    fun `router wan equals stun address is a healthy home network`() {
        val result = HostReachabilityEvaluator.evaluate(HostNetworkProfile(home(), null), now)
        assertEquals(PublicAddressStatus.OK, result.publicAddress)
        assertEquals(RouterUpnpStatus.OK, result.routerUpnp)
        assertEquals(NatBehaviorStatus.OK, result.natBehavior)
        assertEquals(HostReachabilityOverall.GOOD, result.overall)
        assertEquals(now - hour, result.measuredAtMillis)
    }

    @Test
    fun `private router wan is double nat unless stun sees the shared range`() {
        val doubleNat = home(upnpExternalIp = "192.168.1.2")
        assertEquals(PublicAddressStatus.DOUBLE_NAT, HostReachabilityEvaluator.publicFromHome(doubleNat))

        val cgnat = home(upnpExternalIp = "192.168.1.2", publicIpv4 = "100.72.1.1")
        assertEquals(PublicAddressStatus.CGNAT, HostReachabilityEvaluator.publicFromHome(cgnat))

        val flagged = home(upnpExternalIp = "10.0.0.2", cgnatByStun = true)
        assertEquals(PublicAddressStatus.CGNAT, HostReachabilityEvaluator.publicFromHome(flagged))
    }

    @Test
    fun `router wan in the shared range is carrier nat by definition`() {
        val snapshot = home(upnpExternalIp = "100.64.3.4", publicIpv4 = "198.51.100.7")
        assertEquals(PublicAddressStatus.CGNAT, HostReachabilityEvaluator.publicFromHome(snapshot))
    }

    /** igd_status == 2 時 miniupnpc 不查 WAN IP，只剩這個旗標。 */
    @Test
    fun `reserved wan flag without an address still means another nat layer`() {
        val snapshot = home(upnpExternalIp = null, upnpBehindAnotherNat = true)
        assertEquals(PublicAddressStatus.DOUBLE_NAT, HostReachabilityEvaluator.publicFromHome(snapshot))
    }

    @Test
    fun `public wan that differs from stun is not a conclusion`() {
        // 多半是手機走了別的出口；不能因此說使用者在 CGNAT 後面
        val snapshot = home(upnpExternalIp = "198.51.100.7", publicIpv4 = "203.0.113.10")
        assertEquals(PublicAddressStatus.UNKNOWN, HostReachabilityEvaluator.publicFromHome(snapshot))
    }

    @Test
    fun `console reports multi layer nat as double nat when it cannot tell more`() {
        val obs = console(
            now - hour,
            candidate(ConsoleCandidate.Type.LOCAL, "192.168.1.20"),
            candidate(ConsoleCandidate.Type.STATIC, "192.168.0.5"),
            candidate(ConsoleCandidate.Type.STUN, "203.0.113.10"),
        )
        assertEquals(PublicAddressStatus.DOUBLE_NAT, HostReachabilityEvaluator.publicFromConsole(obs))
        val result = HostReachabilityEvaluator.evaluate(HostNetworkProfile(null, obs), now)
        assertEquals(RouterUpnpStatus.OK, result.routerUpnp)
    }

    @Test
    fun `console with shared stun address is carrier nat`() {
        val obs = console(
            now - hour,
            candidate(ConsoleCandidate.Type.LOCAL, "192.168.1.20"),
            candidate(ConsoleCandidate.Type.STUN, "100.100.1.1"),
        )
        assertEquals(PublicAddressStatus.CGNAT, HostReachabilityEvaluator.publicFromConsole(obs))
        // 沒有 STATIC 候選不代表路由器沒開 UPnP（可能只是這次逾時），主機回報只用來證明「有開」
        val result = HostReachabilityEvaluator.evaluate(HostNetworkProfile(null, obs), now)
        assertEquals(RouterUpnpStatus.UNKNOWN, result.routerUpnp)
    }

    @Test
    fun `missing static candidate does not override an older home verdict`() {
        val olderHome = home(at = now - 5 * hour, upnpAvailable = false, upnpExternalIp = null)
        val newerConsole = console(
            now - hour,
            candidate(ConsoleCandidate.Type.LOCAL, "192.168.1.20"),
            candidate(ConsoleCandidate.Type.STUN, "203.0.113.10"),
        )
        val result = HostReachabilityEvaluator.evaluate(HostNetworkProfile(olderHome, newerConsole), now)
        assertEquals(RouterUpnpStatus.OFF, result.routerUpnp)
    }

    @Test
    fun `the newer source wins when both have a verdict`() {
        val oldHome = home(at = now - 5 * hour)
        val newConsole = console(
            now - hour,
            candidate(ConsoleCandidate.Type.STATIC, "10.1.1.1"),
            candidate(ConsoleCandidate.Type.STUN, "203.0.113.10"),
        )
        val result = HostReachabilityEvaluator.evaluate(HostNetworkProfile(oldHome, newConsole), now)
        assertEquals(PublicAddressStatus.DOUBLE_NAT, result.publicAddress)
        assertEquals(now - hour, result.measuredAtMillis)

        val newHome = home(at = now - hour)
        val oldConsole = console(
            now - 5 * hour,
            candidate(ConsoleCandidate.Type.STATIC, "10.1.1.1"),
            candidate(ConsoleCandidate.Type.STUN, "203.0.113.10"),
        )
        val flipped = HostReachabilityEvaluator.evaluate(HostNetworkProfile(newHome, oldConsole), now)
        assertEquals(PublicAddressStatus.OK, flipped.publicAddress)
    }

    @Test
    fun `stale sources are ignored`() {
        val stale = home(at = now - HostReachabilityEvaluator.STALE_AFTER_MS - hour)
        val result = HostReachabilityEvaluator.evaluate(HostNetworkProfile(stale, null), now)
        assertEquals(HostReachabilityOverall.UNKNOWN, result.overall)
        assertNull(result.measuredAtMillis)
    }

    @Test
    fun `nat behavior comes from home and port preservation only confirms`() {
        val strict = HostReachabilityEvaluator.evaluate(
            HostNetworkProfile(home(symmetric = false, randomAllocation = true), null),
            now,
        )
        assertEquals(NatBehaviorStatus.STRICT, strict.natBehavior)

        val preserved = console(
            now - hour,
            candidate(ConsoleCandidate.Type.LOCAL, "192.168.1.20", port = 9303),
            candidate(ConsoleCandidate.Type.STUN, "203.0.113.10", port = 9303),
        )
        assertEquals(
            NatBehaviorStatus.OK,
            HostReachabilityEvaluator.evaluate(HostNetworkProfile(null, preserved), now).natBehavior,
        )

        val notPreserved = console(
            now - hour,
            candidate(ConsoleCandidate.Type.LOCAL, "192.168.1.20", port = 9303),
            candidate(ConsoleCandidate.Type.STUN, "203.0.113.10", port = 40123),
        )
        // 埠沒保持不代表對稱 NAT
        assertEquals(
            NatBehaviorStatus.UNKNOWN,
            HostReachabilityEvaluator.evaluate(HostNetworkProfile(null, notPreserved), now).natBehavior,
        )
    }

    @Test
    fun `overall combines the three signals`() {
        fun overall(p: PublicAddressStatus, u: RouterUpnpStatus, n: NatBehaviorStatus) =
            HostReachabilityEvaluator.overallOf(p, u, n)

        assertEquals(
            HostReachabilityOverall.BAD,
            overall(PublicAddressStatus.CGNAT, RouterUpnpStatus.OK, NatBehaviorStatus.STRICT),
        )
        assertEquals(
            HostReachabilityOverall.BAD,
            overall(PublicAddressStatus.OK, RouterUpnpStatus.OFF, NatBehaviorStatus.STRICT),
        )
        assertEquals(
            HostReachabilityOverall.LIMITED,
            overall(PublicAddressStatus.OK, RouterUpnpStatus.OK, NatBehaviorStatus.STRICT),
        )
        assertEquals(
            HostReachabilityOverall.LIMITED,
            overall(PublicAddressStatus.DOUBLE_NAT, RouterUpnpStatus.OK, NatBehaviorStatus.OK),
        )
        assertEquals(
            HostReachabilityOverall.GOOD,
            overall(PublicAddressStatus.UNKNOWN, RouterUpnpStatus.UNKNOWN, NatBehaviorStatus.OK),
        )
        // 只知道 UPnP 沒開：NAT 規矩的話照樣打得通，不足以下結論
        assertEquals(
            HostReachabilityOverall.UNKNOWN,
            overall(PublicAddressStatus.UNKNOWN, RouterUpnpStatus.OFF, NatBehaviorStatus.UNKNOWN),
        )
    }
}
