package com.dylan.remotepad.feature.tv.stream

import android.content.pm.ActivityInfo
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.SurfaceView
import android.view.View
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Text
import com.dylan.remotepad.core.data.prefs.VideoScaling
import com.dylan.remotepad.core.input.gamepad.GamepadDeviceRegistry
import com.dylan.remotepad.core.media.StreamSurfaceView
import com.dylan.remotepad.core.session.PaywallSource
import com.dylan.remotepad.core.ui.components.RpDialog
import com.dylan.remotepad.core.ui.components.RpTextField
import com.dylan.remotepad.core.ui.input.GamepadCapture
import com.dylan.remotepad.core.ui.input.GamepadEventSink
import com.dylan.remotepad.core.ui.insets.ImmersiveEffect
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.localized
import com.dylan.remotepad.feature.stream.session.StreamEndReason
import com.dylan.remotepad.feature.stream.session.StreamNotice
import com.dylan.remotepad.feature.stream.session.StreamPhase
import com.dylan.remotepad.feature.stream.session.StreamSessionViewModel
import com.dylan.remotepad.feature.stream.session.StreamStats
import com.dylan.remotepad.feature.stream.session.StreamUiState
import com.dylan.remotepad.feature.stream.ui.PerformanceOverlay
import com.dylan.remotepad.feature.stream.ui.StreamSurface
import com.dylan.remotepad.feature.stream.ui.endBodyRes
import com.dylan.remotepad.feature.stream.ui.endTitleRes
import com.dylan.remotepad.feature.tv.R
import com.dylan.remotepad.feature.tv.input.rememberHasGamepad
import com.dylan.remotepad.feature.tv.ui.TvButton
import com.dylan.remotepad.feature.tv.ui.TvPage
import com.dylan.remotepad.feature.tv.ui.TvRow
import com.dylan.remotepad.feature.tv.ui.rememberTvOverscan
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import com.dylan.remotepad.feature.stream.R as StreamR

/**
 * Android TV 串流頁（docs/11 §3.2 批次 9；01 §4.7；02 §10）。
 *
 * 會話、解碼、手柄合併上行全部沿用 [StreamSessionViewModel]，這一頁只換外圍：
 * - 不畫虛擬手柄、不收觸控手勢；實體手柄走 core-ui 的 [GamepadCapture]。
 * - 影片本身鋪滿整個畫面、不留 overscan（被裁掉的是遊戲畫面最外圈，主機的 UI 本來就留了安全區）；
 *   疊層與文字才縮進 5%（04 §5.2）。
 * - 付費點「Android TV 首次串流」：硬約束在會話層（06 §9），這一頁只負責說明與開付費牆。
 * - 快捷面板：遙控器確認鍵或 Menu 鍵，或手柄同時按住 L1 + R1 + L3 + R3（理由見 [PANEL_CHORD]）。
 * - 返回鍵兩段式：第一次提示、兩秒內再按才結束。
 *
 * 不在離開組合時關閉會話（手機頁會）：付費牆是蓋在這一頁上面的另一個路由，
 * 從付費牆回來還要用同一個 ViewModel 重試。真正離開時走 [exit]，被移出堆疊時 ViewModel 的
 * `onCleared` 也會收尾。
 */
