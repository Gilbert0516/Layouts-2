package com.dylan.remotepad.live

import android.Manifest
import android.app.Activity
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.core.content.ContextCompat
import com.dylan.remotepad.core.data.config.AppRemoteConfig
import com.dylan.remotepad.core.data.config.RemoteConfigKeys
import com.dylan.remotepad.core.live.api.LiveState
import com.dylan.remotepad.core.live.background.LiveBackgroundControl
import com.dylan.remotepad.core.live.engine.LiveEngine
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * 熄屏與背景直播的協調器（docs/28 §7.8、L9）：看直播引擎的狀態決定前景服務起不起、帶什麼類型，
 * 服務在跑時把引擎的 `backgroundAllowed` 打開，`onHostBackgrounded` 就不再倒數 15 秒結束直播。
 *
 * ## 開關關著時（預設）
 * Remote Config `live_background_enabled` 預設 false。這時這個類別每次回到前景只讀一次遠端值就結束：
 * 不碰直播引擎（不會因為它而提早建出引擎）、不讀使用者偏好、不查權限、不建通知頻道、不起服務。
 * 直播照第一版：退到背景又不在子母畫面 15 秒就結束（docs/28 §7.8 第一段）。
 *
 * ## 為什麼這樣起服務
 * camera／microphone 是 while-in-use 權限，前景服務只能在 app 可見時建（Android 14 起不可見時建會直接
 * SecurityException；Android 12 起背景根本不准起前景服務）。所以服務在**開播當下**就起（使用者剛在串流頁
 * 按了開播，一定可見），之後熄屏、切 app 時它已經在了；開播後才開鏡頭或麥克風，也趁可見時補類型。
 * 規則本身在 [LiveBackgroundPolicy]，這裡只是把 Android 的狀態餵進去、把決定做出來。
 *
 * 全部在主執行緒。
 */
