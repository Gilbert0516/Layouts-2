package com.dylan.remotepad.live

import android.app.Notification
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * 熄屏與背景直播的前景服務（docs/28 §7.8、L9）。
 *
 * 它本身不做直播：直播引擎是 app 單例、主機會話在串流頁的 ViewModel 裡，Activity 停掉之後兩者都還在
 * （串流頁 `ON_STOP` 不關會話）。缺的只是「行程不被收、CPU 不睡、系統不把麥克風與鏡頭收走」，
 * 這個服務就只負責這三件事加一則常駐通知。何時起、何時停、帶哪些類型全由 [LiveBackgroundCoordinator] 決定。
 *
 * - wake lock 只在**螢幕關著**時拿：亮屏時 CPU 本來就醒著；Play 的 Android vitals 會把前景服務期間的
 *   partial wake lock 都算進「過度喚醒」（24 小時累計 2 小時），能不拿就不拿。
 * - Wi‑Fi lock 只在 API 33 以下拿 `WIFI_MODE_FULL_HIGH_PERF`：API 34 起它被換成 LOW_LATENCY，
 *   而 LOW_LATENCY 在熄屏或 app 不在前景時根本不生效，拿了也沒用。
 */
@AndroidEntryPoint
class LiveBackgroundService : Service() {

    @Inject
    lateinit var coordinator: LiveBackgroundCoordinator