@Composable
fun TvStreamScreen(onExit: () -> Unit, onOpenPaywall: (source: String) -> Unit) {
    val viewModel = hiltViewModel<StreamSessionViewModel>()
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val colors = RemotePadTheme.colors
    val motion = RemotePadTheme.motion
    val hasGamepad = rememberHasGamepad()

    // 螢幕常亮與隱藏系統列沿用沉浸頁的做法；方向不鎖、離開時交還 UNSPECIFIED：
    // TV 的 smallestScreenWidthDp 多半是 540，照手機規則會在離開時要求直向
    ImmersiveEffect(
        enabled = true,
        landscape = false,
        keepScreenOn = true,
        releasedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED,
    )

    // TV 沒有 HUD 第二行，實測數字只有效能疊層要；關掉可見性讓輪詢在疊層關著時整個掛起
    LaunchedEffect(viewModel) { viewModel.setHudVisible(false) }

    var exited by remember { mutableStateOf(false) }
    val exit: () -> Unit = {
        // 返回鍵連按、結束畫面與面板同時觸發時只離開一次：popBackStack 兩次會連首頁一起彈掉
        if (!exited) {
            exited = true
            viewModel.close()
            onExit()
        }
    }

    val phase = state.phase
    val inSession = phase is StreamPhase.Connecting ||
        phase is StreamPhase.Streaming ||
        phase is StreamPhase.Reconnecting
    // Loading 也要先把 Surface 建起來（解碼器要綁），但沒接手柄時 ViewModel 馬上會轉去等手柄，
    // 那一瞬間建了又拆只是白做一次，所以用畫面這邊的手柄狀態先擋
    val showVideo = inSession || (phase is StreamPhase.Loading && hasGamepad)

    // 從付費牆回來（這個 effect 重新進入組合）或在這一頁上等購買完成：定時問一次 Pro 狀態。
    // ProStateProvider 是同步屬性、沒有事件流，讀一次只是查一個快取值
    val proRequired = phase is StreamPhase.ProRequired
    LaunchedEffect(proRequired) {
        if (!proRequired) return@LaunchedEffect
        while (true) {
            viewModel.retryIfProUnlocked()
            delay(PRO_POLL_MILLIS)
        }
    }

    val ended = state.ended
    // 主機端結束（使用者在主機上關掉串流）不彈說明，與手機頁一致
    LaunchedEffect(ended?.reason) {
        if (ended?.reason == StreamEndReason.USER_STOPPED) exit()
    }

    var backArmed by remember { mutableStateOf(false) }
    LaunchedEffect(backArmed) {
        if (backArmed) {
            delay(BACK_CONFIRM_MILLIS)
            backArmed = false
        }
    }
    // 只有「沒被手柄吃掉」的返回才會走到這裡：手柄的 B 鍵有映射，GamepadCapture 會先吃掉，
    // 系統不會再補一個 BACK。遙控器的返回鍵不是手柄（見 TvGamepadSink），照常送到這裡
    BackHandler {
        when {
            state.panelOpen -> viewModel.setPanelOpen(false)
            !inSession -> exit()
            backArmed -> exit()
            else -> backArmed = true
        }
    }

    val sink = remember(viewModel) {
        TvGamepadSink(viewModel).apply { onPanelChord = { viewModel.setPanelOpen(true) } }
    }

    var firstFrameHint by remember { mutableStateOf(false) }
    var firstFrameHintShown by remember { mutableStateOf(false) }
    LaunchedEffect(state.firstFrame) {
        if (!state.firstFrame || firstFrameHintShown) return@LaunchedEffect
        firstFrameHintShown = true
        firstFrameHint = true
        delay(PANEL_HINT_MILLIS)
        firstFrameHint = false
    }

    val notice = state.notice
    // TV 上沒有觸控可以點掉提示，自己消失；提示裡也不放按鈕，免得搶走手柄的焦點
    LaunchedEffect(notice) {
        if (notice == null) return@LaunchedEffect
        delay(NOTICE_MILLIS)
        viewModel.dismissNotice()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.immersiveBackground),
    ) {
        if (showVideo) {
            var surfaceView by remember { mutableStateOf<StreamSurfaceView?>(null) }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clipToBounds(),
                contentAlignment = Alignment.Center,
            ) {
                StreamSurface(
                    onSurfaceAvailable = viewModel::onSurfaceAvailable,
                    onSurfaceDestroyed = viewModel::onSurfaceDestroyed,
                    scaling = state.scaling,
                    aspectRatio = state.aspectRatio,
                    onViewReady = { surfaceView = it },
                )
            }
            SurfaceBufferCap(surfaceView)
        }

        // 面板、PIN 對話框開著時不放攔截 View：它一拿回焦點，D-Pad 就操作不到面板
        if (inSession && !state.panelOpen && !state.loginPinRequested) {
            GamepadCapture(
                sink = sink,
                modifier = Modifier.align(Alignment.TopStart),
                // 重連遮罩的按鈕可能拿走過焦點；階段一變就要回來
                focusKey = phase::class,
                onOtherKey = { event -> handleRemoteKey(event) { viewModel.setPanelOpen(true) } },
            )
            DisposableEffect(Unit) {
                onDispose {
                    // 攔截 View 一離開，之後的放開事件就收不到了；不放開的話主機會以為那幾顆鍵一直按著
                    sink.reset()
                    viewModel.releaseGamepadInputs()
                }
            }
        }

        // ---- 疊層：全部收在 5% overscan 之內 ----
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(rememberTvOverscan()),
        ) {
            if (state.performanceOverlay && inSession) {
                TvPerformanceOverlay(statsFlow = viewModel.stats, modifier = Modifier.align(Alignment.TopStart))
            }

            if (showVideo && !state.firstFrame && phase !is StreamPhase.Reconnecting) {
                TvConnecting(modifier = Modifier.align(Alignment.Center))
            }

            // 串流中途手柄斷線（藍牙手柄休眠很常見）：不停會話，主機那邊的遊戲不該因此被中斷
            if (phase is StreamPhase.Streaming && !hasGamepad && !state.panelOpen) {
                TvHint(
                    text = stringResource(R.string.tv_stream_gamepad_lost),
                    modifier = Modifier.align(Alignment.TopCenter),
                )
            }

            Column(
                modifier = Modifier.align(Alignment.BottomCenter),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(RemotePadDimens.labelGap),
            ) {
                AnimatedVisibility(
                    visible = firstFrameHint && inSession && !state.panelOpen,
                    enter = fadeIn(tween(motion.overlayInMillis)),
                    exit = fadeOut(tween(motion.overlayOutMillis)),
                ) {
                    TvHint(text = stringResource(R.string.tv_stream_panel_hint))
                }
                notice?.let { TvHint(text = stringResource(noticeRes(it))) }
                // 主機正在顯示不允許遠端遊玩的內容（27 A3）：常駐到主機回報恢復，和手機串流頁同一個狀態
                AnimatedVisibility(
                    visible = state.cantDisplay && inSession && !state.panelOpen,
                    enter = fadeIn(tween(motion.overlayInMillis)),
                    exit = fadeOut(tween(motion.overlayOutMillis)),
                ) {
                    TvHint(text = stringResource(StreamR.string.stream_cant_display))
                }
                AnimatedVisibility(
                    visible = backArmed && inSession,
                    enter = fadeIn(tween(motion.overlayInMillis)),
                    exit = fadeOut(tween(motion.overlayOutMillis)),
                ) {
                    TvHint(text = stringResource(R.string.tv_stream_back_again))
                }
            }
        }

        (phase as? StreamPhase.Reconnecting)?.let { reconnecting ->
            if (!state.panelOpen) TvReconnectVeil(reconnecting = reconnecting, onEnd = exit)
        }

        AnimatedVisibility(
            visible = state.panelOpen && inSession,
            enter = fadeIn(tween(motion.overlayInMillis)) + slideInHorizontally(tween(motion.overlayInMillis)) { it },
            exit = fadeOut(tween(motion.overlayOutMillis)) + slideOutHorizontally(tween(motion.overlayOutMillis)) { it },
            modifier = Modifier.align(Alignment.CenterEnd),
        ) {
            TvQuickPanel(
                state = state,
                onClose = { viewModel.setPanelOpen(false) },
                onScaling = viewModel::setScaling,
                onTogglePerformanceOverlay = { wanted -> viewModel.setPerformanceOverlay(wanted, onOpenPaywall) },
                onEnd = exit,
            )
        }

        // ---- 整頁狀態：蓋在影片層上面，各自有焦點 ----
        when {
            proRequired -> TvMessagePage(
                title = stringResource(R.string.tv_stream_pro_title),
                subtitle = state.hostName.ifBlank { null },
                body = stringResource(R.string.tv_stream_pro_body),
                primaryText = stringResource(R.string.tv_stream_pro_action),
                onPrimary = { onOpenPaywall(PaywallSource.TV) },
                secondaryText = stringResource(R.string.tv_stream_back),
                onSecondary = exit,
            )

            phase is StreamPhase.WaitingForGamepad -> TvMessagePage(
                title = stringResource(R.string.tv_stream_gamepad_title),
                subtitle = state.hostName.ifBlank { null },
                body = stringResource(R.string.tv_stream_gamepad_body),
                primaryText = stringResource(R.string.tv_stream_back),
                onPrimary = exit,
            )

            // TV 首版沒有連線醫生（docs/11 D3），canOpenDoctor 在這裡不用
            ended != null && ended.reason != StreamEndReason.USER_STOPPED -> TvMessagePage(
                title = stringResource(endTitleRes(ended.reason)),
                subtitle = state.hostName.ifBlank { null },
                body = ended.message ?: stringResource(endBodyRes(ended.reason)),
                primaryText = stringResource(StreamR.string.stream_back_home),
                onPrimary = exit,
            )
        }

        if (state.loginPinRequested) {
            TvLoginPinDialog(
                incorrect = state.loginPinIncorrect,
                onSubmit = viewModel::submitLoginPin,
                onDismiss = viewModel::dismissLoginPin,
            )
        }
    }
}

