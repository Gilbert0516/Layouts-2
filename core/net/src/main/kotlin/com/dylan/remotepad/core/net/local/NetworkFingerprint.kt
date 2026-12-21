package com.dylan.remotepad.core.net.local

import android.content.Context
import android.net.ConnectivityManager
import java.net.Inet4Address
import java.security.MessageDigest

/**
 * 「現在連的是哪一個網路」的識別字串，給每個網路一份的快取當 key
 * （core-session 的 `UpnpAbsenceCache`、`NatHintCache`）。
 *
 * ## 用什麼認網路
 *
 * 傳輸型態 + 預設閘道 IPv4 + 自己這張介面的 IPv4 網段。全部來自 `LinkProperties`，
 * 只要 ACCESS_NETWORK_STATE。**不用 SSID／BSSID**：Android 8.1 起讀它們要定位權限，
 * 為了一個快取 key 去要定位權限不值得，而且會被使用者誤會。
 *
 * 會認錯的情況：兩個不同地方的路由器剛好都是 192.168.1.1／24（很常見）。後果只是
 * 「在朋友家沿用了自己家的 UPnP 結論」——跳過一次 UPnP，打洞失敗時記錄會被清掉，
 * 下一次就重新探索。為了這個再加定位權限不划算。
 *
 * ## 為什麼雜湊
 *
 * 結果會被寫進 SharedPreferences（UPnP 負面快取要跨重開機）。存的是雜湊前 16 個十六進位字元，
 * 不在磁碟上留下使用者去過哪些網段的明文紀錄。
 */
object NetworkFingerprint {

    /**
     * 組出識別字串；閘道與網段都拿不到時回 null（認不出來就不要快取）。
     *
     * @param transport 小寫的傳輸型態名稱，例如 `wifi`、`cellular`、`vpn`
     */
    fun build(transport: String, gatewayIpv4: String?, ipv4Network: String?): String? {
        if (transport.isBlank()) return null
        if (gatewayIpv4.isNullOrBlank() && ipv4Network.isNullOrBlank()) return null
        val raw = "$transport|${gatewayIpv4.orEmpty()}|${ipv4Network.orEmpty()}"
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        return digest.take(8).joinToString("") { "%02x".format(it) }
    }

    /**
     * IPv4 位址 + 前綴長度 → 網段字串（`192.168.31.0/24`）。
     *
     * 用網段而不是自己的位址：DHCP 每次給的位址可能不同，同一個網路要得到同一個 key。
     */
    fun ipv4Network(address: ByteArray, prefixLength: Int): String? {
        if (address.size != 4 || prefixLength !in 0..32) return null
        val value = address.fold(0L) { acc, byte -> (acc shl 8) or (byte.toLong() and 0xFF) }
        val mask = if (prefixLength == 0) 0L else (0xFFFFFFFFL shl (32 - prefixLength)) and 0xFFFFFFFFL
        val network = value and mask
        val octets = (3 downTo 0).map { shift -> (network shr (shift * 8)) and 0xFF }
        return octets.joinToString(".") + "/$prefixLength"
    }

    /** 讀目前的預設網路；沒有網路、沒有權限、或認不出來時回 null。 */
    fun current(context: Context): String? = runCatching {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return null
        val network = manager.activeNetwork ?: return null
        val properties = manager.getLinkProperties(network) ?: return null
        val status = NetworkStatus.current(context)
        val transport = if (status.isVpn) "vpn" else status.transport.name.lowercase()
        val gateway = properties.routes
            .firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }
            ?.gateway
            ?.hostAddress
        val subnet = properties.linkAddresses
            .firstOrNull { it.address is Inet4Address }
            ?.let { ipv4Network(it.address.address, it.prefixLength) }
        build(transport, gateway, subnet)
    }.getOrNull()
}