    private var inForeground = false
    private var appliedTypes: Set<FgsType> = emptySet()
    private var lastContent: LiveNotificationContent? = null

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var screenReceiver: BroadcastReceiver? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_END) {
            // 通知上的「結束直播」。服務本來就在前景，這裡不必再 startForeground；
            // 萬一是殘留的通知把一個沒在跑的服務叫起來，協調器會讓它直接收掉
            coordinator.onEndRequested(this, inForeground)
        } else {
            coordinator.onServiceStarted(this)
        }
        // 行程被收掉時不要自己復活：主機會話、合成器都跟著行程沒了，復活也只有一則空通知
        return START_NOT_STICKY
    }

    /**
     * 進前景。帶的類型被拒（權限剛被拔、OEM 的怪規則）時退一步只帶 `connectedDevice` 再試，
     * 起碼直播不會因為熄屏而斷；鏡頭或麥克風在背景會被系統收走，回前景時協調器再補。
     *
     * @return 實際生效的類型；兩次都失敗回 null（呼叫端要 [stopNow]）
     */
    internal fun enterForeground(types: Set<FgsType>): Set<FgsType>? {
        val attempts = linkedSetOf(types, types.filterTo(linkedSetOf()) { it == FgsType.CONNECTED_DEVICE })
        for (attempt in attempts) {
            try {
                ServiceCompat.startForeground(this, LiveNotifications.NOTIFICATION_ID, notification(), mask(attempt))
                inForeground = true
                appliedTypes = attempt
                acquireLocks()
                return attempt
            } catch (e: Exception) {
                // SecurityException（類型的權限不在）、ForegroundServiceStartNotAllowedException（不可見時起）等
                Log.w(TAG, "startForeground with ${attempt.size} types failed: ${e.javaClass.simpleName}")
            }
        }
        return null
    }

    /** 可見時換類型（開播後才開鏡頭或麥克風）。失敗時保留原本的類型並回 null。 */
    internal fun updateTypes(types: Set<FgsType>): Set<FgsType>? {
        if (!inForeground) return null
        return try {
            ServiceCompat.startForeground(this, LiveNotifications.NOTIFICATION_ID, notification(), mask(types))
            appliedTypes = types
            types
        } catch (e: Exception) {
            Log.w(TAG, "foreground type update failed: ${e.javaClass.simpleName}")
            null
        }
    }

    internal val currentTypes: Set<FgsType> get() = appliedTypes

    /** @param force 內容沒變也重發（剛拿到通知權限時） */
    internal fun updateNotification(content: LiveNotificationContent?, force: Boolean = false) {
        if (content == lastContent && !force) return
        lastContent = content
        if (!inForeground) return
        val manager = NotificationManagerCompat.from(this)
        // Android 13+ 沒有通知權限時 notify 什麼都不會顯示；服務照跑
        if (!manager.areNotificationsEnabled()) return
        try {
            manager.notify(LiveNotifications.NOTIFICATION_ID, notification())
        } catch (e: SecurityException) {
            Log.w(TAG, "notification update denied")
        }
    }

    /** 拿掉通知並停掉服務；onDestroy 會放鎖、回報協調器。 */
    internal fun stopNow() {
        if (inForeground) ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        inForeground = false
        stopSelf()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // 使用者從最近使用把 app 滑掉：意思是不玩了。不結束的話引擎會推「馬上回來」直到主機逾時
        coordinator.onTaskRemoved()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        releaseLocks()
        inForeground = false
        coordinator.onServiceDestroyed(this)
        super.onDestroy()
    }

    private fun notification(): Notification {
        LiveNotifications.ensureChannel(this)
        return LiveNotifications.build(this, lastContent)
    }

    // ---- 鎖 ----

    private fun acquireLocks() {
        if (screenReceiver == null) {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context?, intent: Intent?) {
                    when (intent?.action) {
                        Intent.ACTION_SCREEN_OFF -> holdWakeLock(true)
                        Intent.ACTION_SCREEN_ON -> holdWakeLock(false)
                    }
                }
            }
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
            }
            // 系統廣播：NOT_EXPORTED 照樣收得到
            ContextCompat.registerReceiver(this, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            screenReceiver = receiver
        }
        val power = getSystemService(PowerManager::class.java)
        holdWakeLock(power?.isInteractive == false)
        if (wifiLock == null && Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val wifi = applicationContext.getSystemService(WifiManager::class.java)
            wifiLock = runCatching {
                @Suppress("DEPRECATION")
                wifi?.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, WIFI_LOCK_TAG)?.apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }.getOrNull()
        }
    }

    private fun holdWakeLock(hold: Boolean) {
        if (hold) {
            val lock = wakeLock ?: getSystemService(PowerManager::class.java)
                ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG)
                ?.apply { setReferenceCounted(false) }
                ?.also { wakeLock = it }
            // 逾時是保險：服務萬一沒走到 onDestroy（行程被殺時本來就會放），鎖也不會一直掛著
            lock?.let { runCatching { it.acquire(WAKE_LOCK_TIMEOUT_MS) } }
        } else {
            wakeLock?.let { if (it.isHeld) runCatching { it.release() } }
        }
    }

    private fun releaseLocks() {
        screenReceiver?.let { runCatching { unregisterReceiver(it) } }
        screenReceiver = null
        holdWakeLock(false)
        wakeLock = null
        wifiLock?.let { if (it.isHeld) runCatching { it.release() } }
        wifiLock = null
    }

    companion object {
        private const val TAG = "RemotePadLiveFgs"
        private const val ACTION_START = "com.dylan.remotepad.live.action.START"
        private const val ACTION_END = "com.dylan.remotepad.live.action.END"
        private const val WAKE_LOCK_TAG = "Relaypad:live"
        private const val WIFI_LOCK_TAG = "Relaypad:live"

        /** 熄屏一次最長撐多久。一場熄屏直播超過這麼久，下一次亮屏再熄屏會重新拿。 */
        private const val WAKE_LOCK_TIMEOUT_MS = 8 * 60 * 60_000L

        internal fun startIntent(context: Context): Intent =
            Intent(context, LiveBackgroundService::class.java).setAction(ACTION_START)

        internal fun endIntent(context: Context): Intent =
            Intent(context, LiveBackgroundService::class.java).setAction(ACTION_END)

        /** API 28 以下 ServiceCompat 不帶類型；camera／microphone 在 API 30 之前不會出現在集合裡（policy 已過濾）。 */
        private fun mask(types: Set<FgsType>): Int = types.fold(0) { acc, type ->
            acc or when (type) {
                FgsType.CONNECTED_DEVICE -> ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
                FgsType.MICROPHONE -> ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                FgsType.CAMERA -> ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            }
        }
    }
}
