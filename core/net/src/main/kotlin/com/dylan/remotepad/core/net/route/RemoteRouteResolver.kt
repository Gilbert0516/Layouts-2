package com.dylan.remotepad.core.net.route

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import com.dylan.remotepad.core.data.config.AppRemoteConfig
import com.dylan.remotepad.core.data.config.RemoteConfigKeys
import com.dylan.remotepad.core.data.prefs.NetworkPreferences
import com.dylan.remotepad.core.data.prefs.PsnManualProxy
import com.dylan.remotepad.core.data.prefs.PsnProxyMode
import com.dylan.remotepad.core.data.prefs.PsnProxyType
import com.dylan.remotepad.core.session.ProxySource
import com.dylan.remotepad.core.session.RemoteRoute
import com.dylan.remotepad.core.session.RemoteRouteProvider
import com.dylan.remotepad.core.session.SignalProxy
import dagger.hilt.android.qualifiers.ApplicationContext
import java.net.InetSocketAddress
import java.net.Proxy
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/**
 * VPN 開著時，UDP 要綁回去的那個實體網路。
 *
 * @param handle `Network.getNetworkHandle()`，給原生端 `android_setsocknetwork` 用
 * @param iface 介面名稱（如 `wlan0`）；系統沒給時為 null
 */
data class PhysicalNetwork(
    val network: Network,
    val handle: Long,
    val iface: String?,
)

/**
 * [RemoteRouteProvider] 的實作：決定這一次遠端連線的信令走哪個代理、UDP 綁哪個網路。
 *
 * 兩件事彼此獨立：
 * - **UDP 繞過 VPN**：只看「行程的預設網路是不是 VPN」。是的話找一個實體網路讓 STUN／打洞／串流
 *   綁上去，信令照常進隧道。Remote Config `remote_vpn_bypass_enabled` 可以遠端關掉這一半。
 * - **信令代理**：照使用者在設定頁選的模式；自動模式只採用系統或 VPN 網路公布的 HTTP 代理。
 *
 * 另外有一個**只在 debug 包**出現的本地區網診斷開關（[localLanBypassRoute]）：打開時把探索、
 * 喚醒、配對與本地串流的 UDP，以及連往私有網段的 TCP 都綁回 Wi-Fi／乙太網路。它跟遠端那一半分開，不受
 * `remote_vpn_bypass_enabled` 影響，也不會改變遠端連線自己的路由。
 *
 * 所有讀取都包在 try 裡：這是連線路徑上的前置動作，任何一個系統 API 出狀況（權限、廠商 ROM 的
 * 奇怪實作）都只能退回 [RemoteRoute.DIRECT]，不能讓連線因為「判斷路怎麼走」而失敗。
 */
