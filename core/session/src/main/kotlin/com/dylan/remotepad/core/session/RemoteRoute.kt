package com.dylan.remotepad.core.session

/**
 * 遠端連線的「路怎麼走」：PSN 信令走哪裡、打洞與串流的 UDP 走哪個網路。
 *
 * 起因是大陸使用者的回報：不開代理時 PSN 信令連不上；開了 VPN 型代理（Clash、v2rayNG）之後信令通了，
 * 但打洞與串流的 UDP 也一起進了隧道，繞海外節點再回到國內主機，會話很快就被關掉。
 * 解法是把兩種流量分開：
 * - **信令**（原生 libcurl 的 PSN HTTP／WebSocket、Kotlin 的 token 請求）照常走 VPN，
 *   或者走使用者指定的本機代理埠（[SignalProxy]）；
 * - **UDP**（STUN、打洞、RUDP、takion）綁回實體網路（[bypassNetworkHandle]），繞開隧道。
 *
 * 介面在 core-session、實作在 core-net（[RemoteRouteProvider]），方向與 [NatHintProvider] 相同。
 */
data class RemoteRoute(
    /** 這個行程目前的預設網路是不是 VPN（也就是 App 的流量正在進隧道）。 */
    val vpnActive: Boolean,
    /**
     * UDP 要綁上的實體網路（`Network.getNetworkHandle()`）；null 代表不綁。
     *
     * 只有 [vpnActive] 而且找得到一個非 VPN、有網際網路能力的實體網路時才有值，
     * Remote Config `remote_vpn_bypass_enabled` 關掉時也是 null。
     */
    val bypassNetworkHandle: Long?,
    /** [bypassNetworkHandle] 那個網路的介面名稱（如 `wlan0`），給原生端挑本機候選位址用。 */
    val bypassInterface: String?,
    /** PSN 信令要走的代理；null 代表直連（或照系統路由進 VPN）。 */
    val signalProxy: SignalProxy?,
    /** [signalProxy] 從哪裡來的；給診斷記錄與埋點用。 */
    val proxySource: ProxySource,
    /**
     * 連往私有網段的 TCP 要不要也綁到 [bypassNetworkHandle]。
     *
     * 只有 debug 的本地區網直連會開：本地連線的會話請求、控制通道與配對請求都是 TCP，
     * 只綁 UDP 的話這幾條仍會進全隧道的 VPN。遠端連線一律 false——PSN 信令要的正是走 VPN。
     */
    val bindLanTcp: Boolean = false,
) {
    companion object {
        /** 什麼都不做：沒有 VPN、沒有代理。也是解析失敗時的退路。 */
        val DIRECT = RemoteRoute(
            vpnActive = false,
            bypassNetworkHandle = null,
            bypassInterface = null,
            signalProxy = null,
            proxySource = ProxySource.NONE,
        )
    }
}

/** PSN 信令代理（給 libcurl 的 `CURLOPT_PROXY` 與 Kotlin 的 `java.net.Proxy` 共用）。 */
data class SignalProxy(
    val type: Type,
    val host: String,
    val port: Int,
) {
    enum class Type { HTTP, SOCKS5 }

    /**
     * libcurl 的代理字串。SOCKS 一律用 `socks5h`：網域交給代理端解析，
     * 大陸網路的本地 DNS 對 PSN 網域可能回汙染過的位址。
     */
    fun curlUrl(): String = when (type) {
        Type.HTTP -> "http://${urlHost()}:$port"
        Type.SOCKS5 -> "socks5h://${urlHost()}:$port"
    }

    /** 給設定頁與診斷記錄顯示；不含任何帳號資訊。 */
    fun display(): String = "${if (type == Type.HTTP) "http" else "socks5"}://${urlHost()}:$port"

    /**
     * URL 裡的主機部分。IPv6 位址要包方括號（RFC 3986），否則 `http://::1:7890` 這種字串
     * libcurl 會把最後一段當成埠以外的東西，解析失敗或連錯地方。已經帶方括號的原樣用，不重複包。
     */
    private fun urlHost(): String =
        if (host.contains(':') && !host.startsWith('[')) "[$host]" else host
}

