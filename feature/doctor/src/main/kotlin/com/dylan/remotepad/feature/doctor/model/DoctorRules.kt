package com.dylan.remotepad.feature.doctor.model

import com.dylan.remotepad.core.media.DeviceTierVerdict
import com.dylan.remotepad.core.net.host.HostReachabilityOverall
import com.dylan.remotepad.core.net.host.NatBehaviorStatus
import com.dylan.remotepad.core.net.host.PublicAddressStatus
import com.dylan.remotepad.core.net.host.RouterUpnpStatus
import com.dylan.remotepad.core.net.local.NetworkTransport
import com.dylan.remotepad.core.net.local.confirmedOnHostLan
import com.dylan.remotepad.core.net.route.PsnReachVerdict
import com.dylan.remotepad.core.net.stun.NatProfile
import com.dylan.remotepad.core.net.local.RttSample
import com.dylan.remotepad.core.net.local.WifiBand
import com.dylan.remotepad.core.session.HostState

/**
 * 連線醫生的判定門檻（01 §4.5 表）。純邏輯，不碰 Android，全部可單測。
 *
 * 分兩段：前半是 v1 的本地八項，後半（UPnP、NAT 類型、公網 IPv4）是 v2 的遠端三項，
 * 都已經落地（07 §6）。CGNAT 的三個訊號不在這裡判：那是 `NatRules`／`NatProbe.inspect`
 * 的事，這一層只讀 [NatProfile] 的結論，判定規則全專案只能有一份（10 §2 P1-2）。
 */
object DoctorRules {

    /** 本地 RTT 平均值超過就黃燈（01 §4.5：大於 30ms 說明 Wi‑Fi 品質差）。 */
    const val RTT_WARN_MS: Double = 30.0

    /** 抖動超過就黃燈。 */
    const val JITTER_WARN_MS: Double = 15.0

    /** 下行低於就黃燈（01 §4.5：低於 15 Mbps 建議降畫質）。 */
    const val DOWNSTREAM_WARN_MBPS: Double = 15.0

    /**
     * 手機網路類型與頻段。
     * 行動數據與沒有網路是紅燈；2.4GHz 是黃燈；有線與 5／6GHz 綠燈。
     */
    fun networkStatus(transport: NetworkTransport, band: WifiBand): CheckStatus = when (transport) {
        NetworkTransport.NONE -> CheckStatus.FAIL
        NetworkTransport.CELLULAR -> CheckStatus.FAIL
        NetworkTransport.ETHERNET -> CheckStatus.PASS
        NetworkTransport.OTHER -> CheckStatus.WARN
        NetworkTransport.WIFI -> if (band.isCrowded) CheckStatus.WARN else CheckStatus.PASS
    }

    /**
     * 與主機是否同網段。
     *
     * @param sameSubnet null 表示手機或主機位址其中一邊拿不到。
     * @param hostAddressKnown 有沒有主機位址可比；沒有就是 SKIPPED。
     */
    fun subnetStatus(sameSubnet: Boolean?, hostAddressKnown: Boolean): CheckStatus = when {
        !hostAddressKnown -> CheckStatus.SKIPPED
        sameSubnet == null -> CheckStatus.SKIPPED
        sameSubnet -> CheckStatus.PASS
        else -> CheckStatus.FAIL
    }

    /**
     * 主機狀態：就緒綠燈、待機黃燈、探索不到紅燈。
     *
     * @param state null 表示這一輪探索沒有收到這台主機的回應。
     * @param hostKnown 有沒有指定要檢查的主機；沒有就是 SKIPPED。
     */
    fun consoleStatus(state: HostState?, hostKnown: Boolean): CheckStatus = when {
        !hostKnown -> CheckStatus.SKIPPED
        state == HostState.READY -> CheckStatus.PASS
        state == HostState.STANDBY -> CheckStatus.WARN
        else -> CheckStatus.FAIL
    }

