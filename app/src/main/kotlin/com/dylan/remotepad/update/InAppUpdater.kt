package com.dylan.remotepad.update

import android.app.Activity
import android.content.Context
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResult
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.dylan.remotepad.core.data.analytics.AnalyticsEvents
import com.dylan.remotepad.core.data.analytics.AppAnalytics
import com.dylan.remotepad.core.data.config.AppRemoteConfig
import com.dylan.remotepad.core.data.config.RemoteConfigKeys
import com.google.android.play.core.appupdate.AppUpdateInfo
import com.google.android.play.core.appupdate.AppUpdateManager
import com.google.android.play.core.appupdate.AppUpdateManagerFactory
import com.google.android.play.core.appupdate.AppUpdateOptions
import com.google.android.play.core.install.InstallException
import com.google.android.play.core.install.InstallState
import com.google.android.play.core.install.InstallStateUpdatedListener
import com.google.android.play.core.install.model.ActivityResult as PlayActivityResult
import com.google.android.play.core.install.model.AppUpdateType
import com.google.android.play.core.install.model.InstallStatus
import com.google.android.play.core.install.model.UpdateAvailability
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/**
 * Play 應用內更新（flexible，docs/38 A2）。由 [com.dylan.remotepad.MainActivity] 以欄位注入持有，
 * 跟著 Activity 的生命週期走：
 *
 * - 冷啟動（行程內第一次 [attach]）向 Play 查一次；有新版、允許 flexible、距上次提示滿 7 天才叫出對話框。
 * - 下載在背景進行，[InstallStateUpdatedListener] 收到 DOWNLOADED 就把 [readyToInstall] 設成 true，
 *   畫面底部出 [UpdateReadyBar]；按「重新啟動」呼叫 [completeUpdate]。
 * - onResume 再看一次：使用者在下載期間離開 app，回來時監聽早就錯過了，要從 installStatus 補上橫條。
 * - Remote Config `in_app_update_enabled` 關掉時什麼都不做（不查、不註冊監聽）。
 *
 * 沒有 Play 商店的裝置、側載、模擬器都會讓 Play 呼叫丟例外或回失敗，所以每一個 Play 呼叫都包起來，
 * 失敗只記一筆埋點，絕不往外丟。TV 由呼叫端整個略過（TV 不畫橫條，下載完也沒地方讓人按重新啟動）。
 */
