package com.dylan.remotepad.core.net.stun

/**
 * NAT 判定的純規則（07 §6.2）。
 *
 * 全部寫成純函式是為了能在 JVM 單測直接驗：真機要湊出「對稱 NAT」「CGNAT」這些環境
 * 成本很高（要換電信商、換路由器），而判定邏輯錯了只會讓連線醫生給出相反的建議。
 */
object NatRules {

    /**
     * 100.64.0.0/10：RFC 6598 的共享位址空間，電信商 CGNAT 用的就是這一段。
     *
     * 基底是 100.64.0.0（不是 100.0.0.0）：/10 的遮罩只蓋到第二段的最高兩位，
     * 寫成 `100 shl 24` 會讓 100.64.x.x 全部判定失敗——而 100.64.x.x 正是最常見的那些。
     */
    private const val SHARED_ADDRESS_BASE: Long = (100L shl 24) or (64L shl 16)
    private const val SHARED_ADDRESS_MASK: Long = 0xFFC00000L

    /**
     * 公網 IPv4 落在共享位址空間（100.64.0.0/10）就是 CGNAT（07 §6.2 訊號 ①）。
     *
     * 這種情況下使用者根本沒有自己的公網 IP，手動埠轉發也救不了，所以要提早講。
     */
    fun isSharedAddressSpace(ipv4: String?): Boolean {
        val value = parseIpv4(ipv4) ?: return false
        return (value and SHARED_ADDRESS_MASK) == SHARED_ADDRESS_BASE
    }

    /**
     * 是否判定為 CGNAT：三個訊號任一命中即成立（07 §6.2、10 §2 P1-2）。
     *
     * ① 公網 IPv4 落在 100.64.0.0/10；
     * ② STUN 回報的外部位址 ≠ UPnP 回報的路由器 WAN IP——代表路由器上面還有一層 NAT；
     * ③ UPnP 探索回報 `igd_status == 2`（路由器自己的 WAN 就是保留位址）。
     *
     * 訊號 ③ 是 R2 補的，而且它才是主力：`miniupnpc.c:606` 只有 state 1 會去呼叫
     * `UPNP_GetExternalIPAddress` 填 wanaddr，state 2（雙層 NAT，最該命中訊號 ② 的情境）
     * 反而先 goto、wanaddr 留空——所以訊號 ② 在真正的 CGNAT 下永遠拿不到輸入。
     *
     * 訊號 ② 另外兩道限制：
     * - VPN 開著時直接跳過。STUN 看到的是 VPN 出口的位址，跟路由器的 WAN IP 本來就不會一樣，
     *   不跳過的話每個開 VPN 的使用者都會被告知「你在 CGNAT 後面，這條路不通」。
     * - 比較用 [parseIpv4] 的數值而不是字串。兩邊的來源不同（一個是 STUN 的封包解碼，
     *   一個是路由器 SOAP 回應裡的字串），多一個空白或寫成 `203.0.113.007` 就會被字串
     *   比較判成不相等。
     *
     * 兩個值有任何一個拿不到時，訊號 ② 回 false：不要把「不知道」講成「是」。
     *
     * @param routerBehindAnotherNat UPnP 探索回報 igd_status == 2（路由器 WAN 是保留位址）
     * @param vpnActive VPN 開著時 STUN 看到的是 VPN 出口，訊號②（STUN IP ≠ 路由器 WAN IP）不可信，要跳過
     */
    fun isCgnat(
        publicIpv4: String?,
        routerWanIpv4: String?,
        routerBehindAnotherNat: Boolean = false,
        vpnActive: Boolean = false,
    ): Boolean {
        if (isSharedAddressSpace(publicIpv4)) return true
        if (routerBehindAnotherNat) return true
        if (vpnActive) return false
        val stunValue = parseIpv4(publicIpv4) ?: return false
        val routerValue = parseIpv4(routerWanIpv4) ?: return false
        return stunValue != routerValue
    }

    /**
     * 是否為對稱 NAT（address-dependent mapping）。
     *
     * 判準是「同一個本地 socket 對不同目的地，NAT 有沒有換一個外部埠」：換了就是對稱，
     * 打洞多半會失敗（07 §3.7）。
     *
     * 只拿到一台伺服器的回應時回 null——那是「還不知道」，不是「不是對稱」。
     */
    fun isSymmetric(externalPorts: List<Int>): Boolean? = when {
        externalPorts.size < 2 -> null
        else -> externalPorts.distinct().size > 1
    }

