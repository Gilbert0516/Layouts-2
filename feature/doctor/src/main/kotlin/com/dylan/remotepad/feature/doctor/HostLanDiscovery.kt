package com.dylan.remotepad.feature.doctor

import android.content.Context
import com.dylan.remotepad.core.data.repo.StoredHostSummary
import com.dylan.remotepad.core.net.local.NetworkStatus
import com.dylan.remotepad.core.net.local.confirmedOnHostLan
import com.dylan.remotepad.core.net.local.current
import com.dylan.remotepad.core.net.local.onSameLan
import com.dylan.remotepad.core.session.DiscoveredHost
import com.dylan.remotepad.core.session.HostDiscovery
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 一次區網探索看到的主機。
 *
 * @param viaBroadcast 是廣播探索收到的（不是對已知位址單播）。廣播過不了三層路由，
 *   所以 VPN 開著時只有它能證明手機真的站在主機的區網上（見 `confirmedOnHostLan`）
 */
internal data class LanSighting(val host: DiscoveredHost, val viaBroadcast: Boolean)

/** 探索的等待上限；跟醫生第 3、4 項一直以來用的值相同。 */
internal const val LAN_DISCOVERY_TIMEOUT_MS = 3_000L

/**
 * 廣播與單播（對主機最後已知位址）同時探索，回第一個對上的。
 *
 * 只要單播就夠的時候（[needBroadcast] 為 false）誰先到用誰；要廣播的時候單播的結果先記著，
 * 等到逾時廣播都沒回才拿來用——主機狀態那一項照樣有答案，只是不能拿它證明「在家」。
 *
 * 每個來源各是一個原生探索服務、各綁一個本地埠，彼此不干擾（首頁也是這樣併行）。
 * 任一來源開不起來只是少一個來源，不讓整次探索失敗。
 */
internal suspend fun findOnLan(
    target: StoredHostSummary,
    needBroadcast: Boolean,
    timeoutMs: Long = LAN_DISCOVERY_TIMEOUT_MS,
): LanSighting? {
    val discovery = HostDiscovery()
    val unicastAddress = target.lastAddress?.takeIf { it.isNotBlank() }
    val sources = buildList<Flow<Pair<List<DiscoveredHost>, Boolean>>> {
        add(discovery.hosts().catch { }.map { it to true })
        if (unicastAddress != null) add(discovery.hosts(unicastAddress).catch { }.map { it to false })
    }
    var unicastHit: DiscoveredHost? = null
    val decided = withTimeoutOrNull(timeoutMs) {
        merge(*sources.toTypedArray())
            .mapNotNull { (found, viaBroadcast) ->
                val hit = found.firstOrNull { it.matches(target) } ?: return@mapNotNull null
                when {
                    viaBroadcast -> LanSighting(hit, viaBroadcast = true)
                    needBroadcast -> {
                        unicastHit = hit
                        null
                    }
                    else -> LanSighting(hit, viaBroadcast = false)
                }
            }
            .firstOrNull()
    }
    return decided ?: unicastHit?.let { LanSighting(it, viaBroadcast = false) }
}

/** 有 host id 比 host id；探索回應沒帶 id 時才退回比位址。 */
internal fun DiscoveredHost.matches(target: StoredHostSummary): Boolean =
    (!hostId.isNullOrBlank() && hostId == target.hostId) ||
        (hostId.isNullOrBlank() && address.isNotBlank() && address == target.lastAddress)

/**
 * 手機現在是不是確定站在 [target] 的區網上：探索一次，再交給 `confirmedOnHostLan` 判。
 *
 * 給埠轉發頁用（在路由器上開埠、撤埠）；醫生自己的探索結果要給好幾項共用，在那邊組。
 * 讀網路狀態是 binder 呼叫，丟 IO。
 */
internal suspend fun checkOnHostLan(context: Context, target: StoredHostSummary): Boolean {
    val vpnActive = withContext(Dispatchers.IO) {
        runCatching { NetworkStatus.current(context).isVpn }.getOrDefault(true)
    }
    val sighting = findOnLan(target, needBroadcast = vpnActive) ?: return false
    val address = sighting.host.address.takeIf { it.isNotBlank() } ?: return false
    val sameLan = withContext(Dispatchers.IO) { runCatching { onSameLan(context, address) }.getOrNull() }
    return confirmedOnHostLan(
        hostDiscovered = true,
        viaBroadcast = sighting.viaBroadcast,
        vpnActive = vpnActive,
        sameLan = sameLan,
    )
}
