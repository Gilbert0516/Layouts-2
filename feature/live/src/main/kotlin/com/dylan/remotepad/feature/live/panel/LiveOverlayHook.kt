package com.dylan.remotepad.feature.live.panel

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dylan.remotepad.core.live.api.LiveState
import com.dylan.remotepad.core.ui.components.RpDialog
import com.dylan.remotepad.core.ui.hook.StreamOverlayHook
import com.dylan.remotepad.core.ui.hook.StreamOverlayHost
import com.dylan.remotepad.core.ui.insets.rememberIsInPictureInPictureMode
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.feature.live.R
import com.dylan.remotepad.feature.live.setup.LiveSetupViewModel
import javax.inject.Inject

/**
 * 直播掛進串流頁的疊層（docs/28 §4.4）：膠囊、右側直播面板、結束確認、總結卡。
 *
 * 以 `@IntoSet` 掛進 feature-stream 宣告的 `Set<StreamOverlayHook>`（`di/LiveHooksModule`）；
 * 串流頁的 QuickPanel「Go live」只在集合非空時才畫，點了是 `LiveUiSignals.openPanel()`。
 * 付費牆一律走 [StreamOverlayHost.openPaywall]（掛鉤拿不到導航）。
 */
class LiveOverlayHook @Inject constructor() : StreamOverlayHook {

    @Composable
    override fun Content(host: StreamOverlayHost) {
        // 掛鉤在串流頁的組合裡呼叫，ViewModelStoreOwner 就是串流頁的 NavBackStackEntry
        val viewModel: LivePanelViewModel = hiltViewModel(key = PANEL_VM_KEY)
        val setupViewModel: LiveSetupViewModel = hiltViewModel(key = PANEL_SETUP_VM_KEY)
        LiveOverlay(viewModel, setupViewModel, host)
    }

    internal companion object {
        /** 面板與導播台共用同一個 ViewModel（同一個 key）。 */
        const val PANEL_VM_KEY = "live_panel"
        const val PANEL_SETUP_VM_KEY = "live_setup_panel"
    }
}

@Composable
private fun LiveOverlay(
    viewModel: LivePanelViewModel,
    setupViewModel: LiveSetupViewModel,
    host: StreamOverlayHost,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val stats by viewModel.stats.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val effective by viewModel.effective.collectAsStateWithLifecycle()
    val trialLeft by viewModel.trialStreamsLeft.collectAsStateWithLifecycle()
    val panelOpen by viewModel.panelOpen.collectAsStateWithLifecycle()
    val destinations by viewModel.destinations.collectAsStateWithLifecycle()
    val inPip = rememberIsInPictureInPictureMode()
    val motion = RemotePadTheme.motion
    val openPaywall: (String) -> Unit = { source -> viewModel.paywallSource(source, host::openPaywall) }

    var confirmEnd by rememberSaveable { mutableStateOf(false) }
    // 在場的時候總結卡由這裡畫，App 根部那份（LiveGlobalHost）讓位；離開串流頁後換它接手
    DisposableEffect(viewModel) {
        viewModel.overlayShown()
        onDispose { viewModel.overlayHidden() }
    }
    LaunchedEffect(state) {
        when (state) {
            // 結束後面板自己收起來，讓總結卡置中；下一次打開設定流程從頭開始
            is LiveState.Ended, is LiveState.Failed -> {
                viewModel.closePanel()
                confirmEnd = false
                setupViewModel.restart()
            }
            else -> Unit
        }
    }
    // 小窗裡點不到任何東西：收起面板與確認框
    LaunchedEffect(inPip) {
        if (inPip) {
            viewModel.closePanel()
            confirmEnd = false
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        val live = state is LiveState.Armed || state == LiveState.Preparing || state is LiveState.Active
        // 膠囊：純淨模式不畫（導播台本身就有狀態列）；小窗裡只留紅點與時長。
        // 放上緣正中：串流頁 HUD 的左上是連線狀態（下面接效能疊層）、右上是一排圖示鍵、左下是階段條，
        // 底部正中是提示條與字幕；虛擬手把的內建佈局都把上緣約 0.14 高的帶狀區讓給 HUD（BuiltInLayouts），
        // 正中只有格鬥、賽車、遙控器三套的功能小鍵靠得近。跟 HUD 一樣只避挖孔，不避系統列
        // （串流頁是沉浸式，系統列平常收著；避了反而在手機上掉到 HUD 那一列下面去）
        if (live && !settings.captureMode) {
            LiveCapsule(
                state = state,
                stats = stats,
                onClick = viewModel::openPanel,
                compact = inPip,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .windowInsetsPadding(WindowInsets.displayCutout)
                    .padding(top = CAPSULE_TOP),
            )
        }
        if (inPip) return@Box

        // 開播前送標題失敗：底部正中一條提示（純淨模式由導播台自己講）
        if (!settings.captureMode) {
            BroadcastFailureBar(
                viewModel = viewModel,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .windowInsetsPadding(WindowInsets.displayCutout)
                    .padding(bottom = 12.dp)
                    .widthIn(max = PANEL_MAX_WIDTH)
                    .padding(horizontal = 16.dp),
            )
        }

        BackHandler(enabled = panelOpen) { viewModel.closePanel() }
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            // 寬度與攻略面板一致；直向的窄螢幕 45% 只剩一百多 dp，再保底到 340dp（或整個寬）
            val width = maxOf(minOf(PANEL_MAX_WIDTH, maxWidth * PANEL_WIDTH_FRACTION), minOf(maxWidth, PANEL_MIN_WIDTH))
            AnimatedVisibility(
                visible = panelOpen,
                enter = fadeIn(tween(motion.overlayInMillis)) + slideInHorizontally(tween(motion.overlayInMillis)) { it },
                exit = fadeOut(tween(motion.overlayOutMillis)) + slideOutHorizontally(tween(motion.overlayOutMillis)) { it },
                modifier = Modifier.align(Alignment.CenterEnd),
            ) {
                LivePanel(
                    viewModel = viewModel,
                    setupViewModel = setupViewModel,
                    state = state,
                    stats = stats,
                    settings = settings,
                    effective = effective,
                    trialStreamsLeft = trialLeft,
                    destinations = destinations,
                    width = width,
                    onClose = viewModel::closePanel,
                    onOpenPaywall = openPaywall,
                    onEndRequest = { confirmEnd = true },
                )
            }
        }

        when (val s = state) {
            is LiveState.Ended -> {
                BackHandler { viewModel.acknowledgeEnd() }
                LiveSummaryCard(
                    summary = s.summary,
                    trialStreamsLeft = trialLeft,
                    onOpenPaywall = openPaywall,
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

    if (confirmEnd && state is LiveState.Active) {
        val recording = (state as LiveState.Active).recording
        RpDialog(
            title = stringResource(R.string.live_end_confirm_title),
            text = stringResource(if (recording) R.string.live_end_confirm_body_recording else R.string.live_end_confirm_body),
            confirmText = stringResource(R.string.live_end_confirm_action),
            onConfirm = {
                confirmEnd = false
                viewModel.end()
            },
            onDismissRequest = { confirmEnd = false },
            dismissText = stringResource(R.string.live_action_cancel),
        )
    }
}

private const val PANEL_WIDTH_FRACTION = 0.45f

/** 跟 HUD 頂列同一條基準線（`hudSafeArea` 的 8dp 留白再往下一點），HUD 叫出來時兩者並排不上下錯開。 */
private val CAPSULE_TOP = 8.dp
private val PANEL_MAX_WIDTH = 440.dp
private val PANEL_MIN_WIDTH = 340.dp
