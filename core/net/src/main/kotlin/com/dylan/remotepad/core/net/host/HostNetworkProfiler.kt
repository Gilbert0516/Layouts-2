package com.dylan.remotepad.core.net.host

import android.net.Network
import com.dylan.remotepad.core.data.config.AppRemoteConfig
import com.dylan.remotepad.core.data.config.RemoteConfigKeys
import com.dylan.remotepad.core.net.route.RemoteRouteResolver
import com.dylan.remotepad.core.net.route.VpnBypassProbe
import com.dylan.remotepad.core.net.stun.NatProbe
import com.dylan.remotepad.core.net.stun.NatProfile
import com.dylan.remotepad.core.net.stun.NatRules
import com.dylan.remotepad.core.net.stun.PortAllocation
import com.dylan.remotepad.core.net.stun.StunClient
import com.dylan.remotepad.core.net.stun.UdpStunSocketFactory
import com.dylan.remotepad.core.net.upnp.UpnpMapper
import com.dylan.remotepad.core.net.upnp.UpnpProbe
import com.dylan.remotepad.core.session.UpnpGateway
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 在家量一次主機所在的網路（路由器 UPnP、公網位址、NAT 行為），存進 [HostNetworkProfileStore]。
 *
 * **呼叫端要保證手機與主機在同一個區網**（[com.dylan.remotepad.core.net.local.confirmedOnHostLan]）：
 * 這裡量的是「手機現在這個網路」，在咖啡店量出來的結果記到家裡那台主機名下，醫生就會拿別人的路由器下結論。
 *
 * UPnP 那一半受 Remote Config `feature_remote_upnp_enabled` 管，跟醫生的 UPnP 列、埠轉發頁同一個開關：
 * 某些韌體上 SSDP 會拖很久甚至讓路由器當掉，後台關掉時這裡也不能偷偷再探。
 *
 * UPnP 與 STUN 併行，各自有上限，整體控制在 [BUDGET_MS] 內；哪一半超時就那一半留空，
 * 另一半照樣記。量出來的結果 24 小時內重用（[CACHE_TTL_MS]），家用網路不會一天變好幾次。
 */
