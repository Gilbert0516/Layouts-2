package com.dylan.remotepad.core.net.host

import com.dylan.remotepad.core.net.stun.NatRules
import com.dylan.remotepad.core.session.ConsoleCandidate
import com.dylan.remotepad.core.session.ConsoleNetworkObservation
import com.dylan.remotepad.core.session.assess
import com.dylan.remotepad.core.session.isPrivateOrShared

/** 主機那一側有沒有自己的公網位址。 */
enum class PublicAddressStatus {
    /** 路由器的 WAN 位址就是公網位址。 */
    OK,

    /** 電信商的大內網（100.64.0.0/10）：沒有自己的公網 IP，埠轉發救不了。 */
    CGNAT,

    /** 路由器上面還有一層 NAT（光貓沒橋接之類）；把上層改橋接或在上層也轉發才會好。 */
    DOUBLE_NAT,

    UNKNOWN,
}

/** 主機那邊的路由器 UPnP。 */
enum class RouterUpnpStatus { OK, OFF, UNKNOWN }

/** NAT 的映射行為：打洞容不容易成功。 */
enum class NatBehaviorStatus {
    OK,

    /** 對稱 NAT 或隨機埠分配：打洞多半要靠埠猜測，成功率明顯下降。 */
    STRICT,

    UNKNOWN,
}

/** 綜合結論，給連線醫生一個燈號。 */
enum class HostReachabilityOverall { GOOD, LIMITED, BAD, UNKNOWN }

/**
 * @param measuredAtMillis 實際採用的來源裡最新的那一個的時間；沒有可用來源時為 null
 */
data class HostReachability(
    val publicAddress: PublicAddressStatus,
    val routerUpnp: RouterUpnpStatus,
    val natBehavior: NatBehaviorStatus,
    val measuredAtMillis: Long?,
    val overall: HostReachabilityOverall,
)

/**
 * 主機網路檔案 → 遠端可達性（純函式；規則寫死在這裡，JVM 單測直接驗）。
 *
 * 兩份來源（家裡量的、主機打洞時回報的）各自判一次，同一個欄位兩邊都有結論時以較新的為準
 * ——換過路由器或改過光貓之後，舊的那份就不該再算數。超過 [STALE_AFTER_MS] 的來源整份不用。
 */
object HostReachabilityEvaluator {

    /** 家用網路的設定一個月內大多不會變；再舊就寧可說「不知道」，請使用者在家重量一次。 */
    const val STALE_AFTER_MS: Long = 30L * 24 * 60 * 60 * 1000

    fun evaluate(profile: HostNetworkProfile?, nowMillis: Long): HostReachability {
        val home = profile?.home?.takeIf { fresh(it.measuredAtMillis, nowMillis) }
        val console = profile?.console?.takeIf { fresh(it.observedAtMillis, nowMillis) }
        val homeAt = home?.measuredAtMillis
        val consoleAt = console?.observedAtMillis

        val publicAddress = pick(
            homeValue = home?.let { publicFromHome(it) },
            homeAt = homeAt,
            consoleValue = console?.let { publicFromConsole(it) },
            consoleAt = consoleAt,
            unknown = PublicAddressStatus.UNKNOWN,
        )
        val routerUpnp = pick(
            homeValue = home?.let { upnpFromHome(it) },
            homeAt = homeAt,
            consoleValue = console?.let { upnpFromConsole(it) },
            consoleAt = consoleAt,
            unknown = RouterUpnpStatus.UNKNOWN,
        )
        val natBehavior = natFrom(home, console)

        return HostReachability(
            publicAddress = publicAddress,
            routerUpnp = routerUpnp,
            natBehavior = natBehavior,
            measuredAtMillis = listOfNotNull(homeAt, consoleAt).maxOrNull(),
            overall = overallOf(publicAddress, routerUpnp, natBehavior),
        )
    }

    /** 時鐘被調過、時間戳在未來的也收：判斷新舊時它會贏，但比丟掉整份資料好。 */
    private fun fresh(atMillis: Long, nowMillis: Long): Boolean = nowMillis - atMillis <= STALE_AFTER_MS

    /**
     * 兩邊都有結論（非 UNKNOWN）時取較新的；只有一邊有就用那一邊。
     * 同時間時偏好家裡量的：那是直接量路由器，主機回報是間接推論。
     */
    private fun <T> pick(homeValue: T?, homeAt: Long?, consoleValue: T?, consoleAt: Long?, unknown: T): T {
        val h = homeValue?.takeIf { it != unknown }
        val c = consoleValue?.takeIf { it != unknown }
        return when {
            h != null && c != null -> if ((consoleAt ?: 0L) > (homeAt ?: 0L)) c else h
            h != null -> h
            c != null -> c
            else -> unknown
        }
    }

