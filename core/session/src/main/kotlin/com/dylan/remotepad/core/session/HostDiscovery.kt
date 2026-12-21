package com.dylan.remotepad.core.session

import com.dylan.remotepad.core.session.jni.ChiakiNative
import com.dylan.remotepad.core.session.jni.CreateResult
import com.dylan.remotepad.core.session.jni.NativeDiscoveredHost
import com.dylan.remotepad.core.session.jni.NativeDiscoveryCallback
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn

/**
 * 區域網路主機探索。
 *
 * 每次 collect 建立一個原生探索服務，取消 collect 時釋放。native 回呼經 channel 轉手，
 * 外部收到的每一筆都在 collector 自己的執行緒上。
 */
class HostDiscovery {

    /**
     * 持續回報目前所有已知主機。
     *
     * @param sendAddr 廣播位址；指定單一主機 IP 可做單播探測（找不到廣播回應時的退路）。
     */
    fun hosts(sendAddr: String = BROADCAST_ADDRESS): Flow<List<DiscoveredHost>> = callbackFlow {
        val callback = object : NativeDiscoveryCallback {
            override fun onHostsUpdated(hosts: Array<NativeDiscoveredHost>) {
                trySend(hosts.map { it.toPublic() })
            }
        }
        val result = CreateResult()
        ChiakiNative.discoveryServiceCreate(result, HOSTS_MAX, HOST_DROP_PINGS, PING_MS, sendAddr, callback)
        val ptr = result.ptr
        if (ptr == 0L) {
            close(ChiakiException.of(result.errorCode))
            return@callbackFlow
        }
        awaitClose { ChiakiNative.discoveryServiceFree(ptr) }
    }.conflate().flowOn(Dispatchers.IO)

    companion object {
        const val BROADCAST_ADDRESS: String = "255.255.255.255"
        private const val HOSTS_MAX = 16
        private const val HOST_DROP_PINGS = 3L
        private const val PING_MS = 500L
    }
}