    /**
     * RTT 與抖動。全部掉包紅燈；平均或抖動超標黃燈。
     *
     * @param sample null 表示沒有主機位址可探測。
     */
    fun rttStatus(sample: RttSample?, attempts: Int): CheckStatus = when {
        sample == null -> CheckStatus.SKIPPED
        attempts <= 0 -> CheckStatus.SKIPPED
        sample.lossCount >= attempts -> CheckStatus.FAIL
        sample.avg > RTT_WARN_MS -> CheckStatus.WARN
        sample.jitter > JITTER_WARN_MS -> CheckStatus.WARN
        sample.lossCount > 0 -> CheckStatus.WARN
        else -> CheckStatus.PASS
    }

    /**
     * 下行鏈路估計。系統不回報就 SKIPPED，不當成失敗。
     */
    fun bandwidthStatus(downstreamMbps: Double?): CheckStatus = when {
        downstreamMbps == null -> CheckStatus.SKIPPED
        downstreamMbps < DOWNSTREAM_WARN_MBPS -> CheckStatus.WARN
        else -> CheckStatus.PASS
    }

    /** VPN 那一列的結論；決定燈號，也決定說明與修法用哪一句。 */
    enum class VpnVerdict {
        /** 沒有 VPN。 */
        NONE,

        /** VPN 開著而主機透過它連得到：家用 VPN（Tailscale 之類）的正規用法（07 §5.3）。 */
        TUNNEL_REACHES_HOST,

        /**
         * VPN 開著、主機連不到，但這個 VPN 允許繞過：遠端連線的 UDP 會自己綁回實體網路。
         * 只在手機不在主機區網時成立，見 [vpnVerdict]。
         */
        BYPASS_OK,

        /** VPN 開著、主機連不到，而且這個 VPN 不允許繞過：遠端串流會被它攔住。 */
        BYPASS_BLOCKED,

        /** VPN 開著、主機連不到，繞不繞得過判斷不出來：維持舊的說法。 */
        BLOCKING,
    }

    /**
     * VPN 或攔截 app 佔著網路（07 §5.3）。
     *
     * 只看「有沒有 VPN」會誤報：把主機拉進同一個 L3 網段的自建 VPN／Tailscale 正是我們推薦的
     * 遠端玩法，開著它而且主機連得到的時候不該給紅燈。
     *
     * 判準用 RTT 探測結果而不是網段比對：VPN 開啟時手機的 local address 是隧道的位址
     * （Tailscale 是 100.64.0.0/10），跟主機的內網位址本來就不同網段，`sameSubnet` 在這裡
     * 一定說「不同網段」。連得到才是「這條路是通的」的直接證據。
     *
     * 主機連不到時再看 VPN 給不給繞（大陸使用者開著代理 App 的 VPN 模式最常見）：
     * 給繞的話遠端連線的遊戲串流會自己走實體網路，不算問題；不給繞就是紅燈，修法是把
     * Relaypad 加進代理 App 的繞過名單。「連得到」排在「給不給繞」前面：家用 VPN 打得通
     * 就是綠燈，不因為它不給繞而變黃，兩條規則不互相打架。
     *
     * 「給繞」只救得了遠端連線：人在主機的區網上時走的是本地串流，而本地串流開始時會清掉繞過
     * （`RemoteUdpBypass.clearForLocalSession`，免得 Tailscale 上的本地串流被綁走），
     * 封包照樣進隧道、照樣連不上。所以可能在家（[mayBeOnHostLan]）時不看給不給繞，維持紅燈與「在家先關掉」的修法。
     *
     * @param hostReachable 第 5 項 RTT 探測有沒有成功（PASS 或 WARN 都算連得到）
     * @param bypassAllowed `VpnBypassProbe` 試綁的結果；null＝沒測或判斷不出來
     * @param onHostLan 手機可能就在主機的區網上（[mayBeOnHostLan]）
     */
    fun vpnVerdict(
        isVpn: Boolean,
        hostReachable: Boolean,
        bypassAllowed: Boolean? = null,
        onHostLan: Boolean = false,
    ): VpnVerdict = when {
        !isVpn -> VpnVerdict.NONE
        hostReachable -> VpnVerdict.TUNNEL_REACHES_HOST
        onHostLan -> VpnVerdict.BLOCKING
        bypassAllowed == true -> VpnVerdict.BYPASS_OK
        bypassAllowed == false -> VpnVerdict.BYPASS_BLOCKED
        else -> VpnVerdict.BLOCKING
    }