/**
 * 在 [StreamSessionViewModel] 前面多擋一層（TV 專用）：
 *
 * 1. 只有真正的手柄才往下送。遙控器的來源也帶方向鍵位元，一般判斷會把它當手柄，
 *    按確認鍵就變成送一個十字鍵給主機；這裡回 false，讓 [GamepadCapture] 把它交給 onOtherKey。
 * 2. 認出叫出快捷面板的組合鍵。組合鍵的按壓照樣送給主機，面板打開時再由畫面統一放開。
 */
private class TvGamepadSink(private val delegate: GamepadEventSink) : GamepadEventSink {

    var onPanelChord: () -> Unit = {}

    private val held = HashSet<Int>()

    override fun onGamepadKey(deviceId: Int, keyCode: Int, down: Boolean): Boolean {
        if (!GamepadDeviceRegistry.isFullController(deviceId)) return false
        if (keyCode in PANEL_CHORD) {
            if (down) held += keyCode else held -= keyCode
            if (down && held.containsAll(PANEL_CHORD)) {
                held.clear()
                onPanelChord()
            }
        }
        return delegate.onGamepadKey(deviceId, keyCode, down)
    }

    override fun onGamepadMotion(deviceId: Int, event: MotionEvent): Boolean {
        if (!GamepadDeviceRegistry.isFullController(deviceId)) return false
        return delegate.onGamepadMotion(deviceId, event)
    }