@Singleton
class HostNetworkProfiler @Inject constructor(
    private val store: HostNetworkProfileStore,
    private val mapper: UpnpMapper,
    private val routes: RemoteRouteResolver,
    private val vpnBypass: VpnBypassProbe,
    private val remoteConfig: AppRemoteConfig,
) {

    /** 同一時間只量一次：醫生與首頁可能同時觸發，兩輪 SSDP 廣播疊在一起只會互相拖慢。 */
    private val mutex = Mutex()

    /**
     * @param force true 時不看快取，一定重量（醫生頁的「重新檢測」）
     * @return 這次量到的（或沿用的）快照；什麼都沒量到而且沒有快取時為 null
     */
    suspend fun measureHome(hostId: String, force: Boolean = false): HomeNetworkSnapshot? = mutex.withLock {
        // SharedPreferences 第一次讀會碰磁碟；首頁與醫生都可能從主執行緒的協程呼叫進來
        val cached = withContext(Dispatchers.IO) { runCatching { store.get(hostId)?.home }.getOrNull() }
        val now = System.currentTimeMillis()
        if (!force && cached != null && (now - cached.measuredAtMillis) in 0L until CACHE_TTL_MS) {
            return@withLock cached
        }
        val measured: HomeNetworkSnapshot? = try {
            measure(now)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        val snapshot = measured ?: return@withLock cached
        withContext(Dispatchers.IO) { store.recordHome(hostId, snapshot) }
        snapshot
    }

    private suspend fun measure(startedAtMillis: Long): HomeNetworkSnapshot? = coroutineScope {
        val route = homeRoute() ?: return@coroutineScope null
        val upnpEnabled = runCatching {
            remoteConfig.boolean(RemoteConfigKeys.FEATURE_REMOTE_UPNP_ENABLED, true)
        }.getOrDefault(true)
        val upnp = async {
            if (!upnpEnabled) return@async null
            withTimeoutOrNull(PART_BUDGET_MS) { runCatching { mapper.probe() }.getOrNull() }
        }
        val nat = async { withTimeoutOrNull(PART_BUDGET_MS) { measureNat(route.stunNetwork) } }
        snapshotOf(startedAtMillis, upnp.await(), nat.await(), vpnActive = route.vpnActive)
    }

    /**
     * 這次量測要怎麼走；VPN 開著又繞不過去時回 null，整次不量。
     *
     * 量的是家裡路由器的 NAT 與 UPnP，不是 VPN 出口的。VPN 不允許繞過（或找不到實體網路）時
     * STUN 只會問到 VPN 節點，SSDP 也多半進了隧道沒人回——兩半都寧可留空，
     * 也不要把 VPN 節點記成家裡的、把「沒收到回應」記成「路由器沒開 UPnP」。
     */
    private suspend fun homeRoute(): HomeRoute? {
        if (!routes.vpnActive()) return HomeRoute(vpnActive = false, stunNetwork = null)
        if (vpnBypass.check().bypassAllowed != true) return null
        val network = routes.physicalNetwork()?.network ?: return null
        return HomeRoute(vpnActive = true, stunNetwork = network)
    }

    /** @param network VPN 開著時 STUN socket 要綁的實體網路；沒開 VPN 為 null（走預設網路）。 */
    private suspend fun measureNat(network: Network?): NatProfile? {
        val probe = NatProbe(StunClient(UdpStunSocketFactory(STUN_TIMEOUT_MS, network = network), STUN_TIMEOUT_MS))
        return probe.inspect().takeIf { it.measured }
    }

    private data class HomeRoute(val vpnActive: Boolean, val stunNetwork: Network?)

    companion object {
        const val CACHE_TTL_MS: Long = 24L * 60 * 60 * 1000

        /**
         * 把一次 UPnP 探測與一次 NAT 探測組成家用網路快照；兩半都沒有時回 null（什麼都沒量到，不該寫檔）。
         *
         * 公開給連線醫生共用：醫生在家、沒開 VPN 時第 10 到 12 項已經探過同一台路由器，
         * 直接拿那兩份結果組快照，不必再把 SSDP 與 STUN 各跑一遍。組法只能有一份，否則兩邊記出來的欄位會對不上。
         *
         * UPnP 的判讀照 [UpnpGateway.igdStatus]：
         * - 1（已連線的 IGD）與 2（有 IGD、但它的 WAN 是保留位址）都代表路由器**有開** UPnP。
         *   2 在 [UpnpProbe.available] 是 false（那種環境下映射沒用），但記成「路由器沒開 UPnP」是錯的，
         *   醫生會叫人去開一個已經開著的設定；它真正的意思是上面還有一層 NAT（雙層 NAT／CGNAT）。
         * - 0、3、4 當作沒開；負值（原生配置記憶體失敗）是量測本身出錯，留空。
         * - [vpnActive] 時 SSDP 沒有綁實體網路，可能整包進了隧道：沒收到回應不代表路由器沒開，
         *   只採用「有開」的結論，「沒開」留空。
         *
         * @param nat 沒量到（[NatProfile.measured] 為 false）的當作沒有
         */
        fun snapshotOf(
            measuredAtMillis: Long,
            upnp: UpnpProbe?,
            nat: NatProfile?,
            vpnActive: Boolean = false,
        ): HomeNetworkSnapshot? {
            val stun = nat?.takeIf { it.measured }
            val router = upnp?.takeIf { it.igdStatus >= 0 }
            val upnpOn = when (router?.igdStatus) {
                null -> null
                UpnpGateway.IGD_CONNECTED, UpnpGateway.IGD_RESERVED_WAN -> true
                else -> if (vpnActive) null else false
            }
            if (upnpOn == null && stun == null) return null
            return HomeNetworkSnapshot(
                measuredAtMillis = measuredAtMillis,
                publicIpv4 = stun?.publicIpv4,
                symmetric = stun?.symmetric,
                randomAllocation = when (stun?.allocation) {
                    PortAllocation.RANDOM -> true
                    PortAllocation.SEQUENTIAL -> false
                    PortAllocation.UNKNOWN, null -> null
                },
                // 只取訊號①（100.64/10）：「路由器 WAN 與 STUN 不同」交給評估器跟 UPnP 資料一起判，
                // 這裡先混進來就分不出是電信商 CGNAT 還是光貓沒橋接
                cgnatByStun = NatRules.isSharedAddressSpace(stun?.publicIpv4),
                upnpAvailable = upnpOn,
                upnpExternalIp = router?.takeIf { upnpOn == true }?.wanAddress?.takeIf { it.isNotBlank() },
                upnpBehindAnotherNat = if (upnpOn == null) null else router?.igdStatus == UpnpGateway.IGD_RESERVED_WAN,
            )
        }

        /** 整體預算。UPnP 與 STUN 併行，所以各自的上限就是整體上限。 */
        const val BUDGET_MS: Long = 10_000

        private const val PART_BUDGET_MS: Long = BUDGET_MS

        /**
         * STUN 單次往返上限，與連線醫生同值。最壞情況（三台都不回）完整檢測約要 12 秒，
         * 會被 [PART_BUDGET_MS] 截斷成「這一半留空」；正常網路一兩秒就回來了。
         */
        private const val STUN_TIMEOUT_MS = 1_000
    }
}