    fun vpnStatus(verdict: VpnVerdict): CheckStatus = when (verdict) {
        VpnVerdict.NONE, VpnVerdict.TUNNEL_REACHES_HOST, VpnVerdict.BYPASS_OK -> CheckStatus.PASS
        VpnVerdict.BYPASS_BLOCKED, VpnVerdict.BLOCKING -> CheckStatus.FAIL
    }

    fun vpnStatus(
        isVpn: Boolean,
        hostReachable: Boolean,
        bypassAllowed: Boolean? = null,
        onHostLan: Boolean = false,
    ): CheckStatus = vpnStatus(vpnVerdict(isVpn, hostReachable, bypassAllowed, onHostLan))

    /**
     * VPN 那一列用的「可能在家」：探索到主機，而且網段沒有明確說不同。
     *
     * 跟 [shouldMeasureHome] 的方向相反——那邊判錯會把別人的路由器記成家裡的，所以要「確定在家」；
     * 這邊判錯會對一個在家連不上的人說「VPN 沒問題」，所以只要有可能在家就不給綠燈。
     * 沒探索到主機時首頁也不會走本地串流，那時給不給繞才是重點。
     *
     * @param sameLan 手機與主機是否同網段；VPN 開著時要給只看實體網路的 `onSameLan`
     */
    fun mayBeOnHostLan(hostDiscovered: Boolean, sameLan: Boolean?): Boolean = hostDiscovered && sameLan != false

    /**
     * PlayStation Network 連得到嗎（遠端連線的信令與推播都要它）。
     *
     * 慢是黃燈不是紅燈：連得上，只是登入與打洞會等比較久。null＝探測整個逾時或沒跑，SKIPPED。
     */
    fun psnReachStatus(verdict: PsnReachVerdict?): CheckStatus = when (verdict) {
        PsnReachVerdict.OK -> CheckStatus.PASS
        PsnReachVerdict.SLOW -> CheckStatus.WARN
        PsnReachVerdict.FAIL -> CheckStatus.FAIL
        null -> CheckStatus.SKIPPED
    }

    /**
     * 帳號能不能直接用（二-12）。
     *
     * 沒有帳號、或只有一組不帶 duid 的 token（Online ID 建立的那種）都算黃燈：
     * 前者根本配對不了，後者本機配對可以、遠端連線一定失敗。
     */
    fun accountStatus(hasAccount: Boolean, remoteReady: Boolean): CheckStatus = when {
        !hasAccount -> CheckStatus.WARN
        remoteReady -> CheckStatus.PASS
        else -> CheckStatus.WARN
    }

    /**
     * 主機遠端遊玩開關的證據從哪裡來（二-12 回歸）。
     *
     * 開關只有兩個地方看得到：PSN 主機清單（即時，但要帳號 token、上游只支援 PS5），
     * 以及本地連線時主機回的拒絕碼（只在連線那一刻出現，所以要事先記下來）。
     */
    enum class RemotePlayEvidence {
        /** PSN 清單說開著。 */
        ON,

        /** PSN 清單說關著。 */
        OFF,

        /** 查不到即時狀態，但上一次連線被主機以「遠端遊玩沒開」拒絕，之後沒有再連上過。 */
        REFUSED_LAST_TIME,

        /** 兩邊都沒有結論。 */
        UNKNOWN,
    }

    /**
     * 即時結果優先：它比紀錄新，使用者去主機上改完開關回來重跑醫生時，看到的必須是改完的狀態。
     * 紀錄只在拒絕之後沒再連上過才算數——連上過就代表開關後來被打開了。
     *
     * @param live PSN 清單上的開關；null 代表沒查或查不到
     * @param refusedAt 最近一次被拒絕的時間
     * @param lastConnectedAt 最近一次連上的時間
     */
    fun remotePlayEvidence(live: Boolean?, refusedAt: Long?, lastConnectedAt: Long?): RemotePlayEvidence = when {
        live == true -> RemotePlayEvidence.ON
        live == false -> RemotePlayEvidence.OFF
        refusedAt != null && (lastConnectedAt == null || refusedAt > lastConnectedAt) ->
            RemotePlayEvidence.REFUSED_LAST_TIME
        else -> RemotePlayEvidence.UNKNOWN
    }