    fun reset() = held.clear()
}

/**
 * 手柄叫出快捷面板的組合鍵：L1 + R1 + L3 + R3 同時按住。
 *
 * 手機是長按畫面，TV 沒有觸控。挑這四顆的理由：
 * - 不用 PS 鍵：它本身要送給主機（回主機首頁），攔下來等於拿掉一顆鍵。
 * - 不用 Select + Start：01 §8 的缺鍵補位已經把它當成 PS 鍵（FAQ「缺少 PS 鍵」那一題）。
 * - 不用長按 Options：很多遊戲長按 Options 有自己的功能，而且長按要計時，誤觸時主機已經收到了。
 * - 兩肩鍵加兩搖桿按下要四指同時到位，遊戲裡幾乎不會這樣按；遙控器的確認鍵與 Menu 鍵也能叫出面板。
 */
private val PANEL_CHORD: Set<Int> = setOf(
    KeyEvent.KEYCODE_BUTTON_L1,
    KeyEvent.KEYCODE_BUTTON_R1,
    KeyEvent.KEYCODE_BUTTON_THUMBL,
    KeyEvent.KEYCODE_BUTTON_THUMBR,
)

/**
 * 遙控器按鍵：確認鍵與 Menu 鍵叫出快捷面板。
 *
 * 在「放開」時才打開：若在按下時就打開，放開事件會落到面板剛拿到焦點的那一列上，
 * 等於替使用者按了一下。按下與長按重複一樣吃掉，免得系統拿去做焦點移動。
 */
private fun handleRemoteKey(event: KeyEvent, openPanel: () -> Unit): Boolean = when (event.keyCode) {
    KeyEvent.KEYCODE_MENU,
    KeyEvent.KEYCODE_DPAD_CENTER,
    KeyEvent.KEYCODE_ENTER,
    KeyEvent.KEYCODE_NUMPAD_ENTER,
    -> {
        if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) openPanel()
        true
    }

    else -> false
}

/**
 * 把 4K 電視上的串流緩衝區限在 1080p（見 [tvSurfaceBufferSize]）。
 *
 * 跟著 View 的版面變化重算：切換比例模式時框的大小會變。只在結果改變時才呼叫 holder，
 * `setSizeFromLayout` 本身會 requestLayout，無條件呼叫會在版面監聽裡形成迴圈。
 */