@Singleton
class LiveBackgroundCoordinator @Inject constructor(
    @ApplicationContext private val context: Context,
    private val remoteConfig: AppRemoteConfig,
    private val engineProvider: dagger.Lazy<LiveEngine>,
) : LiveBackgroundControl {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val prefs by lazy { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }

    private val _available = MutableStateFlow(false)
    override val available: StateFlow<Boolean> = _available.asStateFlow()

    // 偏好檔等畫面或功能真的要用時才讀：開關關著的人啟動時一個 I/O 都不多
    private val userEnabledFlow by lazy { MutableStateFlow(prefs.getBoolean(KEY_USER_ENABLED, false)) }
    override val userEnabled: StateFlow<Boolean> get() = userEnabledFlow

    private val _needsNotificationPermission = MutableStateFlow(false)
    override val needsNotificationPermission: StateFlow<Boolean> = _needsNotificationPermission.asStateFlow()

    private val _active = MutableStateFlow(false)
    override val active: StateFlow<Boolean> = _active.asStateFlow()

    private var started = false
    private var startedActivities = 0
    private var remoteEnabled = false
    private var serviceDeclaredCache: Boolean? = null

    /** 開始觀察之後才有；開關一直關著的話永遠是 null。 */
    private var engine: LiveEngine? = null
    private var observeJob: Job? = null

    private var phase = ServicePhase.STOPPED
    private var service: LiveBackgroundService? = null
    private var pendingTypes: Set<FgsType>? = null

    /** 上一次換類型被系統拒絕的那一組；回到前景（[refresh]）時清掉。 */
    private var rejectedTypes: Set<FgsType>? = null

    /** 這一場（以開播時刻區分）起服務失敗過：不要每次狀態變動都再試一次。 */
    private var currentRunKey: Long? = null
    private var failedRunKey: Long? = null

    /** 由 Application.onCreate 呼叫一次。 */
    fun start() {
        if (started) return
        started = true
        (context.applicationContext as Application).registerActivityLifecycleCallbacks(visibility)
        refresh()
    }

    // =====================================================================================
    // LiveBackgroundControl
    // =====================================================================================

    override fun setUserEnabled(enabled: Boolean) {
        if (userEnabledFlow.value == enabled) return
        prefs.edit().putBoolean(KEY_USER_ENABLED, enabled).apply()
        userEnabledFlow.value = enabled
        refresh()
    }

    override fun onNotificationPermissionResult(granted: Boolean) {
        refresh()
        // 直播中才拿到權限：通知現在才看得到，補發一次
        if (granted && phase == ServicePhase.RUNNING) service?.updateNotification(currentContent(), force = true)
    }

    // =====================================================================================
    // 服務回報（LiveBackgroundService 在主執行緒呼叫）
    // =====================================================================================

    internal fun onServiceStarted(svc: LiveBackgroundService) {
        if (phase == ServicePhase.RUNNING && service === svc) {
            evaluate()
            return
        }
        service = svc
        // startForegroundService 之後一定要 startForeground，就算這一刻已經不需要了也先進前景再收：
        // 舊版系統在服務還沒進前景就被停掉時會當成「沒呼叫 startForeground」讓 app 崩潰
        val applied = svc.enterForeground(pendingTypes ?: currentTypes())
        pendingTypes = null
        if (applied == null) {
            Log.w(TAG, "could not enter foreground; live keeps the page-bound behavior")
            failedRunKey = currentRunKey
            phase = ServicePhase.STOPPED
            svc.stopNow()
            return
        }
        phase = ServicePhase.RUNNING
        engine?.backgroundAllowed = true
        _active.value = true
        evaluate()
    }

    internal fun onServiceDestroyed(svc: LiveBackgroundService) {
        if (service !== svc && service != null) return
        service = null
        pendingTypes = null
        phase = ServicePhase.STOPPED
        engine?.backgroundAllowed = false
        _active.value = false
    }

    /** 通知上的「結束直播」。 */
    internal fun onEndRequested(svc: LiveBackgroundService, svcInForeground: Boolean) {
        engine?.end()
        // 殘留的通知把一個沒在跑的服務叫起來（理論上通知跟著服務一起消失，保險）
        if (!svcInForeground && service !== svc) svc.stopSelf()
    }

    /** 使用者從最近使用把 app 滑掉。 */
    internal fun onTaskRemoved() {
        if (phase != ServicePhase.STOPPED) engine?.end()
    }

    // =====================================================================================
    // 判斷
    // =====================================================================================

    /** 重讀遠端開關與偏好，決定要不要觀察引擎，再對一次服務。 */
    private fun refresh() {
        rejectedTypes = null
        remoteEnabled = remoteConfig.boolean(
            RemoteConfigKeys.LIVE_BACKGROUND_ENABLED,
            RemoteConfigKeys.LIVE_BACKGROUND_ENABLED_DEFAULT,
        )
        _available.value = remoteEnabled && serviceDeclared()
        val featureOn = featureOn()
        if (featureOn) startObserving() else stopObserving()
        _needsNotificationPermission.value = featureOn && LiveBackgroundPolicy.needsNotificationPermission(
            sdkInt = Build.VERSION.SDK_INT,
            featureEnabled = true,
            granted = notificationsGranted(),
        )
        evaluate()
    }

    /** 短路：遠端關著時不讀偏好檔。 */
    private fun featureOn(): Boolean = _available.value && userEnabledFlow.value

    private fun evaluate() {
        val featureOn = featureOn()
        // 開關關著、服務也沒在跑：什麼都不用算（預設路徑）
        if (!featureOn && phase == ServicePhase.STOPPED) return
        val eng = engine
        val activeState = eng?.state?.value as? LiveState.Active
        val runKey = activeState?.startedAtElapsedMs
        if (runKey != currentRunKey) {
            currentRunKey = runKey
            if (runKey == null) failedRunKey = null
        }
        val inputs = BackgroundInputs(
            remoteEnabled = remoteEnabled,
            userEnabled = featureOn,
            serviceDeclared = serviceDeclared(),
            liveActive = activeState != null,
            appVisible = startedActivities > 0,
            sdkInt = Build.VERSION.SDK_INT,
            micGranted = granted(Manifest.permission.RECORD_AUDIO),
            micWanted = eng?.wantsMicrophone?.value == true,
            cameraGranted = granted(Manifest.permission.CAMERA),
            cameraWanted = eng?.effective?.value?.camera?.enabled == true,
            startFailedThisRun = runKey != null && runKey == failedRunKey,
        )
        val currentTypes = service?.currentTypes.orEmpty()
        when (val action = LiveBackgroundPolicy.decide(inputs, phase, currentTypes)) {
            BackgroundAction.None -> Unit
            is BackgroundAction.Start -> startService(action.types)
            is BackgroundAction.UpdateTypes ->
                // 同一組被拒過就不再每次狀態變動都撞一次（例如權限剛在系統設定裡被拔），回前景時重來
                if (action.types != rejectedTypes && service?.updateTypes(action.types) == null) {
                    rejectedTypes = action.types
                }
            BackgroundAction.Stop -> stopService()
        }
        if (phase == ServicePhase.RUNNING && activeState != null) {
            service?.updateNotification(LiveNotificationContent.from(activeState))
        }
    }

    private fun startService(types: Set<FgsType>) {
        pendingTypes = types
        phase = ServicePhase.STARTING
        try {
            ContextCompat.startForegroundService(context, LiveBackgroundService.startIntent(context))
        } catch (e: Exception) {
            // ForegroundServiceStartNotAllowedException（可見性判斷剛好落在轉場中間）等：這一場不再試
            Log.w(TAG, "start foreground service failed: ${e.javaClass.simpleName}")
            pendingTypes = null
            phase = ServicePhase.STOPPED
            failedRunKey = currentRunKey
        }
    }

    private fun stopService() {
        val svc = service
        if (svc == null) {
            // 還在 STARTING：服務一起來會先進前景（避免崩潰），接著的 evaluate 會走到這裡把它收掉
            return
        }
        // 先關旗標：服務的 onDestroy 要等主執行緒下一輪，這中間退到背景也要照第一版倒數
        engine?.backgroundAllowed = false
        svc.stopNow()
    }

    private fun currentTypes(): Set<FgsType> {
        val eng = engine
        return LiveBackgroundPolicy.types(
            sdkInt = Build.VERSION.SDK_INT,
            micGranted = granted(Manifest.permission.RECORD_AUDIO),
            micWanted = eng?.wantsMicrophone?.value == true,
            cameraGranted = granted(Manifest.permission.CAMERA),
            cameraWanted = eng?.effective?.value?.camera?.enabled == true,
        )
    }

    private fun currentContent(): LiveNotificationContent? =
        (engine?.state?.value as? LiveState.Active)?.let(LiveNotificationContent::from)

    private fun startObserving() {
        if (observeJob != null) return
        val eng = engineProvider.get()
        engine = eng
        observeJob = scope.launch {
            combine(
                eng.state,
                eng.wantsMicrophone,
                eng.effective.map { it.camera.enabled }.distinctUntilChanged(),
            ) { _, _, _ -> }
                .collect { evaluate() }
        }
    }

    private fun stopObserving() {
        observeJob?.cancel()
        observeJob = null
        // engine 參考留著：服務還在跑時要靠它把 backgroundAllowed 關回去
    }

    // =====================================================================================
    // Android 狀態
    // =====================================================================================

    /**
     * manifest 裡有沒有這個服務。前景服務宣告沒過審時，發版前把服務與 FOREGROUND_SERVICE_* 權限從
     * manifest 拿掉即可，這裡會自動變 false、畫面不顯示設定，不用改程式碼。
     */
    private fun serviceDeclared(): Boolean {
        serviceDeclaredCache?.let { return it }
        val declared = try {
            context.packageManager.getServiceInfo(ComponentName(context, LiveBackgroundService::class.java), 0)
            true
        } catch (e: PackageManager.NameNotFoundException) {
            false
        }
        serviceDeclaredCache = declared
        return declared
    }

    private fun granted(permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    private fun notificationsGranted(): Boolean =
        Build.VERSION.SDK_INT < LiveBackgroundPolicy.SDK_TIRAMISU || granted(Manifest.permission.POST_NOTIFICATIONS)

    /**
     * 有沒有 Activity 在 started（含子母畫面）：前景服務只能在這時起。
     * 不引 lifecycle-process：自己數 started／stopped 就夠了，單一 Activity 的 app 也不會數錯。
     */
    private val visibility = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityStarted(activity: Activity) {
            startedActivities++
            // 回到前景時重讀遠端值與權限（使用者可能剛在系統設定裡關掉通知或鏡頭權限）
            if (startedActivities == 1) refresh() else evaluate()
        }

        override fun onActivityStopped(activity: Activity) {
            startedActivities = (startedActivities - 1).coerceAtLeast(0)
            evaluate()
        }

        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
        override fun onActivityResumed(activity: Activity) = Unit
        override fun onActivityPaused(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
        override fun onActivityDestroyed(activity: Activity) = Unit
    }

    private companion object {
        const val TAG = "RemotePadLiveBg"
        const val PREFS = "live_background"

        /**
         * 使用者的「螢幕關閉時繼續直播」，預設關。契約的 `LiveSettings` 目前沒有這個欄位，先獨立存；
         * 之後加進 `LiveSettings`（建議欄位名 `continueWhenScreenOff`）時把這裡改成讀引擎的設定。
         */
        const val KEY_USER_ENABLED = "continue_when_screen_off"
    }
}