@Singleton
class RemoteRouteResolver @Inject constructor(
    @ApplicationContext private val context: Context,
    private val preferences: NetworkPreferences,
    private val remoteConfig: AppRemoteConfig,
) : RemoteRouteProvider {

    override suspend fun resolve(): RemoteRoute = withContext(Dispatchers.IO) {
        try {
            val manager = connectivity() ?: return@withContext RemoteRoute.DIRECT
            val vpnActive = isVpnActive(manager)
            val bypass = if (vpnActive && bypassEnabled()) findPhysical(manager) else null
            val (proxy, source) = signalProxy(manager, vpnActive)
            RemoteRoute(
                vpnActive = vpnActive,
                bypassNetworkHandle = bypass?.handle,
                bypassInterface = bypass?.iface,
                signalProxy = proxy,
                proxySource = source,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            RemoteRoute.DIRECT
        }
    }

    /**
     * 目前 PSN 的 Kotlin HTTP 請求該走的代理；null 代表直連（或照系統路由進 VPN）。
     *
     * 給 `PsnAccountClient` 與連線醫生用：每次呼叫都重新判斷，因為使用者可能剛在設定頁改過、
     * 或剛開關了 VPN。成本是一次 DataStore 讀取加幾個 binder 呼叫，跟一次 HTTPS 請求比可以忽略。
     */
    suspend fun currentSignalProxy(): SignalProxy? = withContext(Dispatchers.IO) {
        try {
            val manager = connectivity() ?: return@withContext null
            signalProxy(manager, isVpnActive(manager)).first
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    /** 行程的預設網路是不是 VPN（App 的流量正在進隧道）。讀不到回 false。 */
    fun vpnActive(): Boolean = runCatching { connectivity()?.let { isVpnActive(it) } ?: false }.getOrDefault(false)

    /**
     * VPN 開著時底下的實體網路；VPN 沒開或找不到時為 null。
     *
     * 不看 Remote Config：這是給「量測」用的（VPN 允不允許繞過、家裡的 NAT 長怎樣），
     * 量測要的是真相，不受「正式連線要不要繞」這個開關影響。正式連線請用 [bypassNetwork]。
     */
    fun physicalNetwork(): PhysicalNetwork? = runCatching {
        val manager = connectivity() ?: return@runCatching null
        if (!isVpnActive(manager)) return@runCatching null
        findPhysical(manager)
    }.getOrNull()

    /** 正式連線要綁的網路：[physicalNetwork] 再加上 Remote Config 開關。 */
    fun bypassNetwork(): PhysicalNetwork? = if (bypassEnabled()) physicalNetwork() else null

    /**
     * debug 的「本地區網直連（跳過 VPN）」要套用的基底路由；開關關著、VPN 沒開、
     * 或 VPN 底下找不到 Wi-Fi／乙太網路時回 null（null＝維持目前的路由）。
     *
     * 只挑 Wi-Fi／乙太網路，不挑行動數據：本地串流的主機在家用區網，綁到行動數據只會
     * 換一條到不了家裡的路，還可能把流量從 VPN 漏出去。遠端那一半（[resolve]）不受這個限制，
     * 因為 VPN 的底層網路本來就可能是行動數據。
     */
    suspend fun localLanBypassRoute(): RemoteRoute? = withContext(Dispatchers.IO) {
        try {
            val enabled = preferences.debugLocalLanBypass.first()
            if (!enabled) return@withContext null
            val manager = connectivity() ?: return@withContext null
            if (!isVpnActive(manager)) return@withContext null
            val physical = findPhysical(manager, lanOnly = true) ?: return@withContext null
            RemoteRoute(
                vpnActive = true,
                bypassNetworkHandle = physical.handle,
                bypassInterface = physical.iface,
                // 本地連線不碰 PSN 信令，也不該沿用遠端連線的代理
                signalProxy = null,
                proxySource = ProxySource.NONE,
                // 會話請求、控制通道與配對請求是 TCP：不一起綁的話全隧道的 VPN 下找得到主機卻連不上
                bindLanTcp = true,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    private fun connectivity(): ConnectivityManager? =
        context.getSystemService(ConnectivityManager::class.java)

    private fun isVpnActive(manager: ConnectivityManager): Boolean {
        val active = manager.activeNetwork ?: return false
        return manager.getNetworkCapabilities(active)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
    }

    private fun bypassEnabled(): Boolean =
        runCatching { remoteConfig.boolean(RemoteConfigKeys.REMOTE_VPN_BYPASS_ENABLED, true) }.getOrDefault(true)

    /**
     * 找 VPN 底下的實體網路。
     *
     * VPN 自己宣告的底層網路（`NetworkCapabilities.getUnderlyingNetworks`）是 SystemApi，
     * 一般 App 呼叫不到，所以掃一遍所有網路：非 VPN、有網際網路能力，
     * 已驗證的優先，同樣已驗證時 Wi-Fi／乙太網路優先於行動數據——VPN 底下通常就是它們，
     * 綁到行動數據等於讓串流改走流量。
     *
     * @param lanOnly 只接受 Wi-Fi／乙太網路（本地區網直連用）；false 時行動數據也算候選（遠端用）
     */
    private fun findPhysical(manager: ConnectivityManager, lanOnly: Boolean = false): PhysicalNetwork? {
        @Suppress("DEPRECATION") // allNetworks 在 API 31 標為淘汰，但沒有不需要註冊回呼的同步替代
        val all = runCatching { manager.allNetworks.toList() }.getOrDefault(emptyList())
        val candidates = all.mapNotNull { network ->
            val caps = manager.getNetworkCapabilities(network) ?: return@mapNotNull null
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return@mapNotNull null
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return@mapNotNull null
            val wifiOrEthernet = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
            if (lanOnly && !wifiOrEthernet) return@mapNotNull null
            network to rankPhysical(
                validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
                wifiOrEthernet = wifiOrEthernet,
                declaredByVpn = false,
            )
        }
        val best = candidates.maxByOrNull { it.second }?.first ?: return null
        return PhysicalNetwork(
            network = best,
            handle = best.networkHandle,
            iface = runCatching { manager.getLinkProperties(best)?.interfaceName }.getOrNull(),
        )
    }

    /**
     * 決定信令代理。回傳值的第二項是來源，給診斷記錄與埋點。
     *
     * 自動模式下 VPN 開著就不給代理：App 的流量已經在隧道裡，再指向本機代理埠只會繞兩次。
     */
    private suspend fun signalProxy(
        manager: ConnectivityManager,
        vpnActive: Boolean,
    ): Pair<SignalProxy?, ProxySource> {
        val mode = runCatching { preferences.psnProxyMode.first() }
            .getOrDefault(NetworkPreferences.DEFAULT_PSN_PROXY_MODE)
        return when (mode) {
            PsnProxyMode.OFF -> NO_PROXY
            PsnProxyMode.MANUAL -> {
                val manual = runCatching { preferences.psnManualProxy.first() }.getOrNull()
                manual?.takeIf { it.isValid }?.toSignalProxy()?.let { it to ProxySource.MANUAL } ?: NO_PROXY
            }
            PsnProxyMode.AUTO -> {
                if (vpnActive) return NO_PROXY
                detectSystemProxy(manager)?.let { it to ProxySource.AUTO_DETECTED } ?: NO_PROXY
            }
        }
    }

    /**
     * 讀網路公布的 HTTP 代理：先看預設網路，再看任何 VPN 網路。
     *
     * 第二步是給「App 被 VPN 排除」的情況：Clash 這類 App 常把自己排除在隧道外，
     * 被排除的 App 預設網路是 Wi-Fi，但 VPN 網路上仍掛著它用 `setHttpProxy` 公布的本機代理。
     * PAC 型代理不採用：要跑 JavaScript 才知道結果，這裡沒有能力也不該去解。
     */
    private fun detectSystemProxy(manager: ConnectivityManager): SignalProxy? {
        val active = manager.activeNetwork
        active?.let { network -> manager.getLinkProperties(network)?.toHttpProxy() }?.let { return it }
        @Suppress("DEPRECATION")
        val all = runCatching { manager.allNetworks.toList() }.getOrDefault(emptyList())
        return all.asSequence()
            .filter { it != active }
            .filter { manager.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true }
            .mapNotNull { manager.getLinkProperties(it)?.toHttpProxy() }
            .firstOrNull()
    }

    private fun LinkProperties.toHttpProxy(): SignalProxy? {
        val info = httpProxy ?: return null
        val pac = info.pacFileUrl
        if (pac != null && pac != Uri.EMPTY && pac.toString().isNotBlank()) return null
        val host = info.host?.takeIf { it.isNotBlank() } ?: return null
        val port = info.port.takeIf { it in PsnManualProxy.MIN_PORT..PsnManualProxy.MAX_PORT } ?: return null
        return SignalProxy(SignalProxy.Type.HTTP, host, port)
    }

    private companion object {
        val NO_PROXY: Pair<SignalProxy?, ProxySource> = null to ProxySource.NONE
    }
}

/**
 * 實體網路的排序分數（越大越好）。抽成純函式方便單測。
 *
 * 優先序：已驗證 > Wi-Fi／乙太網路 > VPN 自己宣告的底層網路。驗證放第一：沒驗證過的 Wi-Fi
 * （需要網頁登入、或根本沒有外網）綁上去 UDP 一個封包也出不去，不如用行動數據。
 */
internal fun rankPhysical(validated: Boolean, wifiOrEthernet: Boolean, declaredByVpn: Boolean): Int =
    (if (validated) 4 else 0) + (if (wifiOrEthernet) 2 else 0) + (if (declaredByVpn) 1 else 0)

/** core-data 的手動代理 → core-session 的 [SignalProxy]。 */
fun PsnManualProxy.toSignalProxy(): SignalProxy = SignalProxy(
    type = when (type) {
        PsnProxyType.HTTP -> SignalProxy.Type.HTTP
        PsnProxyType.SOCKS5 -> SignalProxy.Type.SOCKS5
    },
    host = host.trim(),
    port = port,
)

/**
 * 給 `HttpURLConnection.openConnection(Proxy)` 用。
 *
 * 位址用 [InetSocketAddress.createUnresolved]：代理位址本身不在這裡解析；而平台的 HTTP 堆疊
 * 遇到 SOCKS 代理時會把目標網域原樣交給代理端解析，避開大陸本地 DNS 對 PSN 網域的汙染。
 */
fun SignalProxy.toJavaProxy(): Proxy = Proxy(
    when (type) {
        SignalProxy.Type.HTTP -> Proxy.Type.HTTP
        SignalProxy.Type.SOCKS5 -> Proxy.Type.SOCKS
    },
    InetSocketAddress.createUnresolved(host, port),
)