@Composable
private fun SurfaceBufferCap(view: SurfaceView?) {
    DisposableEffect(view) {
        if (view == null) return@DisposableEffect onDispose { }
        var applied: Pair<Int, Int>? = null
        val apply: (Int, Int) -> Unit = { width, height ->
            val next = tvSurfaceBufferSize(width, height)
            if (next != applied) {
                applied = next
                if (next == null) {
                    view.holder.setSizeFromLayout()
                } else {
                    view.holder.setFixedSize(next.first, next.second)
                }
            }
        }
        val listener = View.OnLayoutChangeListener { _, left, top, right, bottom, _, _, _, _ ->
            apply(right - left, bottom - top)
        }
        view.addOnLayoutChangeListener(listener)
        apply(view.width, view.height)
        onDispose { view.removeOnLayoutChangeListener(listener) }
    }
}

/** 效能疊層的收流層：數字每秒變一次，只在這裡收，不帶著整頁重組（與手機頁同一個理由）。 */
@Composable
private fun TvPerformanceOverlay(statsFlow: StateFlow<StreamStats?>, modifier: Modifier = Modifier) {
    val stats by statsFlow.collectAsStateWithLifecycle()
    stats?.let { PerformanceOverlay(stats = it, modifier = modifier, tenFoot = true) }
}

@Composable
private fun TvConnecting(modifier: Modifier = Modifier) {
    val colors = RemotePadTheme.colors
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(RemotePadDimens.labelGap),
    ) {
        CircularProgressIndicator(
            modifier = Modifier.width(RemotePadDimens.iconLarge),
            color = colors.primary,
        )
        Text(
            text = stringResource(StreamR.string.stream_connecting),
            style = RemotePadTheme.type.body.localized(),
            color = colors.textSecondary,
        )
    }
}

/** 畫面上的一行提示。底色用主題的 surface 加透明度，任何遊戲畫面上都讀得到。 */
@Composable
private fun TvHint(text: String, modifier: Modifier = Modifier) {
    val colors = RemotePadTheme.colors
    Text(
        text = text,
        style = RemotePadTheme.type.body.localized(),
        color = colors.text,
        textAlign = TextAlign.Center,
        modifier = modifier
            .widthIn(max = HINT_MAX_WIDTH)
            .background(colors.surface.copy(alpha = HINT_ALPHA), RemotePadTheme.shapes.panel)
            .padding(horizontal = 20.dp, vertical = 12.dp),
    )
}

/**
 * 重連與喚醒遮罩（01 §5.5 的 TV 版）：與手機的 ReconnectVeil 同一個排版，
 * 字級放大到 3 公尺外讀得到，按鈕換成 D-Pad 可聚焦的 [TvButton]。
 */
@Composable
private fun TvReconnectVeil(reconnecting: StreamPhase.Reconnecting, onEnd: () -> Unit) {
    val colors = RemotePadTheme.colors
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.surface.copy(alpha = VEIL_ALPHA)),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier.padding(rememberTvOverscan()),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(RemotePadDimens.labelGap),
        ) {
            CircularProgressIndicator(
                modifier = Modifier.width(RemotePadDimens.iconLarge),
                color = colors.primary,
            )
            Text(
                text = if (reconnecting.waking) {
                    stringResource(R.string.tv_stream_waking, reconnecting.attempt)
                } else {
                    stringResource(StreamR.string.stream_reconnecting, reconnecting.attempt, reconnecting.max)
                },
                style = RemotePadTheme.type.title.localized(),
                color = colors.text,
                textAlign = TextAlign.Center,
            )
            Text(
                text = if (reconnecting.waking) {
                    stringResource(R.string.tv_stream_waking_body)
                } else {
                    stringResource(endTitleRes(reconnecting.reason))
                },
                style = RemotePadTheme.type.body.localized(),
                color = colors.textSecondary,
                textAlign = TextAlign.Center,
                modifier = Modifier.widthIn(max = MESSAGE_MAX_WIDTH),
            )
            Spacer(modifier = Modifier.height(RemotePadDimens.labelGap))
            TvButton(text = stringResource(StreamR.string.stream_end_session), onClick = onEnd)
        }
    }
}

