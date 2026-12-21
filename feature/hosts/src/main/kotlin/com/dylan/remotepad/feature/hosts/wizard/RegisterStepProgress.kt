package com.dylan.remotepad.feature.hosts.wizard

import com.dylan.remotepad.core.session.RemotePhaseStep

/** 進度條上一列的三種狀態。 */
enum class RegisterStepStatus { DONE, RUNNING, PENDING }

/**
 * 免 PIN 註冊的四列進度（16 §5.4）。
 *
 * 和 `feature-stream` 的 `RemoteStepProgress` 是同一段邏輯的第二份，**這是刻意的**：
 * 04 §2.2 的規矩是 feature 之間不互相依賴，為了四行狀態計算把 feature-hosts 綁上
 * feature-stream 不划算。共用的是 core-session 的 [RemotePhaseStep]，也就是唯一
 * 真的會一起改的東西；兩邊的文案本來就不同（最後一列這裡是「向主機註冊」）。
 *
 * 抽成純函式的理由和那一份一樣：使用者看到的是一個十到三十秒都不動的畫面，
 * 哪一列該亮、哪一列已經過去，錯了會直接變成「以為當掉了」。
 */
object RegisterStepProgress {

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

    fun statusOf(current: RemotePhaseStep?, step: RemotePhaseStep): RegisterStepStatus {
        val currentIndex = Order.indexOf(current ?: RemotePhaseStep.PREPARING)
        val stepIndex = Order.indexOf(step)
        return when {
            currentIndex > stepIndex -> RegisterStepStatus.DONE
            currentIndex == stepIndex -> RegisterStepStatus.RUNNING
            else -> RegisterStepStatus.PENDING
        }
    }
}
