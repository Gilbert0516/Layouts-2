package com.dylan.remotepad.feature.live.model

import com.dylan.remotepad.core.live.api.DegradeCause
import com.dylan.remotepad.core.live.api.DegradeStep
import com.dylan.remotepad.core.live.api.LiveState
import com.dylan.remotepad.core.live.api.LiveStats
import com.dylan.remotepad.core.live.api.PublishPhase

/**
 * 直播膠囊與狀態分頁要講的話（docs/28 §4.4）。純函式，不碰 Android，畫面只負責把列舉換成字串與顏色。
 *
 * 判斷集中在這裡是因為膠囊、面板的狀態分頁、導播台的狀態列三個地方要講同一句話：
 * 各自判斷的話，膠囊變黃了、面板卻寫「順暢」，使用者不知道該信哪一個。
 */

/** 膠囊的三種顏色加一種「還在開」的樣子。 */
enum class LiveHealth {
    /** Armed、Preparing，或 Active 但每一路都還在 CONNECTING。 */
    STARTING,

    GOOD,

    /** 有降級、有一路在重連，或同播時有一路失敗：直播還在，但有東西要注意（膠囊變色）。 */
    DEGRADED,

    /** 每一路推流都失敗了（還在錄影才會停在 Active）。 */
    FAILED,
}

/** 狀態分頁最上面那一句人話。 */
enum class LiveVerdict {
    SMOOTH,
    CONNECTING,
    RECONNECTING,
    /** 同播時其中一路失敗，另一路還在推。 */
    SOME_OUTPUT_FAILED,
    /** 所有推流都失敗，只剩錄影在跑。 */
    ONLY_RECORDING,
    /** 主機那一路斷了，觀眾看到「馬上回來」（docs/28 §7.6）。 */
    HOST_AWAY,
    NETWORK_BITRATE,
    NETWORK_FPS,
    THERMAL_FPS,
    THERMAL_CAMERA_SLOW,
    THERMAL_CAMERA_OFF,
    THERMAL_SECOND_CANVAS_OFF,
    OVERHEATED,
    /** 開播前自動選檔選了比使用者設定低的檔位（引擎只在這時候報 RESOLUTION_REDUCED）。 */
    QUALITY_LOWERED,
    /** 編碼器追不上（舊機型沒有熱狀態 API 時的退路）。 */
    ENCODER_BEHIND,
}

object LiveHealthRules {

    fun health(state: LiveState, stats: LiveStats): LiveHealth = when (state) {
        is LiveState.Armed, LiveState.Preparing -> LiveHealth.STARTING
        is LiveState.Active -> activeHealth(state, stats)
        else -> LiveHealth.GOOD
    }

    private fun activeHealth(active: LiveState.Active, stats: LiveStats): LiveHealth {
        val phases = active.outputs.map { it.phase }
        // 只錄影時 outputs 是空的：沒有推流可以失敗，只看降級
        if (phases.isNotEmpty() && phases.all { it == PublishPhase.FAILED || it == PublishPhase.CLOSED }) {
            return LiveHealth.FAILED
        }
        if (phases.isNotEmpty() && phases.all { it == PublishPhase.CONNECTING || it == PublishPhase.IDLE }) {
            return LiveHealth.STARTING
        }
        val troubled = phases.any { it == PublishPhase.RECONNECTING || it == PublishPhase.FAILED } ||
            stats.degradeCause != DegradeCause.NONE ||
            !active.hostConnected
        return if (troubled) LiveHealth.DEGRADED else LiveHealth.GOOD
    }

    /**
     * 狀態分頁的結論句。優先順序照「使用者最需要先知道的事」：推流全掛 → 主機不在 → 重連中 →
     * 有一路失敗 → 降級原因 → 還在連 → 順暢。
     */
    fun verdict(active: LiveState.Active, stats: LiveStats): LiveVerdict {
        val phases = active.outputs.map { it.phase }
        val allFailed = phases.isNotEmpty() &&
            phases.all { it == PublishPhase.FAILED || it == PublishPhase.CLOSED }
        return when {
            allFailed && active.recording -> LiveVerdict.ONLY_RECORDING
            !active.hostConnected -> LiveVerdict.HOST_AWAY
            phases.any { it == PublishPhase.RECONNECTING } -> LiveVerdict.RECONNECTING
            phases.any { it == PublishPhase.FAILED } -> LiveVerdict.SOME_OUTPUT_FAILED
            stats.degradeStep != DegradeStep.NONE -> degradeVerdict(stats)
            phases.isNotEmpty() && phases.all { it == PublishPhase.CONNECTING || it == PublishPhase.IDLE } ->
                LiveVerdict.CONNECTING
            else -> LiveVerdict.SMOOTH
        }
    }

    private fun degradeVerdict(stats: LiveStats): LiveVerdict = when (stats.degradeStep) {
        DegradeStep.NONE -> LiveVerdict.SMOOTH
        DegradeStep.BITRATE_REDUCED -> when (stats.degradeCause) {
            DegradeCause.ENCODER -> LiveVerdict.ENCODER_BEHIND
            else -> LiveVerdict.NETWORK_BITRATE
        }
        DegradeStep.FPS_HALVED -> when (stats.degradeCause) {
            DegradeCause.THERMAL -> LiveVerdict.THERMAL_FPS
            DegradeCause.ENCODER -> LiveVerdict.ENCODER_BEHIND
            else -> LiveVerdict.NETWORK_FPS
        }
        DegradeStep.RESOLUTION_REDUCED -> LiveVerdict.QUALITY_LOWERED
        DegradeStep.CAMERA_SLOWED -> LiveVerdict.THERMAL_CAMERA_SLOW
        DegradeStep.CAMERA_OFF -> LiveVerdict.THERMAL_CAMERA_OFF
        DegradeStep.SECOND_CANVAS_OFF -> LiveVerdict.THERMAL_SECOND_CANVAS_OFF
        DegradeStep.OVERHEATED -> LiveVerdict.OVERHEATED
    }
}