/**
 * TV 快捷面板（01 §5.3 的精簡版）：比例、效能疊層、結束會話。
 *
 * 手機面板的虛擬手柄、版面、截圖、麥克風、USB 手柄與切換控制器在 TV 上都用不到或沒有入口，
 * 全部拿掉；每一列都是 D-Pad 可聚焦的元件。打開時焦點落在目前選中的比例，
 * 而不是「結束會話」——連按確認鍵不該把串流按掉。
 */
@Composable
private fun TvQuickPanel(
    state: StreamUiState,
    onClose: () -> Unit,
    onScaling: (VideoScaling) -> Unit,
    onTogglePerformanceOverlay: (Boolean) -> Unit,
    onEnd: () -> Unit,
) {
    val colors = RemotePadTheme.colors
    val overscan = rememberTvOverscan()
    val direction = LocalLayoutDirection.current
    val initialFocus = remember { FocusRequester() }
    Row(modifier = Modifier.fillMaxSize()) {
        Spacer(modifier = Modifier.weight(1f))
        Column(
            modifier = Modifier
                .fillMaxHeight()
                .width(PANEL_WIDTH)
                .background(colors.surfaceElevated.copy(alpha = PANEL_ALPHA))
                // 面板底色貼齊螢幕右緣，內容才縮進 overscan；左側靠著畫面，不需要安全區
                .padding(
                    start = PANEL_INNER_PADDING,
                    end = overscan.calculateEndPadding(direction),
                    top = overscan.calculateTopPadding(),
                    bottom = overscan.calculateBottomPadding(),
                )
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = state.hostName.ifBlank { stringResource(StreamR.string.stream_panel_title) },
                style = RemotePadTheme.type.titleSmall.localized(),
                color = colors.text,
            )
            state.quality?.let { quality ->
                Text(
                    text = stringResource(StreamR.string.stream_quality_value, quality.height, quality.fps, quality.codec),
                    style = RemotePadTheme.type.number.localized(),
                    color = colors.primaryBright,
                )
            }

            PanelLabel(text = stringResource(StreamR.string.stream_panel_scaling))
            for ((scaling, label) in SCALING_OPTIONS) {
                val selected = state.scaling == scaling
                TvRow(
                    title = stringResource(label),
                    onClick = { onScaling(scaling) },
                    selected = selected,
                    modifier = if (selected) Modifier.focusRequester(initialFocus) else Modifier,
                )
            }

            // Pro 判斷沿用 ViewModel（未解鎖會要求開付費牆）；TV 上能串流就已經是 Pro，實際上不會觸發
            TvRow(
                title = stringResource(StreamR.string.stream_perf_overlay),
                subtitle = stringResource(StreamR.string.stream_perf_overlay_subtitle),
                value = stringResource(if (state.performanceOverlay) R.string.tv_stream_on else R.string.tv_stream_off),
                onClick = { onTogglePerformanceOverlay(!state.performanceOverlay) },
            )

            Spacer(modifier = Modifier.height(RemotePadDimens.labelGap))
            TvButton(
                text = stringResource(StreamR.string.stream_end_session),
                onClick = onEnd,
                modifier = Modifier.fillMaxWidth(),
                primary = true,
            )
            TvButton(
                text = stringResource(StreamR.string.stream_close_panel),
                onClick = onClose,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
    LaunchedEffect(Unit) { runCatching { initialFocus.requestFocus() } }
}

@Composable
private fun PanelLabel(text: String) {
    Text(
        text = text,
        style = RemotePadTheme.type.label.localized(),
        color = RemotePadTheme.colors.textMuted,
        modifier = Modifier.padding(top = 6.dp),
    )
}

/** 付費、等手柄、結束這三種整頁狀態共用的版型。 */
@Composable
private fun TvMessagePage(
    title: String,
    subtitle: String?,
    body: String,
    primaryText: String,
    onPrimary: () -> Unit,
    secondaryText: String? = null,
    onSecondary: () -> Unit = {},
) {
    val colors = RemotePadTheme.colors
    val primaryFocus = remember { FocusRequester() }
    TvPage(title = title, subtitle = subtitle) {
        Text(
            text = body,
            style = RemotePadTheme.type.body.localized(),
            color = colors.textSecondary,
            modifier = Modifier.widthIn(max = MESSAGE_MAX_WIDTH),
        )
        Spacer(modifier = Modifier.height(RemotePadDimens.sectionGap * 2))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            TvButton(
                text = primaryText,
                onClick = onPrimary,
                modifier = Modifier.focusRequester(primaryFocus),
                primary = true,
            )
            if (secondaryText != null) {
                TvButton(text = secondaryText, onClick = onSecondary)
            }
        }
    }
    // 整頁一出現就把焦點放在主要按鈕上，遙控器不必先按一下方向鍵才找得到焦點
    LaunchedEffect(title) { runCatching { primaryFocus.requestFocus() } }
}

/** 主機開了登入密碼時的 PIN 輸入，與手機頁同一組字串；TV 上輸入框會叫出系統的遙控器鍵盤。 */
@Composable
private fun TvLoginPinDialog(incorrect: Boolean, onSubmit: (String) -> Unit, onDismiss: () -> Unit) {
    var pin by remember { mutableStateOf("") }
    RpDialog(
        title = stringResource(StreamR.string.stream_login_pin_title),
        text = stringResource(StreamR.string.stream_login_pin_text),
        confirmText = stringResource(StreamR.string.stream_ok),
        onConfirm = { onSubmit(pin) },
        onDismissRequest = onDismiss,
        dismissText = stringResource(StreamR.string.stream_cancel),
        onDismiss = onDismiss,
        content = {
            RpTextField(
                value = pin,
                onValueChange = { pin = it.filter(Char::isDigit).take(LOGIN_PIN_LENGTH) },
                label = stringResource(StreamR.string.stream_login_pin_hint),
                isError = incorrect,
                errorText = stringResource(StreamR.string.stream_login_pin_incorrect),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                modifier = Modifier.fillMaxWidth(),
            )
        },
    )
}

private fun noticeRes(notice: StreamNotice): Int = when (notice) {
    StreamNotice.SCREENSHOT_SAVED -> StreamR.string.stream_screenshot_saved
    StreamNotice.SCREENSHOT_FAILED -> StreamR.string.stream_screenshot_failed
    StreamNotice.KEY_FRAME_REQUESTED -> StreamR.string.stream_key_frame_requested
    StreamNotice.HEVC_UNAVAILABLE -> StreamR.string.stream_notice_hevc_unavailable
    StreamNotice.HDR_UNAVAILABLE -> StreamR.string.stream_notice_hdr_unavailable
    StreamNotice.CODEC_PS4_H264 -> StreamR.string.stream_notice_codec_ps4_h264
    StreamNotice.FSR_UNAVAILABLE -> StreamR.string.stream_notice_fsr_unavailable
    StreamNotice.MIC_DENIED -> StreamR.string.stream_notice_mic_denied
    StreamNotice.MIC_FAILED -> StreamR.string.stream_notice_mic_failed
    StreamNotice.MIC_NOT_CONNECTED -> StreamR.string.stream_notice_mic_not_connected
}

private val SCALING_OPTIONS: List<Pair<VideoScaling, Int>> = listOf(
    VideoScaling.FIT to StreamR.string.stream_scaling_fit,
    VideoScaling.STRETCH to StreamR.string.stream_scaling_stretch,
    VideoScaling.CROP to StreamR.string.stream_scaling_crop,
)

/** 等購買完成時問 Pro 狀態的間隔。 */
private const val PRO_POLL_MILLIS = 1_500L

/** 返回鍵第二下的有效時間。 */
private const val BACK_CONFIRM_MILLIS = 2_000L

/** 首幀出來後「怎麼叫出快捷面板」提示停留多久。 */
private const val PANEL_HINT_MILLIS = 6_000L

private const val NOTICE_MILLIS = 4_000L
private const val LOGIN_PIN_LENGTH = 4

private const val HINT_ALPHA = 0.85f
private const val VEIL_ALPHA = 0.85f
private const val PANEL_ALPHA = 0.94f
private val HINT_MAX_WIDTH = 640.dp
private val MESSAGE_MAX_WIDTH = 640.dp
private val PANEL_WIDTH = 380.dp
private val PANEL_INNER_PADDING = 24.dp
