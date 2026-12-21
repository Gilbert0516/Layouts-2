package com.dylan.remotepad.feature.stream.remote

import com.dylan.remotepad.core.session.RemotePhaseStep

/** 進度條上一列的三種狀態。 */
enum class RemoteStepStatus { DONE, RUNNING, PENDING }

/**
 * 四階段進度的狀態計算（07 §7.3）。
 *
 * 抽成純函式是因為這段很容易寫成「看起來對」：使用者看到的是一個十到三十秒都不動的畫面
 * （建立會話與打洞都是阻塞呼叫），哪一列該亮、哪一列已經過去，錯了會直接變成「以為當掉了」。
 * 而它同時被 UI 與測試用到，寫在 Composable 裡就測不到。
 */
object RemoteStepProgress {

    /**
     * 畫面順序，也是比較基準。
     *
     * [RemotePhaseStep.PREPARING] 排在最前面：它是「檢查帳號與主機」那一步，畫面上不單獨
     * 列一列（第一列是 token），但它必須在順序表裡，否則四個步驟在還沒開始跑的時候
     * 會全部算成「還沒到」，畫面會是空的而不是全部待完成。
     */
    val Order: List<RemotePhaseStep> = listOf(
        RemotePhaseStep.PREPARING,
        RemotePhaseStep.REFRESHING_TOKEN,
        RemotePhaseStep.OPENING_SESSION,
        RemotePhaseStep.SWAPPING_ADDRESSES,
        RemotePhaseStep.PUNCHING,
        RemotePhaseStep.READY,
    )

    fun statusOf(current: RemotePhaseStep?, step: RemotePhaseStep): RemoteStepStatus {
        val currentIndex = Order.indexOf(current ?: RemotePhaseStep.PREPARING)
        val stepIndex = Order.indexOf(step)
        return when {
            currentIndex > stepIndex -> RemoteStepStatus.DONE
            currentIndex == stepIndex -> RemoteStepStatus.RUNNING
            else -> RemoteStepStatus.PENDING
        }
    }
}
