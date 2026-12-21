package com.dylan.remotepad.core.net.route

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import com.dylan.remotepad.core.data.prefs.NetworkPreferences
import com.dylan.remotepad.core.session.RemoteUdpBypass
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * debug 的「本地區網直連（跳過 VPN）」開關 → 原生基底路由（[RemoteUdpBypass.setBaseRoute]）。
 *
 * 為什麼要有一個常駐協調者：探索、喚醒、配對與本地串流是在不同頁面、不同時間建立原生 socket 的，
 * 而原生端只有一個全域綁定。與其在每個入口各接一次（早晚漏一個），這裡在 app 啟動時就讀一次
 * 設定，之後跟著設定變更與預設網路變更（開關 VPN、換 Wi-Fi）重算。
 *
 * 這個類別自己在 debug 包才會被啟動（見 `RemotePadApplication`）；release 包沒有入口，
 * 偏好也預設關，`RemoteUdpBypass` 的基底路由維持 null，等於沒有這一層。
 */
@Singleton
class LocalLanBypassCoordinator @Inject constructor(
    @ApplicationContext private val context: Context,
    private val resolver: RemoteRouteResolver,
    private val preferences: NetworkPreferences,
) {

    private val refreshLock = Mutex()

    @Volatile
    private var started = false

    /**
     * 開始監聽。重複呼叫沒有副作用。
     *
     * @param scope 行程層的 scope；這個監聽要活到行程結束
     */
    fun start(scope: CoroutineScope) {
        if (started) return
        started = true

        val manager = runCatching { context.getSystemService(ConnectivityManager::class.java) }.getOrNull()
        if (manager != null) {
            // VPN 連上／斷開會換預設網路，這時要重算綁哪個實體網路
            runCatching { manager.registerDefaultNetworkCallback(refreshCallback(scope)) }
            // VPN 一直開著時預設網路不會變，底下的 Wi-Fi 才連上或換了一個都收不到上面那個回呼，
            // 基底路由會停在 null 或舊的 handle，所以實體網路自己的來去也要聽
            runCatching {
                val physical = NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
                    .build()
                manager.registerNetworkCallback(physical, refreshCallback(scope))
            }
        }

        // 第一次 collect 會先送目前值：開關開著的話，啟動後很快就有基底路由
        scope.launch {
            preferences.debugLocalLanBypass.collect { refresh() }
        }
    }

    /** 同一個回呼物件不能註冊兩次，所以每個註冊各建一個。 */
    private fun refreshCallback(scope: CoroutineScope) = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            scope.launch { refresh() }
        }

        override fun onLost(network: Network) {
            scope.launch { refresh() }
        }
    }

    /**
     * 重算一次並套用。序列化執行，避免兩個來源（偏好變更、網路回呼）同時讀到不同步的狀態。
     */
    suspend fun refresh() {
        refreshLock.withLock {
            RemoteUdpBypass.setBaseRoute(resolver.localLanBypassRoute())
        }
    }
}
