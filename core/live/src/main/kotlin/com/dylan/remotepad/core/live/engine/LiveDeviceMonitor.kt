package com.dylan.remotepad.core.live.engine

import android.content.Context
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import androidx.annotation.RequiresApi
import com.dylan.remotepad.core.live.api.ThermalLevel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.Executor
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 引擎要問系統的幾件事（docs/28 §5.5、§8.2、§4.2 第三步），收在介面後面讓狀態機能在 JVM 上測。
 *
 * 全部是便宜的同步查詢，引擎每秒在自己的執行緒上問一次；只有來電是推播式的。
 */
interface LiveDeviceMonitor {

    /** 系統熱狀態；API 29 以前沒有這個 API，回 null（降級改看編碼幀率）。 */
    fun thermal(): ThermalLevel?

    fun battery(): BatteryInfo

    fun network(): NetworkInfo

    /** 開始聽通話狀態；[onInCall] 可能在任何執行緒上呼叫。重複呼叫以最後一次為準。 */
    fun startCallWatch(onInCall: (Boolean) -> Unit)

    fun stopCallWatch()
}

data class BatteryInfo(val percent: Int?, val charging: Boolean)

/**
 * @param uplinkHintKbps `NetworkCapabilities.linkUpstreamBandwidthKbps`：系統的估計值，Wi-Fi 下多半是
 *   連結速率而不是實際上行，只能擋明顯不夠的情況（docs/28 §4.2）
 */
data class NetworkInfo(val uplinkHintKbps: Int?, val cellular: Boolean, val connected: Boolean)

/**
 * PowerManager 的熱狀態（`THERMAL_STATUS_*`）對到四級。
 *
 * NONE／LIGHT 都算正常：LIGHT 是系統開始輕度節流，還不到要我們動手的程度（docs/28 §8.2 的
 * 「回到 LIGHT 以下」指的就是這兩級）；SEVERE 起才觸發降級。
 */
internal fun thermalLevelOf(status: Int): ThermalLevel = when {
    status <= THERMAL_STATUS_LIGHT -> ThermalLevel.NORMAL
    status == THERMAL_STATUS_MODERATE -> ThermalLevel.WARM
    status == THERMAL_STATUS_SEVERE -> ThermalLevel.HOT
    else -> ThermalLevel.CRITICAL
}

/**
 * 這個 `AudioManager.mode` 要不要把直播的麥克風靜音（docs/28 §7.4 第 5 點、§5.5 來電處理）。
 *
 * 只有 MODE_IN_CALL（電信通話）算。MODE_IN_COMMUNICATION 是 VoIP（Discord、LINE、WhatsApp），
 * 主播邊播邊開著跟隊友講話是常態，觀眾本來就該聽到這一側；以前把它算進去，開著 Discord 一開播
 * 麥克風就一直是靜音。響鈴（MODE_RINGTONE）也不算：只是鈴聲，接起來才會變 IN_CALL，
 * 沒接的話麥克風被關掉反而莫名其妙。
 */
internal fun mutesLiveMic(mode: Int): Boolean = mode == AudioManager.MODE_IN_CALL

// 跟 PowerManager.THERMAL_STATUS_* 同值；寫成常數是為了讓 [thermalLevelOf] 在 JVM 測試裡也能跑
private const val THERMAL_STATUS_LIGHT = 1
private const val THERMAL_STATUS_MODERATE = 2
private const val THERMAL_STATUS_SEVERE = 3

/** 正式環境的實作。 */
@Singleton
internal class AndroidLiveDeviceMonitor @Inject constructor(
    @ApplicationContext private val context: Context,
) : LiveDeviceMonitor {

    private val power = context.getSystemService(PowerManager::class.java)
    private val batteryManager = context.getSystemService(BatteryManager::class.java)
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val audio = context.getSystemService(AudioManager::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())

    private var callListener: Any? = null
    private var pollRunnable: Runnable? = null

    override fun thermal(): ThermalLevel? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val pm = power ?: return null
        return thermalLevelOf(pm.currentThermalStatus)
    }

    override fun battery(): BatteryInfo {
        val bm = batteryManager ?: return BatteryInfo(percent = null, charging = false)
        val percent = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).takeIf { it in 0..100 }
        return BatteryInfo(percent = percent, charging = bm.isCharging)
    }

    override fun network(): NetworkInfo {
        val cm = connectivity ?: return NetworkInfo(uplinkHintKbps = null, cellular = false, connected = false)
        val caps = try {
            cm.activeNetwork?.let { cm.getNetworkCapabilities(it) }
        } catch (_: SecurityException) {
            null
        } ?: return NetworkInfo(uplinkHintKbps = null, cellular = false, connected = false)
        return NetworkInfo(
            uplinkHintKbps = caps.linkUpstreamBandwidthKbps.takeIf { it > 0 },
            cellular = caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR),
            connected = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
        )
    }

    override fun startCallWatch(onInCall: (Boolean) -> Unit) {
        stopCallWatch()
        val am = audio ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            callListener = registerModeListener(am, onInCall)
            onInCall(inCall(am.mode))
            return
        }
        // API 31 以前沒有 mode 變化的回呼。TelephonyManager 的通話狀態要 READ_PHONE_STATE，
        // 為了一個靜音功能多要一個權限不划算，所以每秒看一次 AudioManager.mode。
        var last: Boolean? = null
        val poll = object : Runnable {
            override fun run() {
                val now = inCall(am.mode)
                if (now != last) {
                    last = now
                    onInCall(now)
                }
                mainHandler.postDelayed(this, CALL_POLL_MS)
            }
        }
        pollRunnable = poll
        mainHandler.post(poll)
    }

    override fun stopCallWatch() {
        pollRunnable?.let { mainHandler.removeCallbacks(it) }
        pollRunnable = null
        val listener = callListener ?: return
        callListener = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            audio?.removeOnModeChangedListener(listener as AudioManager.OnModeChangedListener)
        }
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun registerModeListener(am: AudioManager, onInCall: (Boolean) -> Unit): Any {
        val listener = AudioManager.OnModeChangedListener { mode -> onInCall(inCall(mode)) }
        am.addOnModeChangedListener(Executor { it.run() }, listener)
        return listener
    }

    private fun inCall(mode: Int): Boolean = mutesLiveMic(mode)

    private companion object {
        const val CALL_POLL_MS = 1_000L
    }
}
