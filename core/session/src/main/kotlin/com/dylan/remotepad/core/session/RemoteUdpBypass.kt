package com.dylan.remotepad.core.session

import com.dylan.remotepad.core.session.jni.ChiakiNative
import java.util.concurrent.atomic.AtomicBoolean

/** UDP 綁回實體網路的統計（`rp_net_bypass.c`）。 */
data class UdpBypassStats(
    /** 綁定成功的 UDP socket 數。 */
    val ok: Int,
    /** 綁定失敗的 UDP socket 數（失敗的照樣能用，只是走預設路由、也就是進 VPN）。 */
    val failed: Int,
    /** 最後一次失敗的 errno；沒失敗過為 0。 */
    val lastErrno: Int,
) {
    /** 有建過 UDP socket 卻一個都沒綁上：等於這一層完全沒作用。 */
    val allFailed: Boolean get() = failed > 0 && ok == 0

    companion object {
        val NONE = UdpBypassStats(ok = 0, failed = 0, lastErrno = 0)
    }
}

/**
 * 把一次遠端連線的 [RemoteRoute] 套到原生層：UDP 要綁的實體網路（`setUdpBypassNetwork`）與
 * PSN 信令代理（`setSignalProxy`）。兩者都是**行程全域**的設定，所以用 lease 管：
 *
 * - [acquire] 每次都換一個新的世代號並把設定蓋上去；
 * - [Lease.release] 冪等，而且**只在世代號還是自己的時候**才清——舊的遠端連線晚一步收尾時，
 *   不能把新一輪剛設好的路由清掉；
 * - [clearForLocalSession] 給本地串流開始時呼叫：不管誰還握著 lease 都收回，
 *   改成套用沒有 lease 時的基底路由（[setBaseRoute]）。Tailscale 這類 VPN 上的本地串流走的
 *   正是 VPN 介面，所以基底路由預設是「不綁」；只有 debug 開關打開時才會有基底路由，
 *   讓本地串流改綁 Wi-Fi／乙太網路（UDP 之外，連往私有網段的 TCP 也一起綁，
 *   見 [RemoteRoute.bindLanTcp]）。[RemoteSession.start] 對沒有打洞會話的連線會自動呼叫一次，
 *   呼叫端多呼叫也無妨。
 *
 * [setBaseRoute] 是本地區網診斷用的常駐設定：它只在**沒有** [Lease] 生效時套用，遠端 lease
 * 結束（[Lease.release] 或 [clearForLocalSession]）之後會回到這一份。因此它不會蓋掉遠端連線
 * 自己的路由，也不會在遠端 Remote Config 要求「UDP 跟著 VPN 走」時偷綁回實體網路。
 *
 * 原生呼叫一律吞掉例外：這是「有更好」的一層，原生庫沒載入（JVM 單測）或舊版 .so 少了這幾個符號時，
 * 遠端連線照舊走，只是沒有繞開 VPN。
 */
object RemoteUdpBypass {

    private val lock = Any()
    private var generation = 0L

    /** 目前生效的世代號；0 代表沒有任何 lease 生效（已清掉）。 */
    private var activeGeneration = 0L

    /** 目前生效的 lease 路由；沒有 lease 時為 null。 */
    private var activeRoute: RemoteRoute? = null

    /**
     * 沒有 lease 生效時要套用的路由；null 代表不綁、完全照系統路由（含 VPN）。
     *
     * 目前只有 debug 的「本地區網直連」會設它（見 [setBaseRoute]）。放在行程層是刻意的：
     * 探索、喚醒與本地串流各自會建立原生 UDP socket，而原生端只有一個全域綁定。
     */
    private var baseRoute: RemoteRoute? = null

    /**
     * 一次遠端連線的路由設定。[route] 是套上去的那一份（給失敗歸因與診斷記錄）。
     *
     * 誰拿到誰負責 [release]：[HolepunchOpener] 失敗或取消時自己放；成功時跟著
     * `HolepunchOpenResult.Ready` 交給呼叫端，**遠端會話結束時**才放（串流期間 takion 還會開新的 UDP socket）。
     */
    class Lease internal constructor(
        internal val generation: Long,
        val route: RemoteRoute,
    ) : AutoCloseable {
        private val released = AtomicBoolean(false)

        val isReleased: Boolean get() = released.get()

        /** 冪等；被更新的 lease 取代之後再放也不會動到新的設定。 */
        fun release() {
            if (released.compareAndSet(false, true)) RemoteUdpBypass.releaseGeneration(generation)
        }

        override fun close() = release()
    }

