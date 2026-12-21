package com.dylan.remotepad.feature.live.panel

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dylan.remotepad.core.data.analytics.AnalyticsEvents
import com.dylan.remotepad.core.data.analytics.AppAnalytics
import com.dylan.remotepad.core.live.api.LiveController
import com.dylan.remotepad.core.live.api.LiveState
import com.dylan.remotepad.core.live.api.LiveUiSignals
import com.dylan.remotepad.core.ui.insets.rememberIsInPictureInPictureMode
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.StateFlow

/** [LiveGlobalHost] 用的；只轉述引擎與畫面訊號，不持有狀態。 */
@HiltViewModel
class LiveGlobalViewModel @Inject constructor(
    private val controller: LiveController,
    signals: LiveUiSignals,
    private val analytics: AppAnalytics,
) : ViewModel() {
    val state: StateFlow<LiveState> = controller.state
    val trialStreamsLeft: StateFlow<Int?> = controller.trialStreamsLeft
    val streamOverlayPresent: StateFlow<Boolean> = signals.streamOverlayPresent

    fun acknowledgeEnd() = controller.acknowledgeEnd()

    fun paywall(source: String, open: (String) -> Unit) {
        analytics.log(AnalyticsEvents.LIVE_PAYWALL, source)
        open(source)
    }
}

/**
 * 串流頁以外的總結卡與失敗提示（docs/28 §7.8）。放在 App 導航的根部、蓋在所有頁面上面。
 *
 * 直播結束時串流頁可能已經關了：使用者離開串流頁時直播跟著結束（`LiveBridge.leave`），
 * 總結要在回到的那一頁（多半是首頁）上出來；主機斷線太久、背景逾時也一樣。
 * 串流頁的疊層在場時（[LiveUiSignals.streamOverlayPresent]）由它自己畫那一張，這裡讓位，不會疊兩張。
 *
 * 子母畫面裡不畫（見函式內說明）。
 *
 * 卡片的 BackHandler 比各頁的晚註冊，返回鍵先收卡片；關掉時 `acknowledgeEnd()` 回到 Idle。
 *
 * @param onOpenPaywall 最後一場試用結束的「看 Pro」：app 導到付費牆
 */
@Composable
fun LiveGlobalHost(onOpenPaywall: (source: String) -> Unit) {
    val viewModel: LiveGlobalViewModel = hiltViewModel()
    val state by viewModel.state.collectAsStateWithLifecycle()
    val overlayPresent by viewModel.streamOverlayPresent.collectAsStateWithLifecycle()
    val trialLeft by viewModel.trialStreamsLeft.collectAsStateWithLifecycle()
    // 子母畫面裡串流頁不組合疊層（看起來像「不在場」），但小窗裡塞一張總結卡只會蓋住畫面：
    // 等放大回來由串流頁畫，或小窗被關掉、回到首頁時再由這裡畫
    val inPip = rememberIsInPictureInPictureMode()
    if (overlayPresent || inPip) return
    when (val s = state) {
        is LiveState.Ended -> {
            BackHandler { viewModel.acknowledgeEnd() }
            LiveSummaryCard(
                summary = s.summary,
                trialStreamsLeft = trialLeft,
                onOpenPaywall = { source ->
                    // 先收卡片再走：付費牆蓋上來時這張卡還在的話，返回回來又看到一次
                    viewModel.acknowledgeEnd()
                    viewModel.paywall(source, onOpenPaywall)
                },
                onClose = viewModel::acknowledgeEnd,
            )
        }
        is LiveState.Failed -> {
            BackHandler { viewModel.acknowledgeEnd() }
            LiveFailedCard(error = s.error, onClose = viewModel::acknowledgeEnd)
        }
        else -> Unit
    }
}