    /**
     * 埠分配行為：外部埠是可預測的（不必猜）還是隨機（必須開埠猜測）。
     *
     * 兩個 R2 的修正（10 §2 P1-5）：
     *
     * 1. **不排序**。要判的是「照取樣順序，NAT 是不是照規律往下發」；先排序等於把
     *    40020、40000、40010 這種倒退的序列整理成漂亮的等差，然後告訴使用者可以不用開
     *    埠猜測——但實際打洞時算出來的埠就是錯的。
     * 2. **增量 0 算 [PortAllocation.SEQUENTIAL]**。同一台裝置連開三個 socket 拿到同一個
     *    外部埠，是錐形 NAT（endpoint-independent mapping）的常見行為，也是最好打洞的一種；
     *    舊寫法要求增量 > 0，把這種網路判成 RANDOM 並白開 250 個 socket。
     *
     * 增量固定但是負的（外部埠往回發）歸 RANDOM：埠猜測的實作是往上加，猜不到。
     * 取樣少於兩個回 [PortAllocation.UNKNOWN]。
     */
    fun classifyAllocation(externalPorts: List<Int>): PortAllocation {
        if (externalPorts.size < 2) return PortAllocation.UNKNOWN
        val deltas = externalPorts.zipWithNext { previous, next -> next - previous }
        return when {
            deltas.all { it == deltas.first() } && deltas.first() >= 0 -> PortAllocation.SEQUENTIAL
            else -> PortAllocation.RANDOM
        }
    }

    /** 點分十進位 → 32 bit 無號數；格式不對或每段超出 0..255 回 null。 */
    fun parseIpv4(ipv4: String?): Long? {
        if (ipv4.isNullOrBlank()) return null
        val parts = ipv4.split('.')
        if (parts.size != 4) return null
        var value = 0L
        for (part in parts) {
            val octet = part.toIntOrNull() ?: return null
            if (octet < 0 || octet > 255) return null
            value = (value shl 8) or octet.toLong()
        }
        return value
    }
}

/** 埠分配行為（07 §3.6）。 */
enum class PortAllocation {
    /** 外部埠以固定增量遞增，可以照著猜。 */
    SEQUENTIAL,

    /** 外部埠看起來隨機，只能多開 socket 增加撞中的機率。 */
    RANDOM,

    /** 樣本不足，判不出來。 */
    UNKNOWN,
}

/**
 * 一次 NAT 探測的結論。
 *
 * @param publicIpv4 STUN 回報的對外 IPv4；null 代表沒有伺服器回答，或這個網路沒有 IPv4
 * @param cgnat 是否判定為 CGNAT（見 [NatRules.isCgnat]）
 * @param symmetric 是否對稱 NAT；null 代表樣本不足
 * @param allocation 埠分配行為
 * @param respondedServers 有回應的伺服器數量，用來區分「判定為否」與「根本沒測到」
 */
data class NatProfile(
    val publicIpv4: String?,
    val cgnat: Boolean,
    val symmetric: Boolean?,
    val allocation: PortAllocation,
    val respondedServers: Int,
) {

    /** 這次探測到底有沒有拿到可用的結果。 */
    val measured: Boolean get() = respondedServers > 0 && publicIpv4 != null

    /** 有沒有 IPv4。沒有的話打洞這條路直接不通（07 §3.7）。 */
    val hasIpv4: Boolean get() = publicIpv4 != null

    /**
     * 要不要開埠猜測（07 §16 決策 4）。
     *
     * 只有量到「隨機分配」才主動開；量不到（UNKNOWN）先不開，留給「首次打洞失敗後
     * 自動重試一次」那條退路，因為開 250 個 socket 對低階裝置是有成本的。
     */
    val needsPortGuessing: Boolean get() = allocation == PortAllocation.RANDOM

    /** 這條路大概打不通，連線醫生應該在連線前就給紅燈。 */
    val likelyUnreachable: Boolean get() = cgnat || symmetric == true
}
