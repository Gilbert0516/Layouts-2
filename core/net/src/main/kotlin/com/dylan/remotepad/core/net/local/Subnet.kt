package com.dylan.remotepad.core.net.local

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.net.Inet4Address

/** 手機這一端的 IPv4 位址與網段長度（01 §4.5 第二列）。 */
data class Ipv4Interface(
    val address: String,
    /** CIDR prefix，家用網路多半是 24。 */
    val prefixLength: Int,
)

/** IPv4 點分十進位轉成 32 位元整數；格式不對時回 null。純函式，可單測。 */
fun ipv4ToInt(address: String): Int? {
    val parts = address.trim().split('.')
    if (parts.size != IPV4_PARTS) return null
    var value = 0
    for (part in parts) {
        if (part.isEmpty() || part.length > MAX_PART_DIGITS) return null
        if (part.any { !it.isDigit() }) return null
        val octet = part.toIntOrNull() ?: return null
        if (octet !in 0..MAX_OCTET) return null
        value = (value shl Byte.SIZE_BITS) or octet
    }
    return value
}

/**
 * 兩個 IPv4 位址是否落在同一個網段。純函式，可單測。
 *
 * @param local 手機位址。
 * @param prefix 手機這一端的 CIDR prefix（0 到 32）。
 * @param host 主機位址。
 * @return prefix 超出範圍或任一位址解析不了時回 false（判不出來就當作不同網段，寧可多提醒）。
 */
fun sameSubnet(local: String, prefix: Int, host: String): Boolean {
    if (prefix !in 0..IPV4_BITS) return false
    val localValue = ipv4ToInt(local) ?: return false
    val hostValue = ipv4ToInt(host) ?: return false
    if (prefix == 0) return true
    val mask = -1 shl (IPV4_BITS - prefix)
    return (localValue and mask) == (hostValue and mask)
}

/**
 * 讀目前連線的 IPv4 位址與網段長度；沒有 IPv4（IPv6-only）或讀不到時回 null。
 * 只取真正可路由的位址，跳過 loopback 與 169.254 link-local。
 */
fun currentIpv4(context: Context): Ipv4Interface? = runCatching {
    val manager = context.getSystemService(ConnectivityManager::class.java) ?: return@runCatching null
    val network = manager.activeNetwork ?: return@runCatching null
    val properties = manager.getLinkProperties(network) ?: return@runCatching null
    properties.linkAddresses
        .asSequence()
        .mapNotNull { link ->
            val address = link.address as? Inet4Address ?: return@mapNotNull null
            if (address.isLoopbackAddress || address.isLinkLocalAddress) return@mapNotNull null
            val text = address.hostAddress ?: return@mapNotNull null
            Ipv4Interface(text, link.prefixLength)
        }
        .firstOrNull()
}.getOrNull()

/**
 * 手機現在是不是跟 [hostAddress] 在同一個區網。
 *
 * 跟 [currentIpv4] 的差別是**看所有非 VPN 的網路**，不只預設網路：VPN 開著時預設網路的位址是隧道位址
 * （Tailscale 是 100.64/10），拿它比對一定是「不同網段」，可是手機其實就站在家裡的 Wi-Fi 上。
 *
 * @return true／false；手機一個 IPv4 都讀不到、或 [hostAddress] 不是 IPv4 時回 null（判斷不出來）
 */
fun onSameLan(context: Context, hostAddress: String): Boolean? = runCatching {
    if (ipv4ToInt(hostAddress) == null) return@runCatching null
    val manager = context.getSystemService(ConnectivityManager::class.java) ?: return@runCatching null
    @Suppress("DEPRECATION") // allNetworks 在 API 31 標為淘汰，但沒有不需要註冊回呼的同步替代
    val networks = (listOfNotNull(manager.activeNetwork) + manager.allNetworks).distinct()
    val locals = networks
        .filter { network ->
            manager.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) != true
        }
        .flatMap { network -> manager.getLinkProperties(network)?.linkAddresses.orEmpty() }
        .mapNotNull { link ->
            val address = link.address as? Inet4Address ?: return@mapNotNull null
            if (address.isLoopbackAddress || address.isLinkLocalAddress) return@mapNotNull null
            address.hostAddress?.let { Ipv4Interface(it, link.prefixLength) }
        }
    if (locals.isEmpty()) return@runCatching null
    locals.any { sameSubnet(it.address, it.prefixLength, hostAddress) }
}.getOrNull()

/**
 * 手機是不是**確定**站在主機的區網上。純函式，可單測。
 *
 * 給「對手機現在這個網路下指令」的動作用：在家量路由器（UPnP、STUN）、在路由器上開埠或撤埠。
 * 這類動作做錯地方的代價是把咖啡店的路由器記到家裡那台主機名下，或在別人的路由器上開洞，
 * 所以判不出來一律當作「不在」。
 *
 * 只比網段不夠：192.168.1.0/24 幾乎是所有家用與店家路由器的出廠預設，咖啡店跟家裡同網段是常態。
 * 必須主機本身在區網回了探索（以 host id 對上），才算數。
 *
 * VPN 開著時連「探索得到」也不夠：Tailscale 子網路由之類的 VPN 能把單播探索送進家裡，
 * 主機照樣會回，人卻在外面。廣播過不了三層路由，所以 VPN 開著時只認廣播找到的；
 * 再加上實體網路（[onSameLan]）也要同網段，擋住少數會轉送廣播的二層 VPN。
 * 全域 VPN 會把廣播也吃進隧道，這時在家也判不成立——寧可這次不量，不能量錯。
 *
 * @param hostDiscovered 這一輪探索有沒有收到這台主機（host id 對上）的回應
 * @param viaBroadcast 那個回應是不是廣播探索收到的（不是對已知位址單播）
 * @param vpnActive 行程的預設網路是不是 VPN
 * @param sameLan 手機與主機是否同網段；VPN 開著時要給只看實體網路的 [onSameLan]，null＝判斷不出來
 */
fun confirmedOnHostLan(
    hostDiscovered: Boolean,
    viaBroadcast: Boolean,
    vpnActive: Boolean,
    sameLan: Boolean?,
): Boolean = hostDiscovered && sameLan == true && (!vpnActive || viaBroadcast)

private const val IPV4_PARTS = 4
private const val IPV4_BITS = 32
private const val MAX_OCTET = 255
private const val MAX_PART_DIGITS = 3
