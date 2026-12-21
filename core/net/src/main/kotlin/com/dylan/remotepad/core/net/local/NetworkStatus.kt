package com.dylan.remotepad.core.net.local

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

/** 目前連線的傳輸型態。 */
enum class NetworkTransport { WIFI, ETHERNET, CELLULAR, OTHER, NONE }

/**
 * 手機端網路狀態（01 §4.5 前兩列）。
 * M1 只判斷傳輸型態與 VPN，頻段、RTT、NAT 等留給連線醫生 v2 擴充。
 */
data class NetworkStatus(
    val transport: NetworkTransport,
    val isVpn: Boolean,
) {
    val isConnected: Boolean get() = transport != NetworkTransport.NONE

    /** 是否在可以跑本地連線的網路上。 */
    val isLocal: Boolean
        get() = transport == NetworkTransport.WIFI || transport == NetworkTransport.ETHERNET

    companion object
}

/** 讀目前網路狀態；查不到或沒有權限時回 [NetworkTransport.NONE]。 */
fun NetworkStatus.Companion.current(context: Context): NetworkStatus {
    val offline = NetworkStatus(NetworkTransport.NONE, isVpn = false)
    val manager = context.getSystemService(ConnectivityManager::class.java) ?: return offline
    val capabilities = runCatching {
        manager.activeNetwork?.let(manager::getNetworkCapabilities)
    }.getOrNull() ?: return offline
    val isVpn = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
    val active = capabilities.transportOf()
    // 有些 VPN app 不回報底層網路，作用中的網路只剩 TRANSPORT_VPN（19 §3.4）：這時看其他已連上的網路
    val underlying = if (isVpn && active == NetworkTransport.OTHER) {
        runCatching {
            @Suppress("DEPRECATION") // allNetworks 在 API 31 標為淘汰，但沒有不需要註冊回呼的同步替代
            manager.allNetworks.mapNotNull { network ->
                manager.getNetworkCapabilities(network)
                    ?.takeIf {
                        !it.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                            it.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    }
                    ?.transportOf()
            }
        }.getOrDefault(emptyList())
    } else {
        emptyList()
    }
    return NetworkStatus(resolveTransport(active, isVpn, underlying), isVpn)
}

private fun NetworkCapabilities.transportOf(): NetworkTransport = when {
    hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> NetworkTransport.WIFI
    hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> NetworkTransport.ETHERNET
    hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> NetworkTransport.CELLULAR
    else -> NetworkTransport.OTHER
}

/**
 * 決定目前的傳輸型態（19 §3.4）。
 *
 * 作用中的網路本身帶得出 Wi-Fi／乙太網路／行動數據就照它；Android 9 起系統會把 VPN 底層的傳輸
 * 一起標上，大多數情況走這條。只有 VPN 把底層藏起來（作用中只剩 VPN）時，才看其他連著網際網路的
 * 網路：Wi-Fi 或乙太網路在就算它們（VPN 通常優先走這兩種），否則有行動數據就算行動數據——
 * 不這樣判的話，行動數據 + 這類 VPN 會被當成 OTHER，行動數據降畫質就不會生效。
 */
internal fun resolveTransport(
    active: NetworkTransport,
    isVpn: Boolean,
    underlying: List<NetworkTransport>,
): NetworkTransport {
    if (!isVpn || active != NetworkTransport.OTHER) return active
    return when {
        NetworkTransport.WIFI in underlying -> NetworkTransport.WIFI
        NetworkTransport.ETHERNET in underlying -> NetworkTransport.ETHERNET
        NetworkTransport.CELLULAR in underlying -> NetworkTransport.CELLULAR
        else -> NetworkTransport.OTHER
    }
}