class InAppUpdater @Inject constructor(
    @ApplicationContext private val context: Context,
    private val remoteConfig: AppRemoteConfig,
    private val analytics: AppAnalytics,
) {
    private val _readyToInstall = mutableStateOf(false)

    /** 更新已下載、等使用者按「重新啟動」。只在主執行緒讀寫（Play 的 Task 回呼都在主執行緒）。 */
    val readyToInstall: State<Boolean> get() = _readyToInstall

    private var manager: AppUpdateManager? = null
    private var launcher: ActivityResultLauncher<IntentSenderRequest>? = null

    private val installListener = InstallStateUpdatedListener { state -> onInstallState(state) }

    private val prefs by lazy { context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }

    /**
     * 在 Activity 的 onCreate 裡呼叫（registerForActivityResult 必須在 STARTED 之前）。
     * 開關關著時直接返回，連 Play 的 AppUpdateManager 都不建。
     */
    fun attach(activity: ComponentActivity) {
        val enabled = runCatching {
            remoteConfig.boolean(RemoteConfigKeys.IN_APP_UPDATE_ENABLED, RemoteConfigKeys.IN_APP_UPDATE_ENABLED_DEFAULT)
        }.getOrDefault(RemoteConfigKeys.IN_APP_UPDATE_ENABLED_DEFAULT)
        if (!enabled) return

        val mgr = runCatching { AppUpdateManagerFactory.create(context) }
            .onFailure { Log.w(TAG, "AppUpdateManager unavailable", it) }
            .getOrNull() ?: return
        manager = mgr
        launcher = activity.registerForActivityResult(
            ActivityResultContracts.StartIntentSenderForResult(),
        ) { result -> onFlowResult(result) }
        guard { mgr.registerListener(installListener) }

        activity.lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onResume(owner: LifecycleOwner) = refreshDownloaded()

            override fun onDestroy(owner: LifecycleOwner) {
                guard { mgr.unregisterListener(installListener) }
                launcher = null
                manager = null
            }
        })

        // 只在行程第一次建 Activity 時查：換主題、旋轉造成的重建不再查（7 天門檻本來也會擋，這裡省一次 IPC）
        if (!checkedThisProcess) {
            checkedThisProcess = true
            checkForUpdate(mgr)
        }
    }

    /** 橫條上的「重新啟動」：Play 會關掉 app、裝好新版再重新開起來。 */
    fun completeUpdate() {
        val mgr = manager ?: return
        analytics.log(AnalyticsEvents.APP_UPDATE, "restart")
        guard {
            mgr.completeUpdate().addOnFailureListener { reportFailure(it) }
        }
    }

    private fun checkForUpdate(mgr: AppUpdateManager) {
        guard {
            mgr.appUpdateInfo
                .addOnSuccessListener { info -> onUpdateInfo(mgr, info) }
                .addOnFailureListener { reportFailure(it) }
        }
    }

    private fun onUpdateInfo(mgr: AppUpdateManager, info: AppUpdateInfo) {
        // 上一輪已經下載好、還沒裝：直接出橫條，不必再問一次
        if (info.installStatus() == InstallStatus.DOWNLOADED) {
            _readyToInstall.value = true
            return
        }
        val now = System.currentTimeMillis()
        val prompt = InAppUpdateRules.shouldPrompt(
            updateAvailable = info.updateAvailability() == UpdateAvailability.UPDATE_AVAILABLE,
            flexibleAllowed = info.isUpdateTypeAllowed(AppUpdateType.FLEXIBLE),
            nowMs = now,
            lastPromptMs = prefs.getLong(KEY_LAST_PROMPT_MS, 0L),
        )
        if (!prompt) return
        val launcher = launcher ?: return
        guard {
            val started = mgr.startUpdateFlowForResult(
                info,
                launcher,
                AppUpdateOptions.newBuilder(AppUpdateType.FLEXIBLE).build(),
            )
            if (started) {
                // 叫出來才記時間：沒叫出來（例如這一版的更新資訊已經被用過）下次冷啟動還能再試
                prefs.edit().putLong(KEY_LAST_PROMPT_MS, now).apply()
                analytics.log(AnalyticsEvents.APP_UPDATE, "prompt")
            }
        }
    }

    private fun onFlowResult(result: ActivityResult) {
        val value = when (result.resultCode) {
            Activity.RESULT_OK -> "accepted"
            Activity.RESULT_CANCELED -> "declined"
            PlayActivityResult.RESULT_IN_APP_UPDATE_FAILED -> "failed:flow"
            else -> "failed:result_${result.resultCode}"
        }
        analytics.log(AnalyticsEvents.APP_UPDATE, value)
    }

    private fun onInstallState(state: InstallState) {
        when (state.installStatus()) {
            InstallStatus.DOWNLOADED -> {
                if (!_readyToInstall.value) analytics.log(AnalyticsEvents.APP_UPDATE, "downloaded")
                _readyToInstall.value = true
            }
            InstallStatus.FAILED ->
                analytics.log(AnalyticsEvents.APP_UPDATE, "failed:${state.installErrorCode()}")
            InstallStatus.INSTALLED, InstallStatus.CANCELED -> _readyToInstall.value = false
            else -> Unit
        }
    }

    /** onResume：下載期間人不在 app 裡的話監聽可能沒收到，照 Play 回的狀態補上橫條。 */
    private fun refreshDownloaded() {
        val mgr = manager ?: return
        guard {
            mgr.appUpdateInfo.addOnSuccessListener { info ->
                if (info.installStatus() == InstallStatus.DOWNLOADED) _readyToInstall.value = true
            }
            // 這裡的失敗不報：冷啟動那一次已經報過，每次回前景都報只會灌水
        }
    }

    private fun reportFailure(error: Throwable) {
        Log.w(TAG, "in-app update failed", error)
        val code = (error as? InstallException)?.errorCode ?: NON_PLAY_ERROR
        analytics.log(AnalyticsEvents.APP_UPDATE, "failed:$code")
    }

    /** Play 呼叫一律包起來：沒有 Play 商店、TV、側載都可能直接丟例外，不能讓它把 Activity 帶走。 */
    private inline fun guard(block: () -> Unit) {
        try {
            block()
        } catch (t: Exception) {
            reportFailure(t)
        }
    }

    private companion object {
        const val TAG = "InAppUpdater"
        const val PREFS_NAME = "in_app_update"
        const val KEY_LAST_PROMPT_MS = "last_prompt_ms"

        /** 不是 InstallException 時的錯誤碼，對齊好評引導的 -99（AnalyticsEvents.REVIEW_PROMPT_ERROR）。 */
        const val NON_PLAY_ERROR = -99

        /** 行程內只查一次；Activity 因設定變更重建時不再查。 */
        @Volatile
        var checkedThisProcess = false
    }
}
