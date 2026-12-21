package com.dylan.remotepad.core.net.local

import android.content.Context
import android.net.ConnectivityManager

/**
 * 系統回報的鏈路能力（01 §4.5「上下行頻寬粗估」）。
 *
 * 這不是實測值，是 `NetworkCapabilities` 給的鏈路上限估計，文案一律標「estimate」。
 * 系統不回報時為 null。
 */
data class LinkBandwidth(
    val downstreamKbps: Int?,
    val upstreamKbps: Int?,
) {
    val downstreamMbps: Double? get() = downstreamKbps?.let(::kbpsToMbps)
    val upstreamMbps: Double? get() = upstreamKbps?.let(::kbpsToMbps)

    /** 兩個方向都沒有數字。 */
    val isUnknown: Boolean get() = downstreamKbps == null && upstreamKbps == null

    companion object {
        val Unknown: LinkBandwidth = LinkBandwidth(null, null)
    }
}

/** kbps 轉 Mbps。純函式，可單測。 */
fun kbpsToMbps(kbps: Int): Double = kbps / KBPS_PER_MBPS

/** 讀目前網路的上下行鏈路估計；讀不到或系統回 0 時為 null。 */
fun currentLinkBandwidth(context: Context): LinkBandwidth = runCatching {
    val manager = context.getSystemService(ConnectivityManager::class.java)
        ?: return@runCatching LinkBandwidth.Unknown
    val network = manager.activeNetwork ?: return@runCatching LinkBandwidth.Unknown
    val capabilities = manager.getNetworkCapabilities(network)
        ?: return@runCatching LinkBandwidth.Unknown
    LinkBandwidth(
        downstreamKbps = capabilities.linkDownstreamBandwidthKbps.takeIf { it > 0 },
        upstreamKbps = capabilities.linkUpstreamBandwidthKbps.takeIf { it > 0 },
    )
}.getOrDefault(LinkBandwidth.Unknown)

private const val KBPS_PER_MBPS = 1000.0