    /**
     * 家裡量的公網位址判定。
     *
     * - 路由器 WAN 是私有位址、或 UPnP 說它的 WAN 是保留位址：上面還有一層 NAT。
     *   STUN 看到的公網位址也在 100.64/10 就是電信商 CGNAT，否則當作雙層 NAT（光貓沒橋接）。
     * - 路由器 WAN 本身就在 100.64/10：定義上就是電信商 CGNAT，不必再看 STUN。
     * - 路由器 WAN 與 STUN 位址相同：有自己的公網位址。
     * - 沒有 UPnP 資料時只能靠 STUN 的 100.64/10 判 CGNAT，其他情況說不知道
     *   （STUN 位址是公網位址不代表路由器 WAN 也是，中間可能還有一層）。
     */
    internal fun publicFromHome(home: HomeNetworkSnapshot): PublicAddressStatus {
        val stunShared = home.cgnatByStun || NatRules.isSharedAddressSpace(home.publicIpv4)
        val wan = home.upnpExternalIp?.takeIf { NatRules.parseIpv4(it) != null }
        return when {
            wan != null && NatRules.isSharedAddressSpace(wan) -> PublicAddressStatus.CGNAT
            // 上一行已經把 100.64/10 判走，這裡的「私有或共享」實際只會命中 RFC 1918 與迴環、鏈路本地
            (wan != null && isPrivateOrShared(wan)) || home.upnpBehindAnotherNat == true ->
                if (stunShared) PublicAddressStatus.CGNAT else PublicAddressStatus.DOUBLE_NAT
            stunShared -> PublicAddressStatus.CGNAT
            wan != null && NatRules.parseIpv4(wan) == NatRules.parseIpv4(home.publicIpv4) -> PublicAddressStatus.OK
            // WAN 是公網位址但跟 STUN 不同：多半是手機的流量走了別的出口（VPN、多線路由），不下結論
            else -> PublicAddressStatus.UNKNOWN
        }
    }

    /**
     * 主機回報的公網位址判定（[assess] 的 `multiLayerNat`）。
     *
     * 多層 NAT 時分不出是電信商還是光貓，除非 STATIC 或 STUN 位址落在 100.64/10，否則一律當雙層 NAT。
     */
    internal fun publicFromConsole(console: ConsoleNetworkObservation): PublicAddressStatus {
        val assessment = console.assess()
        val staticIp = console.candidates.firstOrNull { it.type == ConsoleCandidate.Type.STATIC }?.address
        val shared = NatRules.isSharedAddressSpace(assessment.publicIpv4) || NatRules.isSharedAddressSpace(staticIp)
        return when {
            assessment.multiLayerNat == true ->
                if (shared) PublicAddressStatus.CGNAT else PublicAddressStatus.DOUBLE_NAT
            shared -> PublicAddressStatus.CGNAT
            assessment.multiLayerNat == false -> PublicAddressStatus.OK
            else -> PublicAddressStatus.UNKNOWN
        }
    }

    private fun upnpFromHome(home: HomeNetworkSnapshot): RouterUpnpStatus = when (home.upnpAvailable) {
        true -> RouterUpnpStatus.OK
        false -> RouterUpnpStatus.OFF
        null -> RouterUpnpStatus.UNKNOWN
    }

    /**
     * 主機回報只拿來證明「有開」：有 STATIC 候選代表主機自己向路由器做 UPnP 成功了。
     *
     * 反過來不成立——沒有 STATIC 候選也可能是這次 UPnP 逾時、主機的 UPnP 設定沒開、
     * 或那一筆候選根本沒被我們旁聽到，判成「路由器沒開」會叫人去改一個可能早就開著的設定。
     */
    private fun upnpFromConsole(console: ConsoleNetworkObservation): RouterUpnpStatus =
        if (console.assess().routerUpnp == true) RouterUpnpStatus.OK else RouterUpnpStatus.UNKNOWN

    /**
     * NAT 行為只有家裡量得出來（同一個 socket 問多台 STUN）；主機回報的「埠有沒有保持」只能當正面佐證：
     * 埠保持住代表映射很規矩，但埠沒保持不代表對稱 NAT，不能拿來判 STRICT。
     */
    private fun natFrom(home: HomeNetworkSnapshot?, console: ConsoleNetworkObservation?): NatBehaviorStatus {
        val fromHome = when {
            home == null -> NatBehaviorStatus.UNKNOWN
            home.symmetric == true || home.randomAllocation == true -> NatBehaviorStatus.STRICT
            home.symmetric == false -> NatBehaviorStatus.OK
            else -> NatBehaviorStatus.UNKNOWN
        }
        if (fromHome != NatBehaviorStatus.UNKNOWN) return fromHome
        return if (console?.assess()?.portPreserved == true) NatBehaviorStatus.OK else NatBehaviorStatus.UNKNOWN
    }

    /**
     * 綜合燈號。
     *
     * - BAD：NAT 嚴格，而且沒有任何映射的退路（上面還有一層 NAT、或路由器 UPnP 沒開）；
     * - LIMITED：任何一個負面訊號（CGNAT、雙層 NAT、NAT 嚴格）；
     * - GOOD：沒有負面訊號，而且至少一項明確是好的；
     * - UNKNOWN：其他（例如只知道 UPnP 沒開——NAT 規矩的話照樣打得通，不足以下結論）。
     */
    internal fun overallOf(
        publicAddress: PublicAddressStatus,
        routerUpnp: RouterUpnpStatus,
        natBehavior: NatBehaviorStatus,
    ): HostReachabilityOverall {
        val behindExtraNat = publicAddress == PublicAddressStatus.CGNAT || publicAddress == PublicAddressStatus.DOUBLE_NAT
        val strict = natBehavior == NatBehaviorStatus.STRICT
        return when {
            strict && (behindExtraNat || routerUpnp == RouterUpnpStatus.OFF) -> HostReachabilityOverall.BAD
            strict || behindExtraNat -> HostReachabilityOverall.LIMITED
            publicAddress == PublicAddressStatus.OK ||
                natBehavior == NatBehaviorStatus.OK ||
                routerUpnp == RouterUpnpStatus.OK -> HostReachabilityOverall.GOOD
            else -> HostReachabilityOverall.UNKNOWN
        }
    }
}
