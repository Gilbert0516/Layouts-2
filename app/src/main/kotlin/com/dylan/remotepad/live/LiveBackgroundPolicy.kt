package com.dylan.remotepad.live

import com.dylan.remotepad.core.live.api.LiveState
import com.dylan.remotepad.core.live.api.PublishPhase

/**
 * 背景直播前景服務的啟停規則（docs/28 §7.8、L9）。純邏輯，不碰 Android，JVM 測試在
 * `LiveBackgroundPolicyTest`。真正去起服務、呼叫 `startForeground` 的是 [LiveBackgroundCoordinator]。
 */

/** 前景服務類型（對到 `ServiceInfo.FOREGROUND_SERVICE_TYPE_*`）。 */
internal enum class FgsType { CONNECTED_DEVICE, MICROPHONE, CAMERA }

/** 前景服務這一刻在哪個階段。 */
internal enum class ServicePhase {
    STOPPED,

    /** 已經 `startForegroundService`，服務還沒回報 `startForeground` 的結果。 */
    STARTING,
    RUNNING,
}

internal data class BackgroundInputs(
    val remoteEnabled: Boolean,
    val userEnabled: Boolean,
    /** manifest 裡有沒有宣告服務（宣告沒過審的那一版會整段拿掉）。 */
    val serviceDeclared: Boolean,
    /** 引擎是 [LiveState.Active]。 */
    val liveActive: Boolean,
    /** 至少一個 Activity 在 started（含子母畫面）：只有這時能起、能升級 camera／microphone 類型的服務。 */
    val appVisible: Boolean,
    val sdkInt: Int,
    val micGranted: Boolean,
    /** 引擎要麥克風（`LiveHostPort.wantsMicrophone`）。 */
    val micWanted: Boolean,
    val cameraGranted: Boolean,
    /** 使用者開了鏡頭小窗（`effective.camera.enabled`）。 */
    val cameraWanted: Boolean,
    /** 這一場已經起過一次失敗了，不要每次狀態變動都重試。 */
    val startFailedThisRun: Boolean,
)

internal sealed interface BackgroundAction {
    data object None : BackgroundAction
    data class Start(val types: Set<FgsType>) : BackgroundAction
    data class UpdateTypes(val types: Set<FgsType>) : BackgroundAction
    data object Stop : BackgroundAction
}

internal object LiveBackgroundPolicy {

    const val SDK_Q = 29
    const val SDK_R = 30
    const val SDK_TIRAMISU = 33

    fun enabled(remoteEnabled: Boolean, userEnabled: Boolean, serviceDeclared: Boolean): Boolean =
        remoteEnabled && userEnabled && serviceDeclared

    /**
     * 這一刻 `startForeground` 要帶哪些類型。
     *
     * - `connectedDevice` 一定有：服務存在的理由是「跟區網上的主機持續互動」（docs/28 §7.8）。
     *   targetSdk 34 起它的前置條件是 manifest 宣告 `CHANGE_NETWORK_STATE`（一般權限，免執行期詢問）。
     * - `microphone`／`camera` 只在真的在用、而且權限拿到了才帶：Android 14 起帶了類型卻沒權限會直接
     *   SecurityException；Play 的宣告也是逐類型審，沒在用就不該掛著。
     * - API 29 只認得 `connectedDevice`（camera／microphone 是 API 30 才有的類型），API 28 以下不帶類型。
     */
    fun types(
        sdkInt: Int,
        micGranted: Boolean,
        micWanted: Boolean,
        cameraGranted: Boolean,
        cameraWanted: Boolean,
    ): Set<FgsType> {
        if (sdkInt < SDK_Q) return emptySet()
        val set = linkedSetOf(FgsType.CONNECTED_DEVICE)
        if (sdkInt >= SDK_R) {
            if (micGranted && micWanted) set += FgsType.MICROPHONE
            if (cameraGranted && cameraWanted) set += FgsType.CAMERA
        }
        return set
    }

    fun decide(inputs: BackgroundInputs, phase: ServicePhase, currentTypes: Set<FgsType>): BackgroundAction {
        val wanted = enabled(inputs.remoteEnabled, inputs.userEnabled, inputs.serviceDeclared) && inputs.liveActive
        if (!wanted) return if (phase == ServicePhase.STOPPED) BackgroundAction.None else BackgroundAction.Stop
        val types = with(inputs) { types(sdkInt, micGranted, micWanted, cameraGranted, cameraWanted) }
        return when (phase) {
            // camera／microphone 是 while-in-use 權限：app 不可見時起服務會被拒（或拿不到鏡頭麥克風），
            // 而且 Android 12 起背景根本不准起前景服務。等下一次回到前景再起
            ServicePhase.STOPPED ->
                if (inputs.startFailedThisRun || !inputs.appVisible) BackgroundAction.None
                else BackgroundAction.Start(types)

            ServicePhase.STARTING -> BackgroundAction.None

            // 類型只在可見時改：背景加 camera／microphone 會被拒；減少類型沒有急迫性，留到回前景一起改
            ServicePhase.RUNNING ->
                if (inputs.appVisible && types != currentTypes) BackgroundAction.UpdateTypes(types)
                else BackgroundAction.None
        }
    }

    /** Android 13+、功能開著、沒有通知權限：畫面要去請求。 */
    fun needsNotificationPermission(sdkInt: Int, featureEnabled: Boolean, granted: Boolean): Boolean =
        featureEnabled && sdkInt >= SDK_TIRAMISU && !granted
}

/** 常駐通知上那一行狀態。 */
internal enum class LiveNotificationStatus { LIVE, LIVE_RECORDING, RECORDING_ONLY, RECONNECTING, HOST_LOST }

/**
 * 常駐通知要顯示的東西。只取狀態與開播時間，不碰目的地名稱、頻道名（docs/28 §7.10：這些不外流，
 * 通知在鎖定畫面上也看得到）。
 */
internal data class LiveNotificationContent(
    val status: LiveNotificationStatus,
    /** `SystemClock.elapsedRealtime()` 的開播時刻，通知的 chronometer 從這裡算。 */
    val startedAtElapsedMs: Long,
) {
    companion object {
        fun from(state: LiveState.Active): LiveNotificationContent {
            val outputs = state.outputs
            val status = when {
                // 主機斷了最要緊：觀眾看到的是「馬上回來」，主播要知道
                !state.hostConnected -> LiveNotificationStatus.HOST_LOST
                outputs.isEmpty() ->
                    if (state.recording) LiveNotificationStatus.RECORDING_ONLY else LiveNotificationStatus.LIVE
                outputs.none { it.phase == PublishPhase.PUBLISHING } &&
                    outputs.any { it.phase == PublishPhase.RECONNECTING || it.phase == PublishPhase.CONNECTING } ->
                    LiveNotificationStatus.RECONNECTING
                state.recording -> LiveNotificationStatus.LIVE_RECORDING
                else -> LiveNotificationStatus.LIVE
            }
            return LiveNotificationContent(status, state.startedAtElapsedMs)
        }
    }
}