/**
 * 埋點用的路由標籤，`remote_route` 與 `stream_end` 兩個事件共用同一組說法，後台才對得起來。
 *
 * - [route]：`direct`／`vpn_bypass`（開著 VPN、UDP 綁回實體網路）／`vpn_no_bypass`（開著 VPN 但綁不回去）；
 * - [proxy]：`proxy_none`／`proxy_manual`／`proxy_auto`；
 * - [combined]：`remote_route` 的單一值，沒代理時只有路由，有代理時加 `+proxy_manual` 之類。
 *
 * 值都是封閉集合，不含位址或埠。null 視同直連。
 */
object RemoteRouteTags {
    fun route(route: RemoteRoute?): String = when {
        route == null || !route.vpnActive -> "direct"
        route.bypassNetworkHandle != null -> "vpn_bypass"
        else -> "vpn_no_bypass"
    }

    fun proxy(route: RemoteRoute?): String = when (route?.proxySource) {
        ProxySource.MANUAL -> "proxy_manual"
        ProxySource.AUTO_DETECTED -> "proxy_auto"
        ProxySource.NONE, null -> "proxy_none"
    }

    fun combined(route: RemoteRoute?): String {
        val base = route(route)
        return if (route?.signalProxy == null) base else "$base+${proxy(route)}"
    }
}

/** [RemoteRoute.signalProxy] 的來源。 */
enum class ProxySource {
    /** 沒有用代理。 */
    NONE,

    /** 使用者在「設定 → 網路 → PSN 連線代理」手動填的。 */
    MANUAL,

    /** 自動模式下，從系統或 VPN 網路的 `LinkProperties.httpProxy` 讀到的。 */
    AUTO_DETECTED,
}

/** 解析這一次遠端連線的路由；實作在 core-net。 */
fun interface RemoteRouteProvider {
    /** 每次遠端連線開始時呼叫一次；不得丟例外，認不出來就回 [RemoteRoute.DIRECT]。 */
    suspend fun resolve(): RemoteRoute
}

/**
 * 打洞前先確認 PSN 推播 WebSocket 連得上（[PsnPushPreflight.check]）。
 *
 * 為什麼要先探：chiaki-ng 的 WebSocket 執行緒連線失敗時不會通知等待方
 * （`holepunch.c` `websocket_thread_func` 失敗直接 `goto cleanup`，`chiaki_holepunch_session_create`
 * 只等 `WS_OPEN`、不看取消旗標），原生呼叫會永遠卡住、連取消都打不斷。子模組不改，
 * 只能在交給原生之前用同一組端點先探一次。
 */
enum class PushPreflightResult {
    /** 位址查詢與 WebSocket 主機的 TLS 握手都過了。 */
    OK,

    /** 位址查詢回 HTTP 401／403：token 不被接受。 */
    UNAUTHORIZED,

    /** 連不上（逾時、DNS、TLS、代理拒絕）。 */
    UNREACHABLE,

    /** 判斷不出來（回應格式不對等）；呼叫端照常往下走。 */
    UNKNOWN,
}

/** 實作在 core-net，要走與原生信令同一條代理。 */
fun interface PsnPushPreflight {
    suspend fun check(accessToken: String, route: RemoteRoute): PushPreflightResult
}

/** 打洞時主機回報的一個候選位址（`holepunch.c` 的 Candidate）。 */
data class ConsoleCandidate(
    val type: Type,
    val address: String,
    val port: Int,
    val mappedAddress: String?,
    val mappedPort: Int,
) {
    enum class Type {
        /** 主機的區網位址。 */
        LOCAL,

        /** 主機自己對路由器做 UPnP 拿到的外部位址；有這一筆代表主機那邊的路由器 UPnP 有作用。 */
        STATIC,

        /** 主機向 STUN 問到的公網映射位址。 */
        STUN,

        /** 打洞過程中從陌生來源推出來的。 */
        DERIVED,
    }
}

