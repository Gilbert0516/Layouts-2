package com.dylan.remotepad.feature.doctor.model

import com.dylan.remotepad.core.net.host.HostReachabilityOverall
import com.dylan.remotepad.core.net.host.NatBehaviorStatus
import com.dylan.remotepad.core.net.host.PublicAddressStatus
import com.dylan.remotepad.core.net.host.RouterUpnpStatus
import com.dylan.remotepad.core.net.local.NetworkTransport
import com.dylan.remotepad.core.net.route.PsnReachVerdict
import com.dylan.remotepad.core.net.local.RttSample
import com.dylan.remotepad.core.net.local.WifiBand
import com.dylan.remotepad.core.session.HostState
import kotlin.test.Test
import com.dylan.remotepad.core.net.stun.NatProfile
import com.dylan.remotepad.core.net.stun.PortAllocation
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DoctorRulesTest {

    @Test
    fun `mobile data and no network are red`() {
        assertEquals(
            CheckStatus.FAIL,
            DoctorRules.networkStatus(NetworkTransport.CELLULAR, WifiBand.UNKNOWN),
        )
        assertEquals(
            CheckStatus.FAIL,
            DoctorRules.networkStatus(NetworkTransport.NONE, WifiBand.UNKNOWN),
        )
    }

    @Test
    fun `two point four gigahertz is a warning and five is a pass`() {
        assertEquals(
            CheckStatus.WARN,
            DoctorRules.networkStatus(NetworkTransport.WIFI, WifiBand.GHZ_2_4),
        )
        assertEquals(
            CheckStatus.PASS,
            DoctorRules.networkStatus(NetworkTransport.WIFI, WifiBand.GHZ_5),
        )
        assertEquals(
            CheckStatus.PASS,
            DoctorRules.networkStatus(NetworkTransport.WIFI, WifiBand.GHZ_6),
        )
        // 頻段讀不到不能因此判黃燈，避免在讀不到頻段的機器上永遠一個假警告
        assertEquals(
            CheckStatus.PASS,
            DoctorRules.networkStatus(NetworkTransport.WIFI, WifiBand.UNKNOWN),
        )
        assertEquals(
            CheckStatus.PASS,
            DoctorRules.networkStatus(NetworkTransport.ETHERNET, WifiBand.UNKNOWN),
        )
    }

    @Test
    fun `different subnet is red and missing host is skipped`() {
        assertEquals(CheckStatus.PASS, DoctorRules.subnetStatus(true, hostAddressKnown = true))
        assertEquals(CheckStatus.FAIL, DoctorRules.subnetStatus(false, hostAddressKnown = true))
        assertEquals(CheckStatus.SKIPPED, DoctorRules.subnetStatus(null, hostAddressKnown = true))
        assertEquals(CheckStatus.SKIPPED, DoctorRules.subnetStatus(true, hostAddressKnown = false))
    }

    @Test
    fun `standby warns and no answer fails`() {
        assertEquals(CheckStatus.PASS, DoctorRules.consoleStatus(HostState.READY, hostKnown = true))
        assertEquals(CheckStatus.WARN, DoctorRules.consoleStatus(HostState.STANDBY, hostKnown = true))
        assertEquals(CheckStatus.FAIL, DoctorRules.consoleStatus(null, hostKnown = true))
        assertEquals(CheckStatus.FAIL, DoctorRules.consoleStatus(HostState.UNKNOWN, hostKnown = true))
        assertEquals(CheckStatus.SKIPPED, DoctorRules.consoleStatus(HostState.READY, hostKnown = false))
    }

    @Test
    fun `rtt thresholds are thirty and fifteen`() {
        assertEquals(CheckStatus.PASS, DoctorRules.rttStatus(sample(avg = 30.0), ATTEMPTS))
        assertEquals(CheckStatus.WARN, DoctorRules.rttStatus(sample(avg = 30.1), ATTEMPTS))
        assertEquals(CheckStatus.PASS, DoctorRules.rttStatus(sample(jitter = 15.0), ATTEMPTS))
        assertEquals(CheckStatus.WARN, DoctorRules.rttStatus(sample(jitter = 15.1), ATTEMPTS))
    }

    @Test
    fun `any loss warns and total loss fails`() {
        assertEquals(CheckStatus.WARN, DoctorRules.rttStatus(sample(loss = 1), ATTEMPTS))
        assertEquals(CheckStatus.FAIL, DoctorRules.rttStatus(sample(loss = ATTEMPTS), ATTEMPTS))
        assertEquals(CheckStatus.SKIPPED, DoctorRules.rttStatus(null, ATTEMPTS))
        assertEquals(CheckStatus.SKIPPED, DoctorRules.rttStatus(sample(), attempts = 0))
    }

    @Test
    fun `downstream below fifteen megabits warns`() {
        assertEquals(CheckStatus.WARN, DoctorRules.bandwidthStatus(14.9))
        assertEquals(CheckStatus.PASS, DoctorRules.bandwidthStatus(15.0))
        assertEquals(CheckStatus.PASS, DoctorRules.bandwidthStatus(120.0))
        assertEquals(CheckStatus.SKIPPED, DoctorRules.bandwidthStatus(null))
    }

    @Test
    fun `vpn fails and bluetooth only warns on 2_4 GHz`() {
        // 沒有 VPN 就沒事
        assertEquals(CheckStatus.PASS, DoctorRules.vpnStatus(isVpn = false, hostReachable = false))
        // VPN 開著而且主機連不到：紅燈
        assertEquals(CheckStatus.FAIL, DoctorRules.vpnStatus(isVpn = true, hostReachable = false))
        // 主機連得到時不報（07 §5.3）
        assertEquals(CheckStatus.PASS, DoctorRules.vpnStatus(isVpn = false, hostReachable = true))
        // 藍牙開著、沒手柄、Wi-Fi 也在 2.4GHz：共用頻段，黃燈
        assertEquals(
            CheckStatus.WARN,
            DoctorRules.bluetoothStatus(enabled = true, gamepadConnected = false, wifi24 = true),
        )
        // Wi-Fi 在 5GHz 就沒有共用頻段的問題，不該再亮黃燈（一-6）
        assertEquals(
            CheckStatus.PASS,
            DoctorRules.bluetoothStatus(enabled = true, gamepadConnected = false, wifi24 = false),
        )
        // 有手柄接著：藍牙本來就得開著
        assertEquals(
            CheckStatus.PASS,
            DoctorRules.bluetoothStatus(enabled = true, gamepadConnected = true, wifi24 = true),
        )
        assertEquals(
            CheckStatus.PASS,
            DoctorRules.bluetoothStatus(enabled = false, gamepadConnected = false, wifi24 = true),
        )
    }

    // ---- v2 的三項（07 §6）----------------------------------------------

    @Test
    fun `no upnp is a warning not a failure`() {
        // 沒有 UPnP 只是「自動映射這條路不通」，還有打洞與手動轉發兩條路。
        // 給紅燈會讓使用者以為網路壞了，而他什麼都沒做錯。
        assertEquals(CheckStatus.PASS, DoctorRules.upnpStatus(available = true))
        assertEquals(CheckStatus.WARN, DoctorRules.upnpStatus(available = false))
    }

    @Test
    fun `symmetric nat and cgnat are failures`() {
        assertEquals(CheckStatus.FAIL, DoctorRules.natStatus(profile(cgnat = true, symmetric = true)))
        assertEquals(CheckStatus.FAIL, DoctorRules.natStatus(profile(cgnat = true, symmetric = false)))
        assertEquals(CheckStatus.FAIL, DoctorRules.natStatus(profile(cgnat = false, symmetric = true)))
        assertEquals(CheckStatus.PASS, DoctorRules.natStatus(profile(cgnat = false, symmetric = false)))
    }

    /**
     * CGNAT 的三個訊號（10 §2 P1-2）到了醫生這一層只剩一個布林。
     *
     * 訊號本身（100.64.0.0/10、`igd_status == 2`、STUN IP ≠ 路由器 WAN IP、以及 VPN 開著時
     * 要跳過第三個）全部在 `NatRules`／`NatProbe.inspect` 判完，這裡守的是邊界：醫生只讀
     * [NatProfile.cgnat] 的結論，不得自己再判一次——判定規則在兩個地方各寫一份，遲早分岔。
     */
    @Test
    fun `cgnat alone is red no matter which signal produced it`() {
        // 訊號 ①：公網 IP 落在共享位址空間，此時 STUN 與路由器都還講得通
        assertEquals(
            CheckStatus.FAIL,
            DoctorRules.natStatus(profile(publicIpv4 = "100.64.3.9", cgnat = true)),
        )
        // 訊號 ②：路由器回報自己在另一層 NAT 後面（igd_status == 2），WAN IP 拿不到
        assertEquals(
            CheckStatus.FAIL,
            DoctorRules.natStatus(profile(publicIpv4 = "203.0.113.7", cgnat = true)),
        )
        // 訊號 ③：STUN 看到的外部位址與路由器回報的 WAN IP 不同
        assertEquals(
            CheckStatus.FAIL,
            DoctorRules.natStatus(profile(publicIpv4 = "198.51.100.4", cgnat = true)),
        )
        // 三個訊號都沒命中：即使公網 IP 看起來像什麼，醫生也只信 cgnat 這個結論
        assertEquals(
            CheckStatus.PASS,
            DoctorRules.natStatus(profile(publicIpv4 = "100.128.0.1", cgnat = false)),
        )
    }

    /**
     * 量不到就是量不到：CGNAT 旗標為 false 不能當成「確定不是 CGNAT」。
     *
     * 這一條守的是「不知道」與「沒問題」的分界——把探測失敗講成綠燈，使用者會照著綠燈
     * 一路試到 30 秒逾時才知道連不上。
     */
    @Test
    fun `an unmeasured probe never claims the network is fine`() {
        assertEquals(CheckStatus.SKIPPED, DoctorRules.natStatus(profile(cgnat = false, measured = false)))
        assertEquals(CheckStatus.SKIPPED, DoctorRules.natStatus(profile(cgnat = true, measured = false)))
    }

    @Test
    fun `an unmeasured nat probe is skipped not failed`() {
        assertEquals(CheckStatus.SKIPPED, DoctorRules.natStatus(null))
        assertEquals(CheckStatus.SKIPPED, DoctorRules.natStatus(profile(measured = false)))
    }

    @Test
    fun `public ipv4 failures are red because remote play needs ipv4`() {
        assertEquals(CheckStatus.PASS, DoctorRules.publicIpv4Status(profile(publicIpv4 = "203.0.113.7")))
        assertEquals(CheckStatus.FAIL, DoctorRules.publicIpv4Status(profile(publicIpv4 = null)))
        // 探測本身失敗（連不上伺服器）是 SKIPPED：我們不知道，不能說沒有
        assertEquals(CheckStatus.SKIPPED, DoctorRules.publicIpv4Status(null))
    }

    private fun profile(
        publicIpv4: String? = "203.0.113.7",
        cgnat: Boolean = false,
        symmetric: Boolean? = false,
        measured: Boolean = true,
    ) = NatProfile(
        publicIpv4 = publicIpv4,
        cgnat = cgnat,
        symmetric = symmetric,
        allocation = PortAllocation.SEQUENTIAL,
        respondedServers = if (measured) 3 else 0,
    )

    /**
     * VPN 開著、主機連得到 → 綠燈。
     *
     * 這條守的是一個很容易改回去的誤報：把判準退回「有沒有 VPN」會讓走 Tailscale 的使用者
     * 每次跑醫生都看到紅燈，而那一條路正是我們自己建議的遠端玩法（07 §5.3）。
     */
    @Test
    fun `vpn passing through a tunnel is not a failure`() {
        assertEquals(CheckStatus.PASS, DoctorRules.vpnStatus(isVpn = true, hostReachable = true))
    }

    /**
     * 帳號狀態三情境（實機回饋 二-12）。
     *
     * 二-12 的「配對成功卻連不上」有一半在這一項，而它是第一輪唯一沒補測試的規則。
     * 特別要守住中間那條：**有帳號但不是 remoteReady 仍是黃燈**——那是用 Online ID 建的
     * token（沒有 duid），本機配對過得去、遠端連線一定失敗，改成 PASS 就等於把問題藏起來。
     */
    @Test
    fun `account status covers no account, stale token and ready`() {
        // 根本沒有帳號：配對不了，黃燈
        assertEquals(CheckStatus.WARN, DoctorRules.accountStatus(hasAccount = false, remoteReady = false))
        // 有帳號但過期／不帶 duid：本機可以、遠端一定失敗，同樣黃燈
        assertEquals(CheckStatus.WARN, DoctorRules.accountStatus(hasAccount = true, remoteReady = false))
        // 有帳號且可遠端：綠燈
        assertEquals(CheckStatus.PASS, DoctorRules.accountStatus(hasAccount = true, remoteReady = true))
    }

    @Test
    fun `remote play switch prefers the live answer`() {
        // 即時結果永遠壓過舊紀錄：使用者去主機上打開開關回來重跑，必須看到綠燈
        assertEquals(
            DoctorRules.RemotePlayEvidence.ON,
            DoctorRules.remotePlayEvidence(live = true, refusedAt = 200L, lastConnectedAt = 100L),
        )
        assertEquals(
            DoctorRules.RemotePlayEvidence.OFF,
            DoctorRules.remotePlayEvidence(live = false, refusedAt = null, lastConnectedAt = 300L),
        )
    }

    @Test
    fun `a refusal only counts until the next successful connection`() {
        assertEquals(
            DoctorRules.RemotePlayEvidence.REFUSED_LAST_TIME,
            DoctorRules.remotePlayEvidence(live = null, refusedAt = 200L, lastConnectedAt = 100L),
        )
        assertEquals(
            DoctorRules.RemotePlayEvidence.REFUSED_LAST_TIME,
            DoctorRules.remotePlayEvidence(live = null, refusedAt = 200L, lastConnectedAt = null),
        )
        // 拒絕之後連上過：開關已經被打開，舊紀錄作廢
        assertEquals(
            DoctorRules.RemotePlayEvidence.UNKNOWN,
            DoctorRules.remotePlayEvidence(live = null, refusedAt = 200L, lastConnectedAt = 300L),
        )
        assertEquals(
            DoctorRules.RemotePlayEvidence.UNKNOWN,
            DoctorRules.remotePlayEvidence(live = null, refusedAt = null, lastConnectedAt = 300L),
        )
    }

    @Test
    fun `remote play status never lights up on a guess`() {
        assertEquals(CheckStatus.PASS, DoctorRules.remotePlayStatus(DoctorRules.RemotePlayEvidence.ON))
        assertEquals(CheckStatus.FAIL, DoctorRules.remotePlayStatus(DoctorRules.RemotePlayEvidence.OFF))
        assertEquals(
            CheckStatus.WARN,
            DoctorRules.remotePlayStatus(DoctorRules.RemotePlayEvidence.REFUSED_LAST_TIME),
        )
        assertEquals(CheckStatus.SKIPPED, DoctorRules.remotePlayStatus(DoctorRules.RemotePlayEvidence.UNKNOWN))
    }

    /**
     * VPN 開著、主機連不到時看 VPN 給不給繞。
     *
     * 要守的有兩條：一是「家用 VPN 打得通就是綠燈」排在最前面，不因為那個 VPN 不給繞而變色
     * （07 §5.3，Tailscale 教學）；二是不給繞的時候說法換成「加進繞過名單」，而不是舊的「把 VPN 關掉」。
     */
    @Test
    fun `vpn bypass decides the verdict only when the console is unreachable`() {
        assertEquals(DoctorRules.VpnVerdict.NONE, DoctorRules.vpnVerdict(false, hostReachable = false, bypassAllowed = false))
        // 打得通優先：給不給繞都一樣是隧道那一句、綠燈
        assertEquals(
            DoctorRules.VpnVerdict.TUNNEL_REACHES_HOST,
            DoctorRules.vpnVerdict(true, hostReachable = true, bypassAllowed = false),
        )
        assertEquals(CheckStatus.PASS, DoctorRules.vpnStatus(isVpn = true, hostReachable = true, bypassAllowed = false))
        // 連不到但給繞：遠端串流會自己走實體網路，不算紅燈
        assertEquals(DoctorRules.VpnVerdict.BYPASS_OK, DoctorRules.vpnVerdict(true, hostReachable = false, bypassAllowed = true))
        assertEquals(CheckStatus.PASS, DoctorRules.vpnStatus(isVpn = true, hostReachable = false, bypassAllowed = true))
        // 連不到又不給繞：紅燈，換成繞過名單的說法
        assertEquals(
            DoctorRules.VpnVerdict.BYPASS_BLOCKED,
            DoctorRules.vpnVerdict(true, hostReachable = false, bypassAllowed = false),
        )
        assertEquals(CheckStatus.FAIL, DoctorRules.vpnStatus(isVpn = true, hostReachable = false, bypassAllowed = false))
        // 判斷不出來：維持舊行為
        assertEquals(DoctorRules.VpnVerdict.BLOCKING, DoctorRules.vpnVerdict(true, hostReachable = false, bypassAllowed = null))
        assertEquals(CheckStatus.FAIL, DoctorRules.vpnStatus(isVpn = true, hostReachable = false))
    }

    /**
     * 在家開全域 VPN、主機連不到：本地串流開始時會清掉繞過，給不給繞都救不了，不能說「會自動繞過」。
     * 家用 VPN 打得通仍然排最前面。
     */
    @Test
    fun `vpn bypass is not a pass while the phone may be on the console lan`() {
        assertEquals(
            DoctorRules.VpnVerdict.BLOCKING,
            DoctorRules.vpnVerdict(true, hostReachable = false, bypassAllowed = true, onHostLan = true),
        )
        assertEquals(
            CheckStatus.FAIL,
            DoctorRules.vpnStatus(isVpn = true, hostReachable = false, bypassAllowed = true, onHostLan = true),
        )
        assertEquals(
            DoctorRules.VpnVerdict.BLOCKING,
            DoctorRules.vpnVerdict(true, hostReachable = false, bypassAllowed = false, onHostLan = true),
        )
        assertEquals(
            DoctorRules.VpnVerdict.TUNNEL_REACHES_HOST,
            DoctorRules.vpnVerdict(true, hostReachable = true, bypassAllowed = null, onHostLan = true),
        )
    }

    /** 可能在家＝探索到主機，而且網段沒有明確說不同；沒探索到或網段不同才算在外面。 */
    @Test
    fun `may be on the console lan needs a discovery answer and no subnet mismatch`() {
        assertTrue(DoctorRules.mayBeOnHostLan(hostDiscovered = true, sameLan = true))
        assertTrue(DoctorRules.mayBeOnHostLan(hostDiscovered = true, sameLan = null))
        assertFalse(DoctorRules.mayBeOnHostLan(hostDiscovered = true, sameLan = false))
        assertFalse(DoctorRules.mayBeOnHostLan(hostDiscovered = false, sameLan = true))
    }

    @Test
    fun `psn reach maps ok slow and fail to three lights`() {
        assertEquals(CheckStatus.PASS, DoctorRules.psnReachStatus(PsnReachVerdict.OK))
        assertEquals(CheckStatus.WARN, DoctorRules.psnReachStatus(PsnReachVerdict.SLOW))
        assertEquals(CheckStatus.FAIL, DoctorRules.psnReachStatus(PsnReachVerdict.FAIL))
        assertEquals(CheckStatus.SKIPPED, DoctorRules.psnReachStatus(null))
    }

    /**
     * 在家量主機網路的前提：手機一定要站在主機的區網上。VPN 開著時網段比對看的是隧道位址，
     * 改看 onSameLan；沒開 VPN 時 onSameLan 不能單獨拿來放行。
     */
    @Test
    fun `home network is measured only when the phone is on the console lan`() {
        fun measure(discovered: Boolean = true, broadcast: Boolean = false, subnet: Boolean?, vpn: Boolean, onLan: Boolean?) =
            DoctorRules.shouldMeasureHome(
                hostDiscovered = discovered,
                discoveredByBroadcast = broadcast,
                sameSubnet = subnet,
                vpnActive = vpn,
                onSameLan = onLan,
            )
        assertTrue(measure(subnet = true, vpn = false, onLan = null))
        assertTrue(measure(broadcast = true, subnet = false, vpn = true, onLan = true))
        assertFalse(measure(broadcast = true, subnet = false, vpn = true, onLan = false))
        assertFalse(measure(broadcast = true, subnet = false, vpn = true, onLan = null))
        assertFalse(measure(subnet = false, vpn = false, onLan = true))
        assertFalse(measure(subnet = null, vpn = false, onLan = null))
    }

    /**
     * 只比網段會把咖啡店（同樣是 192.168.1.0/24）當成家裡：主機沒回探索就不量，走存檔。
     * VPN 開著時單播能穿過子網路由找到主機，只認廣播。
     */
    @Test
    fun `same subnet without a discovery answer is not home`() {
        assertFalse(
            DoctorRules.shouldMeasureHome(
                hostDiscovered = false,
                discoveredByBroadcast = false,
                sameSubnet = true,
                vpnActive = false,
                onSameLan = null,
            ),
        )
        assertFalse(
            DoctorRules.shouldMeasureHome(
                hostDiscovered = false,
                discoveredByBroadcast = false,
                sameSubnet = false,
                vpnActive = true,
                onSameLan = true,
            ),
        )
        // VPN 開著、只有單播找到（Tailscale 子網路由）：人可能在咖啡店，不量
        assertFalse(
            DoctorRules.shouldMeasureHome(
                hostDiscovered = true,
                discoveredByBroadcast = false,
                sameSubnet = false,
                vpnActive = true,
                onSameLan = true,
            ),
        )
    }

    /** CGNAT 本身是黃燈；只有評估器也判 BAD（加上 NAT 嚴格、沒有退路）才紅，跟 NAT 行為那一列同一套。 */
    @Test
    fun `console public address is red only for cgnat without a way out and never lights up unknown`() {
        val good = HostReachabilityOverall.GOOD
        assertEquals(CheckStatus.PASS, DoctorRules.hostPublicAddressStatus(PublicAddressStatus.OK, good))
        assertEquals(
            CheckStatus.WARN,
            DoctorRules.hostPublicAddressStatus(PublicAddressStatus.CGNAT, HostReachabilityOverall.LIMITED),
        )
        assertEquals(
            CheckStatus.FAIL,
            DoctorRules.hostPublicAddressStatus(PublicAddressStatus.CGNAT, HostReachabilityOverall.BAD),
        )
        assertEquals(
            CheckStatus.WARN,
            DoctorRules.hostPublicAddressStatus(PublicAddressStatus.DOUBLE_NAT, HostReachabilityOverall.LIMITED),
        )
        assertEquals(
            CheckStatus.SKIPPED,
            DoctorRules.hostPublicAddressStatus(PublicAddressStatus.UNKNOWN, HostReachabilityOverall.UNKNOWN),
        )
    }

    @Test
    fun `console router upnp off is only a warning`() {
        assertEquals(CheckStatus.PASS, DoctorRules.hostRouterUpnpStatus(RouterUpnpStatus.OK))
        assertEquals(CheckStatus.WARN, DoctorRules.hostRouterUpnpStatus(RouterUpnpStatus.OFF))
        assertEquals(CheckStatus.SKIPPED, DoctorRules.hostRouterUpnpStatus(RouterUpnpStatus.UNKNOWN))
    }

    @Test
    fun `strict console nat turns red only when nothing else can help`() {
        assertEquals(
            CheckStatus.PASS,
            DoctorRules.hostNatBehaviorStatus(NatBehaviorStatus.OK, HostReachabilityOverall.GOOD),
        )
        assertEquals(
            CheckStatus.WARN,
            DoctorRules.hostNatBehaviorStatus(NatBehaviorStatus.STRICT, HostReachabilityOverall.LIMITED),
        )
        assertEquals(
            CheckStatus.FAIL,
            DoctorRules.hostNatBehaviorStatus(NatBehaviorStatus.STRICT, HostReachabilityOverall.BAD),
        )
        assertEquals(
            CheckStatus.SKIPPED,
            DoctorRules.hostNatBehaviorStatus(NatBehaviorStatus.UNKNOWN, HostReachabilityOverall.UNKNOWN),
        )
    }

    private fun sample(avg: Double = 10.0, jitter: Double = 1.0, loss: Int = 0) =
        RttSample(min = avg, avg = avg, max = avg, jitter = jitter, lossCount = loss)

    private companion object {
        const val ATTEMPTS = 10
    }
}