    /**
     * PSN 說關著是紅燈；只有舊紀錄是黃燈——使用者可能已經在主機上打開、只是還沒重連；
     * 不知道就是 SKIPPED，不能拿猜的結果亮燈。
     */
    fun remotePlayStatus(evidence: RemotePlayEvidence): CheckStatus = when (evidence) {
        RemotePlayEvidence.ON -> CheckStatus.PASS
        RemotePlayEvidence.OFF -> CheckStatus.FAIL
        RemotePlayEvidence.REFUSED_LAST_TIME -> CheckStatus.WARN
        RemotePlayEvidence.UNKNOWN -> CheckStatus.SKIPPED
    }

    /**
     * 藍牙干擾：只有「藍牙開著 + 沒有手柄連著 + Wi-Fi 走 2.4GHz」才黃燈。
     *
     * 原文的判定是「藍牙開著又沒手柄＝純干擾源」，對絕大多數沒用手柄的人來說是恆亮的
     * 黃燈，而建議動作（關藍牙、或用 USB 接手柄）與他的情境完全無關（實機回饋 一-6）。
     * 干擾的前提是共用 2.4GHz 頻段：Wi-Fi 在 5GHz 或 6GHz 時藍牙開著沒有關係。
     *
     * @param wifi24 目前 Wi-Fi 是否落在 2.4GHz（[com.dylan.remotepad.core.net.local.WifiBand.isCrowded]）
     */
    fun bluetoothStatus(enabled: Boolean, gamepadConnected: Boolean, wifi24: Boolean): CheckStatus = when {
        !enabled -> CheckStatus.PASS
        gamepadConnected -> CheckStatus.PASS
        wifi24 -> CheckStatus.WARN
        else -> CheckStatus.PASS
    }

    /**
     * 裝置能力（17 D4）。
     *
     * WARN 而不是 FAIL：門檻是軟提示，這台機器仍然可以串流，只是要退到 720p／30fps。
     * 判定本身在 `DeviceTierRules`（core-media，純函式可單測），這裡只把結論翻成燈號——
     * 規則全專案只能有一份。
     */
    fun deviceCapabilityStatus(verdict: DeviceTierVerdict): CheckStatus = when (verdict) {
        DeviceTierVerdict.Ok -> CheckStatus.PASS
        is DeviceTierVerdict.Warn -> CheckStatus.WARN
    }

    // ---- v2（07 §6）----------------------------------------------------

    /**
     * UPnP 可用性（07 §4.1）。
     *
     * 沒有 UPnP **不是紅燈**：那只是「自動映射這條路走不通」，還有打洞與手動轉發兩條路。
     * 紅燈會讓使用者以為網路壞了，而他其實什麼都沒做錯。
     */
    fun upnpStatus(available: Boolean): CheckStatus =
        if (available) CheckStatus.PASS else CheckStatus.WARN

    /**
     * NAT 類型（07 §6.2、§3.7）。
     *
     * 對稱 NAT 或 CGNAT 是**紅燈**：這兩種情況下打洞多半失敗，而且使用者無法自行改善
     * （要嘛換網路、要嘛用 VPN）。提早講比讓他等 30 秒後看到「連不上」好。
     */
    fun natStatus(profile: NatProfile?): CheckStatus {
        if (profile == null || !profile.measured) return CheckStatus.SKIPPED
        return if (profile.likelyUnreachable) CheckStatus.FAIL else CheckStatus.PASS
    }

    /**
     * 公網 IPv4（07 §6.2）。
     *
     * 拿不到就是 IPv6-only 或網路異常，兩者都讓打洞這條路不通，所以是紅燈。
     */
    fun publicIpv4Status(profile: NatProfile?): CheckStatus {
        if (profile == null) return CheckStatus.SKIPPED
        return if (profile.publicIpv4 != null) CheckStatus.PASS else CheckStatus.FAIL
    }