/**
 * 一次打洞過程中觀察到的主機端網路（從原生 VERBOSE 日誌解析，只留結構化欄位，原文不落地）。
 *
 * 判讀規則在 core-net 的評估器裡，這裡只放觀察值。
 */
data class ConsoleNetworkObservation(
    val observedAtMillis: Long,
    val candidates: List<ConsoleCandidate>,
    /** 主機 OFFER 裡的 `natType`；解析不到為 null。 */
    val natType: Int?,
)

/**
 * 從一次觀察判讀主機端網路（純函式；打洞失敗歸因與連線醫生共用）。
 *
 * 判讀依據：
 * - **有沒有 STATIC 候選**：主機自己向路由器做 UPnP 成功才會有，等於「主機那邊的路由器 UPnP 有作用」；
 * - **多層 NAT**：STATIC 的外部位址是私有位址或 100.64/10，或與 STUN 問到的公網位址不同，
 *   代表主機的路由器上面還有一層 NAT（光貓沒橋接、或電信商 CGNAT）；
 * - **埠是否保持**：STUN 映射埠等於本地埠，打洞比較容易成功。
 */
data class ConsoleAssessment(
    /** STUN 問到的主機公網 IPv4；沒有 STUN 候選為 null。 */
    val publicIpv4: String?,
    /** 主機那邊的路由器 UPnP 有沒有作用；沒有任何候選時為 null。 */
    val routerUpnp: Boolean?,
    /** 是否有多層 NAT（含 CGNAT）；資料不足為 null。 */
    val multiLayerNat: Boolean?,
    /** STUN 映射埠是否等於本地埠；資料不足為 null。 */
    val portPreserved: Boolean?,
)

fun ConsoleNetworkObservation.assess(): ConsoleAssessment {
    if (candidates.isEmpty()) return ConsoleAssessment(null, null, null, null)
    val stun = candidates.firstOrNull { it.type == ConsoleCandidate.Type.STUN }
    val static = candidates.firstOrNull { it.type == ConsoleCandidate.Type.STATIC }
    val local = candidates.firstOrNull { it.type == ConsoleCandidate.Type.LOCAL }
    val stunIp = stun?.address?.takeIf { isIpv4(it) }
    val staticIp = static?.address?.takeIf { isIpv4(it) }
    val multiLayer = when {
        staticIp != null && isPrivateOrShared(staticIp) -> true
        staticIp != null && stunIp != null -> staticIp != stunIp
        else -> null
    }
    val preserved = if (stun != null && local != null && stun.port > 0 && local.port > 0) {
        stun.port == local.port
    } else {
        null
    }
    return ConsoleAssessment(
        publicIpv4 = stunIp,
        routerUpnp = static != null,
        multiLayerNat = multiLayer,
        portPreserved = preserved,
    )
}

private val IPV4_PATTERN = Regex("""^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$""")

private fun isIpv4(address: String): Boolean =
    IPV4_PATTERN.matchEntire(address)?.groupValues?.drop(1)?.all { it.toInt() in 0..255 } == true

/** 私有、迴環、鏈路本地與 CGNAT 共享段（100.64.0.0/10）。 */
fun isPrivateOrShared(ipv4: String): Boolean {
    val octets = IPV4_PATTERN.matchEntire(ipv4)?.groupValues?.drop(1)?.map { it.toInt() } ?: return false
    val (a, b) = octets
    return a == 10 || a == 127 || a == 0 ||
        (a == 172 && b in 16..31) ||
        (a == 192 && b == 168) ||
        (a == 169 && b == 254) ||
        (a == 100 && b in 64..127)
}