    /** 套上這一次的路由並換發新的 lease；之前的 lease 隨之失效（它們的 release 不會再動設定）。 */
    fun acquire(route: RemoteRoute): Lease = synchronized(lock) {
        generation += 1
        activeGeneration = generation
        activeRoute = route
        applyRoute(route)
        Lease(generation, route)
    }

    /**
     * 設定沒有 lease 時的基底路由，或傳 null 清掉（見類別說明）。
     *
     * 有 lease 正在生效時只記下來、不動目前的原生設定：遠端連線的路由優先，lease 放掉之後
     * 才會回到這裡的 {route}。這樣 debug 開關在遠端連線期間被切換也不會半途改掉遠端的路。
     */
    fun setBaseRoute(route: RemoteRoute?) {
        synchronized(lock) {
            // 同一個值不用再碰原生層：網路回呼可能連續來好幾次，沒變就不要重設
            if (baseRoute == route) return
            baseRoute = route
            if (activeGeneration == 0L) applyRoute(route)
        }
    }

    /**
     * 本地串流開始前呼叫：收回任何 lease（含遠端連線留下的 UDP 綁定與信令代理），
     * 改套用基底路由；沒有基底路由時就是完全清掉（見類別說明）。
     */
    fun clearForLocalSession() {
        synchronized(lock) {
            activeGeneration = 0L
            activeRoute = null
            applyRoute(baseRoute)
        }
    }

    /**
     * 目前實際套用的路由：有 lease 就是 lease 的那一份，沒有就是基底路由。
     *
     * 給診斷與單元測試讀；原生層沒載入時仍然會回設定值，因為這是 Kotlin 這一側的狀態。
     */
    fun currentRoute(): RemoteRoute? = synchronized(lock) { activeRoute ?: baseRoute }

    /**
     * 目前（或最後一輪）的綁定統計。打開綁定時原生端會歸零，關掉時保留，
     * 所以 lease 放掉之後讀到的仍是最後那一輪的數字。讀不到回 [UdpBypassStats.NONE]。
     */
    fun stats(): UdpBypassStats = try {
        val values = ChiakiNative.udpBypassStats()
        if (values.size >= 3) UdpBypassStats(values[0], values[1], values[2]) else UdpBypassStats.NONE
    } catch (t: Throwable) {
        UdpBypassStats.NONE
    }

    /** 這個 lease 是不是目前生效的那一個（被新的 acquire 取代、或被清掉之後就不是）。 */
    fun isActive(lease: Lease): Boolean = synchronized(lock) {
        !lease.isReleased && activeGeneration == lease.generation
    }

    private fun releaseGeneration(generation: Long) {
        synchronized(lock) {
            if (activeGeneration != generation) return
            activeGeneration = 0L
            activeRoute = null
            applyRoute(baseRoute)
        }
    }

    /** 呼叫端須持 [lock]，確保兩個原生設定的先後順序與世代號一致。 */
    private fun applyRoute(route: RemoteRoute?) {
        apply(
            route?.bypassNetworkHandle ?: 0L,
            route?.bypassInterface,
            route?.signalProxy?.curlUrl(),
            route?.bindLanTcp ?: false,
        )
    }

    /** 呼叫端須持 [lock]，確保幾個原生設定的先後順序與世代號一致。 */
    private fun apply(handle: Long, ifName: String?, proxy: String?, lanTcp: Boolean) {
        // 先設旗標再設網路：旗標只在有網路時才有作用，順序反過來會有一小段「網路換了、旗標還是舊的」
        try {
            ChiakiNative.setLanTcpBypass(lanTcp)
        } catch (t: Throwable) {
            // 見類別說明：原生層缺席時退回「不繞開」
        }
        try {
            ChiakiNative.setUdpBypassNetwork(handle, ifName)
        } catch (t: Throwable) {
            // 見類別說明：原生層缺席時退回「不繞開」
        }
        try {
            ChiakiNative.setSignalProxy(proxy)
        } catch (t: Throwable) {
            // 同上
        }
    }
}