    // ---- 主機網路（主機那一側；判讀在 core-net 的 HostReachabilityEvaluator）----------

    /**
     * 這一輪要不要把手機現在的網路記成主機家裡的網路（在家量一次）。
     *
     * 量的是「手機現在這個網路」，所以一定要確定手機就站在主機的區網上。只比網段不夠：
     * 咖啡店與家裡同是 192.168.1.0/24 是常態，必須這一輪探索真的收到主機的回應（[hostDiscovered]），
     * 沒收到就走存檔。VPN 開著時第 3 項看的是隧道位址，一定說不同網段，改看 `onSameLan`
     * （只看非 VPN 的網路），而且只認廣播探索到的（單播能穿過 Tailscale 子網路由）。
     * 規則本身在 core-net 的 `confirmedOnHostLan`，首頁與埠轉發頁共用。
     *
     * @param hostDiscovered 這一輪探索有沒有收到這台主機的回應（host id 對上）
     * @param discoveredByBroadcast 那個回應是不是廣播探索收到的
     * @param sameSubnet 第 3 項（預設網路）的網段比對
     * @param onSameLan 只看實體網路的網段比對；VPN 開著時才用
     */
    fun shouldMeasureHome(
        hostDiscovered: Boolean,
        discoveredByBroadcast: Boolean,
        sameSubnet: Boolean?,
        vpnActive: Boolean,
        onSameLan: Boolean?,
    ): Boolean = confirmedOnHostLan(
        hostDiscovered = hostDiscovered,
        viaBroadcast = discoveredByBroadcast,
        vpnActive = vpnActive,
        sameLan = if (vpnActive) onSameLan else sameSubnet,
    )

    /**
     * 主機那一側的公網位址。
     *
     * CGNAT 本身是黃燈：從外面直連幾乎不可能、埠轉發也救不了，但 NAT 行為規矩的話打洞照樣打得通。
     * 只有評估器的綜合結論也是 BAD（CGNAT 加上 NAT 嚴格）才升紅燈，跟 [hostNatBehaviorStatus] 同一套：
     * 「有沒有退路」只在評估器算一次。雙層 NAT 是黃燈：把光纖數據機改橋接（或設 DMZ）就能解，
     * 使用者自己做得到。不知道不亮燈。
     */
    fun hostPublicAddressStatus(status: PublicAddressStatus, overall: HostReachabilityOverall): CheckStatus =
        when (status) {
            PublicAddressStatus.OK -> CheckStatus.PASS
            PublicAddressStatus.CGNAT ->
                if (overall == HostReachabilityOverall.BAD) CheckStatus.FAIL else CheckStatus.WARN
            PublicAddressStatus.DOUBLE_NAT -> CheckStatus.WARN
            PublicAddressStatus.UNKNOWN -> CheckStatus.SKIPPED
        }

    /** 主機那邊的路由器 UPnP。沒開是黃燈，理由同 [upnpStatus]：還有打洞與手動轉發兩條路。 */
    fun hostRouterUpnpStatus(status: RouterUpnpStatus): CheckStatus = when (status) {
        RouterUpnpStatus.OK -> CheckStatus.PASS
        RouterUpnpStatus.OFF -> CheckStatus.WARN
        RouterUpnpStatus.UNKNOWN -> CheckStatus.SKIPPED
    }

    /**
     * 主機那邊的 NAT 行為。
     *
     * 嚴格本身是黃燈：UPnP 或埠轉發還能補。只有評估器的綜合結論也是 BAD（嚴格而且沒有任何映射的
     * 退路）才升紅燈——規則全專案只能有一份，這裡不自己重算「有沒有退路」。
     */
    fun hostNatBehaviorStatus(status: NatBehaviorStatus, overall: HostReachabilityOverall): CheckStatus =
        when (status) {
            NatBehaviorStatus.OK -> CheckStatus.PASS
            NatBehaviorStatus.STRICT ->
                if (overall == HostReachabilityOverall.BAD) CheckStatus.FAIL else CheckStatus.WARN
            NatBehaviorStatus.UNKNOWN -> CheckStatus.SKIPPED
        }
}
