package com.dylan.remotepad.core.net.host

import com.dylan.remotepad.core.session.ConsoleNetworkObservation

/**
 * 一台主機所在網路的兩份觀察：從家裡量的（[home]）與打洞時主機自己回報的（[console]）。
 *
 * 兩份來源互補：手機在家時能直接量路由器（UPnP、STUN），但只有在家才量得到；
 * 主機的打洞候選位址每次遠端連線都拿得到，但只看得到主機那一側的結果，看不到原因。
 * 判讀規則在 [HostReachabilityEvaluator]。
 */
data class HostNetworkProfile(
    val home: HomeNetworkSnapshot?,
    val console: ConsoleNetworkObservation?,
)

/**
 * 手機與主機在同一個區網時量到的家用網路（[HostNetworkProfiler.measureHome]）。
 *
 * @param publicIpv4 STUN 問到的公網 IPv4；VPN 擋著量不到時為 null
 * @param symmetric 是否對稱 NAT；樣本不足為 null
 * @param randomAllocation 埠分配是否隨機；判不出來為 null
 * @param cgnatByStun STUN 看到的公網位址落在 100.64.0.0/10（電信商 CGNAT 的共享位址段）
 * @param upnpAvailable 路由器 UPnP 有沒有作用；這次沒探到（逾時）為 null
 * @param upnpExternalIp 路由器自己回報的 WAN 位址；拿不到為 null
 * @param upnpBehindAnotherNat UPnP 探索回報路由器的 WAN 是保留位址（`igd_status == 2`）。
 *   這種情況下 miniupnpc 不會去查 WAN IP，[upnpExternalIp] 一定是空的，只能靠這個旗標知道上面還有一層 NAT
 */
data class HomeNetworkSnapshot(
    val measuredAtMillis: Long,
    val publicIpv4: String?,
    val symmetric: Boolean?,
    val randomAllocation: Boolean?,
    val cgnatByStun: Boolean,
    val upnpAvailable: Boolean?,
    val upnpExternalIp: String?,
    val upnpBehindAnotherNat: Boolean? = null,
)
