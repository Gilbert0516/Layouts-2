package com.dylan.remotepad.feature.stream.ui

import android.Manifest
import android.graphics.Rect as AndroidRect
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.foundation.layout.union
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import androidx.window.layout.WindowLayoutInfo
import com.dylan.remotepad.core.ui.insets.findActivity
import com.dylan.remotepad.core.ui.insets.rememberIsInPictureInPictureMode
import com.dylan.remotepad.feature.stream.layout.Hinge
import com.dylan.remotepad.feature.stream.layout.LayoutRect
import com.dylan.remotepad.feature.stream.layout.StreamWindow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlin.math.roundToInt
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.IntentFilter
import android.hardware.usb.UsbManager
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dylan.remotepad.core.data.prefs.PerformanceOverlayStyle
import com.dylan.remotepad.core.data.prefs.VideoScaling
import com.dylan.remotepad.feature.stream.layout.CaptureStageLayout
import com.dylan.remotepad.core.media.StreamSurfaceView
import com.dylan.remotepad.core.session.RemoteDiagnostics
import com.dylan.remotepad.core.ui.components.HudContentInset
import com.dylan.remotepad.core.ui.components.HudHoldToExit
import com.dylan.remotepad.core.ui.components.HudLinkStatus
import com.dylan.remotepad.core.ui.components.RpSlidersIcon
import com.dylan.remotepad.core.ui.components.HudIconButton
import com.dylan.remotepad.core.ui.components.HudScreenFrame
import com.dylan.remotepad.core.ui.components.HudStageBars
import com.dylan.remotepad.core.ui.components.HudTopScrim
import com.dylan.remotepad.core.ui.components.RpStatus
import com.dylan.remotepad.core.ui.components.hudSafeArea
import com.dylan.remotepad.core.ui.components.RpDialog
import com.dylan.remotepad.core.ui.components.RpSnackbar
import com.dylan.remotepad.core.ui.components.RpTextField
import com.dylan.remotepad.core.ui.components.SecondaryButton
import com.dylan.remotepad.core.ui.components.TextActionButton
import com.dylan.remotepad.core.input.dualsense.DualSenseUsb
import com.dylan.remotepad.core.ui.input.GamepadCapture
import com.dylan.remotepad.core.ui.insets.ImmersiveEffect
import com.dylan.remotepad.core.ui.insets.avoidCutoutAndGestures
import com.dylan.remotepad.core.ui.pad.PadCanvas
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.localized
import com.dylan.remotepad.feature.stream.R
import com.dylan.remotepad.feature.stream.external.ExternalDisplayEffect
import com.dylan.remotepad.feature.stream.external.rememberExternalDisplay
import com.dylan.remotepad.feature.stream.remote.shareRemoteDiagnostics
import com.dylan.remotepad.feature.stream.session.ExternalDisplayState
import com.dylan.remotepad.feature.stream.session.StreamEndReason
import com.dylan.remotepad.feature.stream.session.StreamNotice
import com.dylan.remotepad.feature.stream.session.StreamPhase
import com.dylan.remotepad.feature.stream.session.StreamSessionViewModel
import com.dylan.remotepad.feature.stream.session.StreamStats
import com.dylan.remotepad.feature.stream.session.SurfaceTarget
import com.dylan.remotepad.feature.stream.session.StreamUiState
import com.dylan.remotepad.feature.stream.session.CopilotViewModel
import com.dylan.remotepad.feature.stream.session.CopilotVoiceHost
import com.dylan.remotepad.feature.stream.session.GuideViewModel
import com.dylan.remotepad.feature.stream.ui.guide.GuidePanel
import com.dylan.remotepad.core.copilot.guide.GuideSections
import android.net.Uri
import com.dylan.remotepad.core.copilot.voice.VoiceAction
import com.dylan.remotepad.feature.stream.hook.StreamHooksEntryPoint
import com.dylan.remotepad.feature.stream.ui.copilot.AskPrompt
import com.dylan.remotepad.feature.stream.ui.copilot.CopilotBar
import com.dylan.remotepad.feature.stream.ui.copilot.CopilotGuideIcon
import com.dylan.remotepad.feature.stream.ui.copilot.CopilotVoiceIcon
import com.dylan.remotepad.feature.stream.ui.copilot.copilotPadClearance
import com.dylan.remotepad.core.copilot.frame.FrameSource
import com.dylan.remotepad.core.copilot.gate.CopilotAvailability
import dagger.hilt.android.EntryPointAccessors
import android.graphics.Bitmap
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** HUD 出現後停留多久自動淡出；點畫面空白處會重新計時。 */
private const val HUD_AUTO_HIDE_MILLIS = 3_000L

/**
 * 串流頁（01 §4.3、§5.3、§5.5；05 §9 串流列）：沉浸、橫向、全黑底、螢幕常亮。
 *
 * 長按畫面呼出快捷面板；斷線時畫面凍結加重連遮罩；三次失敗給「連線醫生」。
 */
@Composable
fun StreamScreen(
    onExit: () -> Unit,
    /** 未解鎖的 Pro 功能被按下時呼叫（04 §5.5 的四個付費點之一）。 */
    onOpenPaywall: (source: String) -> Unit,
    onOpenDoctor: (hostId: String) -> Unit,
    onSwitchToController: (hostId: String) -> Unit,
    /**
     * AI 副駕駛的「去設定」（沒填 key、key 被拒時字幕條與快捷面板上的按鈕）。
     * 預設 no-op：設定頁在 app 模組，app 沒接之前按了沒反應。
     */
    onOpenCopilotSettings: () -> Unit = {},
    viewModel: StreamSessionViewModel = hiltViewModel(),
    /** 與 [viewModel] 同一個導航項目：一次串流會話一個 thread（docs/23/06 §3.3）。 */
    copilot: CopilotViewModel = hiltViewModel(),
    /** 攻略面板（docs/23/08）：同一個導航項目，一次串流會話一個。 */
    guide: GuideViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val copilotState by copilot.uiState.collectAsStateWithLifecycle()
    val guideState by guide.uiState.collectAsStateWithLifecycle()
    val pad by viewModel.padOutput.collectAsStateWithLifecycle()
    val colors = RemotePadTheme.colors
    val motion = RemotePadTheme.motion
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    ImmersiveEffect(enabled = true, landscape = true, keepScreenOn = true)

    // 直播（docs/28 §4.5、§7.2）：純淨模式而且有導播台可畫時才換版面；沒有任何 StreamStageHook 時退回一般版面
    val stageHooks = remember(context) {
        EntryPointAccessors.fromApplication(context.applicationContext, StreamHooksEntryPoint::class.java)
            .streamStageHooks()
    }
    val liveCaptureMode by viewModel.liveCaptureMode.collectAsStateWithLifecycle()
    val liveActive by viewModel.liveActive.collectAsStateWithLifecycle()
    val liveCanvasAspect by viewModel.liveCanvasAspect.collectAsStateWithLifecycle()
    val liveHdrHint by viewModel.liveHdrHint.collectAsStateWithLifecycle()
    val captureStageWanted = liveCaptureMode && stageHooks.isNotEmpty()
    // 純淨模式允許直向：疊一個不鎖方向的擁有者在上面，關掉時 pop 回下面那個橫向的。
    // 不改上面那一行的參數：換 key 等於 pop 再 push，會在一般串流裡多一次方向請求
    ImmersiveEffect(enabled = captureStageWanted, landscape = false, keepScreenOn = true)
    /*
     * 離開組合時不關會話（19 D1）。付費牆是蓋在這一頁上面的路由，以前這裡一 dispose 就 close()，
     * 使用者在面板點 Pro 檔位、買完回來，會話早就關了，什麼都套用不了。
     * 真正的離開各自明確 close()：按住退出、返回確認、結束對話框、重連遮罩的結束、切手柄模式、
     * 開連線醫生、關掉子母畫面小窗；其餘被移出堆疊的情況（小工具重新導航、Activity 結束）
     * 由 ViewModel 的 onCleared 收尾。TV 串流頁本來就是這個做法。
     * 這裡只放掉按著的鍵：畫面不在了，放開事件收不到。
     */
    DisposableEffect(Unit) {
        onDispose {
            viewModel.onScreenLeft()
            // 朗讀與答到一半的題目停掉；thread 留著，從付費牆回來還能追問
            copilot.onScreenLeft()
            // 攻略請求不取消（花了錢），只停計時
            guide.onScreenLeft()
        }
    }

    /*
     * 外接顯示（13）。有線 HDMI 與系統的無線投影在 Android 眼裡都是一個 presentation display，
     * 我們不分辨兩者——沒有可靠的公開 API 能做到，猜錯比不猜更糟（13 §2.4）。
     *
     * 接管與否由 ViewModel 決定（外接顯示收費且未購買才不接管，17 D10 起免費）；不接管時這裡什麼都不做，系統鏡像照常把整個
     * 手機畫面送到電視上，使用者看得到畫面，只是虛擬手柄也一起過去了。
     */
    val externalDisplay = rememberExternalDisplay(enabled = viewModel.externalDisplaySupported)
    LaunchedEffect(externalDisplay) {
        viewModel.onExternalDisplayChanged(externalDisplay != null)
    }
    // Pro 狀態沒有事件流：從付費牆回到前景時要主動重算，否則買完了畫面還留在手機上
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshExternalDisplay()
                // 面板上畫質檔位的 PRO 標籤同理：買完回來要立刻拿掉
                viewModel.refreshQualityState()
                // 被付費牆擋下的檔位與效能疊層：買了就自動套用，沒買就丟掉（19 D1）
                viewModel.resolvePendingProChoice()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    /*
     * 直播跟著頁面走（docs/28 §7.8 第一版）：Activity 停掉而且不在子母畫面就告訴引擎，回來再說一次。
     * 子母畫面裡關螢幕也會 ON_STOP，那時仍在小窗裡，不算離開；關掉小窗走的是 onDismissed → close()。
     */
    DisposableEffect(lifecycleOwner, context) {
        val activity = context.findActivity()
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP ->
                    if (activity?.isInPictureInPictureMode != true) viewModel.onHostBackgrounded()

                Lifecycle.Event.ON_START -> viewModel.onHostForegrounded()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    // 疊層掛鉤（直播面板）請串流頁代開付費牆（docs/28 §9.7）
    val currentOpenPaywall by rememberUpdatedState(onOpenPaywall)
    DisposableEffect(viewModel) {
        viewModel.setPaywallOpener { source -> currentOpenPaywall(source) }
        onDispose { viewModel.setPaywallOpener(null) }
    }
    // 電視上那個 SurfaceView：外接接管時 AI 取幀要從它拿，手機這面的 Surface 沒有在出畫面
    var externalView by remember { mutableStateOf<StreamSurfaceView?>(null) }
    ExternalDisplayEffect(
        display = externalDisplay,
        takeOver = state.externalActive,
        aspectRatio = state.aspectRatio,
        scaling = state.scaling,
        onSurfaceAvailable = { surface -> viewModel.onSurfaceAvailable(surface, SurfaceTarget.EXTERNAL) },
        onSurfaceDestroyed = { viewModel.onSurfaceDestroyed(SurfaceTarget.EXTERNAL) },
        onTakeOverFailed = viewModel::onExternalTakeOverFailed,
        onViewReady = { externalView = it },
    )

    // 子母畫面（01 §4.3，Pro）：只在這個路由組合期間生效，離開串流頁時 effect 會把自動進入關掉
    val inPip = rememberIsInPictureInPictureMode()
    var videoBounds by remember { mutableStateOf(Rect.Zero) }
    val pipHint = remember(videoBounds, state.aspectRatio) { pipSourceRect(videoBounds, state.aspectRatio) }
    val pip = PictureInPictureEffect(
        // 外接期間不進小窗：畫面根本不在手機上，縮一個空殼小窗只會讓人以為斷線了
        enabled = state.pipEnabled && state.ended == null && !state.externalActive,
        aspectRatio = state.aspectRatio,
        sourceRectHint = pipHint,
        // 使用者把小窗關掉：結束會話並退回首頁，下次打開 app 不會停在一個已經斷掉的串流頁
        onDismissed = {
            viewModel.close()
            onExit()
        },
    )

    // USB 權限要等系統廣播回來才知道結果；註冊在這裡而不是 ViewModel，
    // 因為 ViewModel 沒有生命週期可以配對註冊／取消註冊（02 §6）
    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(receiverContext: Context?, intent: Intent?) {
                if (intent?.action != DualSenseUsb.ACTION_USB_PERMISSION) return
                viewModel.onDualSensePermissionResult(
                    intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false),
                )
            }
        }
        ContextCompat.registerReceiver(
            context,
            receiver,
            IntentFilter(DualSenseUsb.ACTION_USB_PERMISSION),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        onDispose { runCatching { context.unregisterReceiver(receiver) } }
    }

    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) viewModel.enableMicrophone() else viewModel.onMicrophoneDenied()
    }

    /** 沒權限就先要權限（先切靜音，拿不到權限再提示），與控制器頁同一條路。 */
    val toggleMic: () -> Unit = {
        if (!viewModel.toggleMicMuted()) {
            // 權限對話框會讓頁面退到背景，系統分不出是不是使用者自己離開，先別縮成小窗
            pip.suppressUntilResume()
            micPermission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    /*
     * 虛擬手柄上的 MIC 鍵（觸控板上方那顆）以前只把按壓狀態放進引擎輸出，串流頁沒有任何
     * 消費者，按下去等於裝飾品（實機回饋 一-4；第一輪只補了控制器頁）。這裡接上升緣——
     * 引擎每次組合都會回報布林值，所以要自己判斷「這一刻才按下」。
     */
    var micKeyWasPressed by remember { mutableStateOf(false) }
    LaunchedEffect(pad.micPressed) {
        if (pad.micPressed && !micKeyWasPressed) toggleMic()
        micKeyWasPressed = pad.micPressed
    }

    var surfaceView by remember { mutableStateOf<StreamSurfaceView?>(null) }
    var confirmEnd by remember { mutableStateOf(false) }

    /** 快捷面板的截圖鍵與 AI 語音指令「截圖」共用。 */
    val takeScreenshot: () -> Unit = {
        val view = surfaceView
        if (view == null) {
            viewModel.onScreenshotResult(null)
        } else {
            scope.launch { viewModel.onScreenshotResult(captureStreamShot(context, view)) }
        }
    }

    /*
     * AI 語音（docs/23/06 §3.7、§3.8）。按麥克風前先確認 RECORD_AUDIO：沒有就先要（跟主機麥克風同一個權限），
     * 拒絕了這次會話就只留打字。辨識期間暫停主機麥克風的本機收音，結束接回；
     * 截圖、回首頁、主機麥克風切換這三條指令只有串流頁做得到，經 CopilotVoiceHost 交回來。
     */
    val copilotMicPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        copilot.onMicPermissionResult(granted)
    }
    val copilotMicDown: () -> Unit = {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            copilot.onMicDown()
        } else {
            pip.suppressUntilResume()
            copilotMicPermission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
    val currentTakeScreenshot by rememberUpdatedState(takeScreenshot)
    val currentToggleMic by rememberUpdatedState(toggleMic)
    DisposableEffect(copilot, viewModel) {
        val host = object : CopilotVoiceHost {
            override fun onVoiceStart() = viewModel.pauseMicrophoneForVoice()
            override fun onVoiceEnd() = viewModel.resumeMicrophoneAfterVoice()
            override fun onVoiceAction(action: VoiceAction) {
                when (action) {
                    VoiceAction.Screenshot -> currentTakeScreenshot()
                    VoiceAction.Home -> viewModel.goHome()
                    VoiceAction.MicToggle -> currentToggleMic()
                    // 按鍵脈衝與口述畫面在 CopilotViewModel 裡做完了
                    is VoiceAction.Buttons, VoiceAction.Describe -> Unit
                }
            }
        }
        copilot.attachVoiceHost(host)
        onDispose { copilot.detachVoiceHost(host) }
    }

    /*
     * AI 副駕駛的畫面來源（docs/23/06 §3.1）。外接接管時取電視上那個 View，否則取手機的；
     * 尺寸照影片比例縮到上限內（PixelCopy 自己縮放）。小窗裡不提供：拿到的是縮小的視窗。
     * 首幀出來之前回 null，免得把黑畫面送去問。
     */
    val captureView by rememberUpdatedState(if (state.externalActive) externalView else surfaceView)
    val captureAspect by rememberUpdatedState(state.aspectRatio)
    val captureReady by rememberUpdatedState(state.firstFrame && state.phase is StreamPhase.Streaming)
    val frameSource = remember {
        object : FrameSource {
            override suspend fun capture(maxWidth: Int, maxHeight: Int): Bitmap? {
                val view = captureView ?: return null
                if (!captureReady) return null
                val (width, height) = fitAspect(captureAspect, maxWidth, maxHeight)
                return captureBitmap(view, width, height)
            }
        }
    }
    DisposableEffect(frameSource, inPip) {
        if (!inPip) copilot.attachFrameSource(frameSource)
        onDispose { copilot.detachFrameSource(frameSource) }
    }
    LaunchedEffect(state.runningGame, state.isPs5) {
        copilot.setStreamContext(state.runningGame, state.isPs5)
        guide.setStreamContext(state.runningGame, state.isPs5)
    }
    // 攻略版型三節的當地語言標題（docs/23/08 §3.5）：語系換了會重傳
    val guideSections = GuideSections(
        summary = stringResource(R.string.copilot_guide_section_summary),
        prep = stringResource(R.string.copilot_guide_section_prep),
        steps = stringResource(R.string.copilot_guide_section_steps),
        pitfalls = stringResource(R.string.copilot_guide_section_pitfalls),
    )
    LaunchedEffect(guideSections) { guide.setSections(guideSections) }
    LaunchedEffect(inPip) { guide.onPipChanged(inPip) }
    // 語音沒命中指令 → 攻略面板（docs/23/08 §2.3）；攻略關掉時不掛，語音只收提問列
    DisposableEffect(copilot, guide, guideState.enabled) {
        copilot.onVoiceQuestion = if (guideState.enabled) guide::onVoiceText else null
        onDispose { copilot.onVoiceQuestion = null }
    }
    // 攻略面板與快捷面板互斥：面板一開（含語音打開）就收快捷面板
    LaunchedEffect(guideState.open) {
        if (guideState.open) viewModel.setPanelOpen(false)
        // 面板開著時語音從面板裡的按住說話鍵進來：不取幀、提問列辨識完就收回
        copilot.panelVoice = guideState.open
    }
    val openQuickPanel: () -> Unit = {
        guide.close()
        viewModel.setPanelOpen(true)
    }
    /** 來源與內文連結開外部瀏覽器；先壓住自動 PiP（是我們自己開的，不是使用者離開）。 */
    val openGuideUrl: (String) -> Unit = { url ->
        guide.onSourceOpened()
        pip.suppressUntilResume()
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
    // 疊層掛鉤（docs/23/06 §4.1）：公開建置是空集合
    val overlayHooks = remember(context) {
        EntryPointAccessors.fromApplication(context.applicationContext, StreamHooksEntryPoint::class.java)
            .streamOverlayHooks()
    }
    // 長按畫面開攻略面板（docs/23/08 §4）：AI 開著、有 key、攻略開關開著、不在小窗
    val longPressGuide by rememberUpdatedState(
        copilotState.longPress && copilotState.availability == CopilotAvailability.READY &&
            guideState.enabled && !inPip,
    )

    // 進 PiP 時收起面板與確認框：小窗裡點不到，放大回來也不該還掛著。
    LaunchedEffect(inPip) {
        if (inPip) {
            viewModel.setPanelOpen(false)
            confirmEnd = false
        }
    }

    // 視窗尺寸、邊襯與轉軸（01 §4.7）：分割版面由 ViewModel 算，這裡只負責量
    var rootSize by remember { mutableStateOf(IntSize.Zero) }
    val streamWindow = rememberStreamWindow(rootSize, inPip)
    LaunchedEffect(streamWindow) { viewModel.onWindowChanged(streamWindow) }

    // 純淨模式的版面切分（docs/28 §4.5）：小窗裡只留畫面，照一般版面；safeDrawing 只在這裡扣一次
    val captureStage = captureStageWanted && !inPip
    val captureLayout = if (captureStage) {
        val density = LocalDensity.current
        val direction = LocalLayoutDirection.current
        val safe = WindowInsets.safeDrawing
        CaptureStageLayout.plan(
            width = rootSize.width.toFloat(),
            height = rootSize.height.toFloat(),
            safeLeft = safe.getLeft(density, direction).toFloat(),
            safeTop = safe.getTop(density).toFloat(),
            safeRight = safe.getRight(density, direction).toFloat(),
            safeBottom = safe.getBottom(density).toFloat(),
            canvasAspect = liveCanvasAspect,
            gap = with(density) { CAPTURE_STAGE_GAP.toPx() },
        )
    } else {
        null
    }

    /**
     * HUD 自動淡出（實機回饋：HUD 應該三秒自動消失，點畫面非按鈕區域再出現）。
     *
     * 以前有虛擬手柄時 HUD 常駐（四-2、四-5），但頂部那一條漸層、四角角標與兩顆晶片一直壓在
     * 遊戲畫面上。現在不分有沒有虛擬手柄：出現後 [HUD_AUTO_HIDE_MILLIS] 淡出，點一下畫面空白處
     * 叫回來並重新計時；手指按在 HUD 的晶片或按住退出上時不計時，免得按到一半 HUD 消失、退出被取消。
     * 首幀出來前一律顯示，連線進度要看得到。快捷面板、重連遮罩、小窗在時讓位，讓位結束再亮一次。
     */
    var hudWakeTick by remember { mutableIntStateOf(0) }
    var hudAwake by remember { mutableStateOf(true) }
    var hudHeld by remember { mutableStateOf(false) }
    val hudBlocked = inPip || state.panelOpen || guideState.open || state.reconnecting != null
    LaunchedEffect(hudWakeTick, state.firstFrame, hudHeld) {
        hudAwake = true
        if (!state.firstFrame || hudHeld) return@LaunchedEffect
        delay(HUD_AUTO_HIDE_MILLIS)
        hudAwake = false
    }
    LaunchedEffect(hudBlocked) { if (!hudBlocked) hudWakeTick++ }
    val hudVisible = !hudBlocked && (!state.firstFrame || hudAwake)
    // HUD 第二行要顯示實測 fps，所以輪詢的啟停跟著它走：HUD 讓位且疊層關著時完全不跑（四-4）
    LaunchedEffect(hudVisible) { viewModel.setHudVisible(hudVisible) }
    // 入口曝光（每次會話一次）：HUD 上那兩顆鍵真的看得到才算
    val copilotEntryShown = copilotState.entryAvailable && hudVisible && !inPip && state.firstFrame
    LaunchedEffect(copilotEntryShown) { if (copilotEntryShown) copilot.onEntryShown() }

    val exit: () -> Unit = {
        copilot.endSession()
        viewModel.close()
        onExit()
    }
    BackHandler {
        when {
            guideState.open -> guide.close()
            copilotState.promptOpen -> copilot.closePrompt()
            copilotState.expanded -> copilot.collapse()
            state.panelOpen -> viewModel.setPanelOpen(false)
            confirmEnd -> confirmEnd = false
            else -> confirmEnd = true
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.immersiveBackground)
            .onSizeChanged { rootSize = it }
            /*
             * 點一下叫出 HUD、長按呼出快捷面板（01 §5.3）。掛在根節點而不是影片層：
             * 全螢幕的手柄畫布疊在影片層上面，Compose 的命中判定只給最上層的兄弟節點，
             * 掛在影片層時只要畫面上有虛擬手柄，點擊與長按就一次都收不到。
             * 根節點是所有子元件的祖先，Main 階段排在它們之後收事件；detectTapGestures 只認
             * 沒被吃掉的觸控，所以按在手柄鍵、HUD 晶片、快捷面板上的手指不會誤觸發。
             */
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = { hudWakeTick++ },
                    // AI 開著且「長按提問」開著時長按改成開攻略面板；快捷面板還有 HUD 的滑桿鍵可以開（docs/23/08 §4）
                    onLongPress = {
                        if (longPressGuide) {
                            guide.open()
                        } else {
                            openQuickPanel()
                        }
                    },
                )
            },
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            // 純淨模式：同一個 SurfaceView 縮進預覽框（框是合成畫布的比例），不另建第二個（docs/28 §4.5）
            val videoRect = if (captureStage) captureLayout?.preview else state.videoRect
            val density = LocalDensity.current
            // 疊加時畫面填滿（含挖孔區）；分割時縮進算好的矩形，不與手柄重疊（01 §4.7）。
            // 兩種都在這一層裁切，比例交給 SurfaceView，視窗改尺寸時跟著重新量
            val placement = if (videoRect == null) {
                Modifier.fillMaxSize()
            } else {
                Modifier
                    .offset { IntOffset(videoRect.left.roundToInt(), videoRect.top.roundToInt()) }
                    .size(
                        width = with(density) { videoRect.width.toDp() },
                        height = with(density) { videoRect.height.toDp() },
                    )
            }
            Box(
                modifier = placement
                    .clipToBounds()
                    // PiP 裡量到的是小窗尺寸，拿它當轉場起點只會讓下一次進小窗從錯的位置縮
                    .onGloballyPositioned { if (!inPip) videoBounds = it.boundsInWindow() },
                contentAlignment = Alignment.Center,
            ) {
                // 尺寸由 StreamSurface 依比例模式自己決定，這裡只負責置中與裁切
                // 外接接管時這個 SurfaceView 刻意留在組合裡，只是被 ExternalDisplayStage 蓋住：
                // 拔線時解碼器才有一個現成的目標可以立刻切回去，不必等 Compose 重組（13 §4.3）
                StreamSurface(
                    onSurfaceAvailable = { surface -> viewModel.onSurfaceAvailable(surface, SurfaceTarget.PHONE) },
                    onSurfaceDestroyed = { viewModel.onSurfaceDestroyed(SurfaceTarget.PHONE) },
                    // 純淨模式的預覽畫的是合成結果，比例跟著畫布、不裁不拉
                    scaling = if (captureStage) VideoScaling.FIT else state.scaling,
                    aspectRatio = if (captureStage) liveCanvasAspect else state.aspectRatio,
                    onViewReady = { surfaceView = it },
                )
                /*
                 * 畫面遮罩（四-6）：墊在影片之上、手柄之下，濃度由快捷面板的滑桿決定。
                 * 手柄自己的透明度上限 1.0 只能讓鍵更實，提不高它與亮色遊戲畫面的對比。
                 * 以前只在「手柄顯示中＋疊加版面」時畫、滑桿也跟著停用，實機上被讀成遮罩不能調；
                 * 現在只要調了就畫，範圍跟著影片區域走——分割版面下只壓暗畫面，不壓手柄那一側。
                 * 小窗裡不畫：縮小的畫面本來就難看清楚。
                 */
                if (state.padScrim > 0f && !inPip) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color.Black.copy(alpha = state.padScrim)),
                    )
                }
            }
        }

        // 畫面已經在電視上：把手機這一面蓋掉（底下的 SurfaceView 仍在，拔線時立刻切回）。
        // 位置在影片之上、虛擬手柄之下，手柄照常操作（13 §6 批次 2）
        if (state.externalActive && !inPip) {
            ExternalDisplayStage()
        }

        // 純淨模式的導播台（docs/28 §4.5）：預覽以外的空間整塊交給 feature-live。邊襯區已經在
        // CaptureStageLayout 裡扣掉了，modifier 只帶位置與尺寸，導播台不要再自己加 inset。
        // 一次只畫一個：集合正常只有 feature-live 那一個
        val consoleRect = captureLayout?.console
        if (captureStage && consoleRect != null && !consoleRect.isEmpty) {
            val density = LocalDensity.current
            stageHooks.first().Console(
                host = viewModel.overlayHost,
                modifier = Modifier
                    .offset { IntOffset(consoleRect.left.roundToInt(), consoleRect.top.roundToInt()) }
                    .size(
                        width = with(density) { consoleRect.width.toDp() },
                        height = with(density) { consoleRect.height.toDp() },
                    ),
            )
        }

        // 面板與對話框關掉之後要把焦點要回來，不然實體手柄會失效
        GamepadCapture(
            sink = viewModel,
            modifier = Modifier.align(Alignment.TopStart),
            focusKey = listOf(state.panelOpen, guideState.open, state.loginPinRequested, confirmEnd),
        )

        val layout = state.layout
        // 精簡模式無條件隱藏虛擬手柄（01 §4.3）：那是給外接手柄使用者的模式，
        // 而 PadVisibility.AUTO 在沒有實體手柄時還是會畫出來
        // PiP 小窗裡只留畫面（01 §4.3）：按鍵點不到，還會把整個小窗蓋住
        // 純淨模式不畫虛擬手把（docs/28 §4.5）：人看電視玩，實體手把的轉發照常
        if (layout != null && state.padVisible && !state.minimalMode && !inPip && !captureStage) {
            PadCanvas(
                layout = layout,
                isPs5 = state.isPs5,
                visual = pad.visual,
                alpha = state.padAlpha,
                onCanvasSize = viewModel::onCanvasSize,
                onPointer = viewModel::onPointer,
                // 同 ControllerScreen：畫布全螢幕，與編輯器同一個座標系。
                modifier = Modifier.fillMaxSize(),
            )
        }

        // 效能疊層（Pro，01 §4.3）：左上角，放在 HUD 連線狀態的下方，HUD 叫出來時不互相蓋住。
        // 數字自己收（四-4）：它每秒變一次，放在 uiState 裡會把整頁連同影片層一起重組。
        if (state.performanceOverlay && !inPip) {
            PerformanceOverlaySlot(
                statsFlow = viewModel.stats,
                style = state.performanceOverlayStyle,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .hudSafeArea()
                    .padding(start = HudContentInset, top = PERF_OVERLAY_TOP),
            )
        }

        val connectingShown = state.connecting && !state.firstFrame
        if (connectingShown) {
            if (inPip) {
                PipStatusLine(text = stringResource(R.string.stream_connecting), modifier = Modifier.align(Alignment.Center))
            } else {
                ConnectingIndicator(modifier = Modifier.align(Alignment.Center))
            }
        }

        // 主機畫面不能串流（27 A3）：放在畫面正中、HUD 之下。上方是 HUD 與副駕駛／攻略入口，
        // 下方是字幕條、提問列與提示條，正中是主機那一塊黑掉的畫面本身，兩邊都不擋。
        // 連線中（RP-Prohibit 在連線階段就會報）錯開到轉圈的下方；沒有按鈕、不收觸控，底下的手柄照常按。
        // 面板、攻略、重連遮罩、結束頁在時讓位，小窗裡不畫
        AnimatedVisibility(
            visible = state.cantDisplay && !inPip && state.reconnecting == null && state.ended == null &&
                !state.panelOpen && !guideState.open,
            enter = fadeIn(tween(motion.overlayInMillis)),
            exit = fadeOut(tween(motion.overlayOutMillis)),
            modifier = Modifier
                .align(Alignment.Center)
                .offset(y = if (connectingShown) CANT_DISPLAY_CONNECTING_OFFSET else 0.dp),
        ) {
            RpSnackbar(
                text = stringResource(R.string.stream_cant_display),
                modifier = Modifier
                    .avoidCutoutAndGestures()
                    .padding(horizontal = 24.dp)
                    .widthIn(max = CANT_DISPLAY_MAX_WIDTH),
            )
        }

        // HUD（與控制器頁同一套）：左上連線狀態（第二行是畫質，連線中顯示進度）、
        // 右上快捷面板晶片與按住退出、四角角標、左下階段條。
        // 出現三秒後淡出、點畫面空白處叫回；快捷面板或重連遮罩出現時讓位（四-4）。
        //
        // 蒙層只墊頂部一條漸層：HUD 的字要在亮的遊戲畫面上讀得到，
        // 但全螢幕蒙層會把整個遊戲壓暗，所以不做。
        AnimatedVisibility(
            visible = hudVisible,
            enter = fadeIn(tween(motion.overlayInMillis)),
            exit = fadeOut(tween(motion.overlayOutMillis)),
            modifier = Modifier.fillMaxSize(),
        ) {
            StreamHud(
                state = state,
                statsFlow = viewModel.stats,
                onOpenPanel = openQuickPanel,
                onExit = exit,
                onControlsHeld = { hudHeld = it },
                copilotEntry = copilotState.entryAvailable,
                copilotVoice = copilotState.voiceEntry,
                onCopilotMicDown = copilotMicDown,
                onCopilotMicUp = copilot::onMicUp,
                copilotGuide = copilotState.entryAvailable && guideState.enabled,
                guideBusy = guideState.busy,
                onCopilotGuide = guide::toggle,
            )
        }

        // 接上實體手柄時的並存提示（一-1）：AUTO 的預設是「有手柄就藏起虛擬手柄」，
        // 使用者看到的是二選一。第一次接上手把時問一次，問過就不再出現。
        // 控制器頁不藏按鍵，改用自己的「偵測到手柄」提示，所以這個偏好只剩串流頁在用。
        AnimatedVisibility(
            visible = state.padCoexistHint && !state.panelOpen && !inPip &&
                state.externalDisplay == ExternalDisplayState.NONE && !captureStage,
            enter = fadeIn(tween(motion.overlayInMillis)),
            exit = fadeOut(tween(motion.overlayOutMillis)),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .avoidCutoutAndGestures()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.stream_pad_coexist_hint),
                    style = RemotePadTheme.type.bodySmall.localized(),
                    color = colors.textSecondary,
                    modifier = Modifier.weight(1f, fill = false),
                )
                TextActionButton(
                    text = stringResource(R.string.stream_pad_coexist_action),
                    onClick = viewModel::acceptPadCoexist,
                )
                TextActionButton(
                    text = stringResource(R.string.stream_pad_coexist_dismiss),
                    onClick = viewModel::dismissPadCoexistHint,
                )
            }
        }

        // AI 副駕駛的字幕條與提問列（docs/23/06 §3.2、§3.9）：在手柄與 HUD 之上、重連遮罩與面板之下；
        // 停在畫面手柄底排控件的上方，不壓住正要按的鍵
        val copilotRoom = !inPip && state.reconnecting == null && state.ended == null && !state.panelOpen &&
            !guideState.open
        val copilotDensity = LocalDensity.current
        val padDrawn = layout != null && state.padVisible && !state.minimalMode && !inPip && !captureStage
        val barWidthPx = minOf(rootSize.width * COPILOT_BAR_WIDTH_FRACTION, with(copilotDensity) { COPILOT_BAR_MAX_WIDTH.toPx() })
        val promptWidthPx = minOf(rootSize.width * COPILOT_PROMPT_WIDTH_FRACTION, with(copilotDensity) { COPILOT_PROMPT_MAX_WIDTH.toPx() })
        val clearancePx = remember(layout, padDrawn, rootSize, barWidthPx, promptWidthPx) {
            if (!padDrawn) {
                0f
            } else {
                copilotPadClearance(
                    layout = layout,
                    canvasWidth = rootSize.width.toFloat(),
                    canvasHeight = rootSize.height.toFloat(),
                    barWidth = maxOf(barWidthPx, promptWidthPx),
                    gapPx = with(copilotDensity) { COPILOT_PAD_GAP.toPx() },
                )
            }
        }
        val copilotClearance = with(copilotDensity) { clearancePx.toDp() }
        CopilotBar(
            state = copilotState,
            visible = copilotRoom && copilotState.visible && !copilotState.promptOpen,
            width = with(copilotDensity) { barWidthPx.toDp() },
            bottomClearance = copilotClearance,
            onDismiss = copilot::dismiss,
            onExpand = copilot::expand,
            onCollapse = copilot::collapse,
            onOpenSettings = {
                copilot.dismiss()
                onOpenCopilotSettings()
            },
            modifier = Modifier.align(Alignment.BottomCenter),
        )
        AnimatedVisibility(
            visible = copilotRoom && copilotState.promptOpen,
            enter = fadeIn(tween(motion.overlayInMillis)),
            exit = fadeOut(tween(motion.overlayOutMillis)),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            AskPrompt(
                listening = copilotState.listening,
                partialText = copilotState.partialText,
                voiceEnabled = copilotState.voiceEntry,
                noSpeech = copilotState.noSpeech,
                micDenied = copilotState.micDenied,
                width = with(copilotDensity) { promptWidthPx.toDp() },
                bottomClearance = copilotClearance,
                onMicDown = copilotMicDown,
                onMicUp = copilot::onMicUp,
                onClose = copilot::closePrompt,
            )
        }

        // 攻略面板（docs/23/08 §2.2、§4）：字幕條與提問列之後、重連遮罩之前；靠右、從右滑入。
        // 左側畫面照常可操作，所以不鋪透明關閉區
        val guideWidth = with(copilotDensity) { minOf(GUIDE_PANEL_MAX_WIDTH.toPx(), rootSize.width * GUIDE_PANEL_WIDTH_FRACTION).toDp() }
        AnimatedVisibility(
            visible = guideState.open && !inPip,
            enter = fadeIn(tween(motion.overlayInMillis)) + slideInHorizontally(tween(motion.overlayInMillis)) { it },
            exit = fadeOut(tween(motion.overlayOutMillis)) + slideOutHorizontally(tween(motion.overlayOutMillis)) { it },
            modifier = Modifier.align(Alignment.CenterEnd),
        ) {
            GuidePanel(
                state = guideState,
                width = guideWidth,
                onClose = guide::close,
                onTab = guide::setTab,
                onGameName = guide::setGameName,
                onTopic = guide::setTopic,
                onQuickTopic = guide::useQuickTopic,
                onRefreshSuggestions = guide::refreshSuggestions,
                onSearch = guide::search,
                onCancel = guide::cancel,
                onToggleStep = guide::toggleStep,
                onSelectVersion = guide::selectVersion,
                onCopy = guide::copyText,
                onOpenUrl = openGuideUrl,
                onFollowUpText = guide::setFollowUpText,
                onAttachFrame = guide::setAttachFrame,
                onSendFollowUp = guide::sendFollowUp,
                onOpenRecent = guide::openRecent,
                onDeleteGuide = guide::deleteGuide,
                onOpenSettings = {
                    guide.close()
                    onOpenCopilotSettings()
                },
                voiceEnabled = copilotState.voiceEntry,
                listening = copilotState.listening,
                partialText = copilotState.partialText,
                noSpeech = copilotState.noSpeech,
                onVoiceTarget = guide::setVoiceTarget,
                onMicDown = copilotMicDown,
                onMicUp = copilot::onMicUp,
            )
        }

        state.reconnecting?.let { reconnecting ->
            if (inPip) {
                // 小窗裡只留一行進度：結束按鈕點不到，遮罩也會把凍結的畫面整個蓋掉
                PipStatusLine(
                    text = stringResource(R.string.stream_reconnecting, reconnecting.attempt, reconnecting.max),
                    modifier = Modifier.align(Alignment.Center),
                )
            } else {
                ReconnectVeil(
                    attempt = reconnecting.attempt,
                    max = reconnecting.max,
                    reasonText = stringResource(endTitleRes(reconnecting.reason)),
                    onEnd = exit,
                )
            }
        }

        AnimatedVisibility(
            visible = state.panelOpen && !inPip,
            enter = fadeIn(tween(motion.overlayInMillis)) + slideInHorizontally(tween(motion.overlayInMillis)) { it },
            exit = fadeOut(tween(motion.overlayOutMillis)) + slideOutHorizontally(tween(motion.overlayOutMillis)) { it },
            modifier = Modifier.align(Alignment.CenterEnd),
        ) {
            QuickPanel(
                state = state,
                onClose = { viewModel.setPanelOpen(false) },
                onScaling = viewModel::setScaling,
                onPadVisibility = viewModel::setPadVisibility,
                onPadAlpha = viewModel::setPadAlpha,
                onPadScrim = viewModel::setPadScrim,
                onLayoutMode = viewModel::setLayoutMode,
                onPadPreset = viewModel::setPadPreset,
                onCustomLayout = viewModel::selectCustomLayout,
                onResolution = { value -> viewModel.selectResolution(value) { source -> onOpenPaywall(source) } },
                onFps = { value -> viewModel.selectFps(value) { source -> onOpenPaywall(source) } },
                onApplyQuality = viewModel::applyQualityNow,
                onScreenshot = takeScreenshot,
                onTogglePerformanceOverlay = { wanted ->
                    viewModel.setPerformanceOverlay(wanted) { source -> onOpenPaywall(source) }
                },
                onPerformanceOverlayStyle = viewModel::setPerformanceOverlayStyle,
                onToggleMinimalMode = viewModel::setMinimalMode,
                onRequestDualSense = {
                    val manager = context.getSystemService(UsbManager::class.java)
                    val device = DualSenseUsb.find(context)
                    if (manager != null && device != null) {
                        // 系統的 USB 授權對話框同樣會讓頁面退到背景
                        pip.suppressUntilResume()
                        manager.requestPermission(device, DualSenseUsb.permissionIntent(context))
                    }
                },
                onRequestKeyFrame = viewModel::requestKeyFrame,
                onSwitchToController = {
                    viewModel.close()
                    onSwitchToController(state.hostId)
                },
                onEnd = exit,
                copilotAvailability = copilotState.availability,
                copilotGuide = guideState.enabled,
                onCopilotEnabled = copilot::setEnabled,
                onCopilotGuide = {
                    viewModel.setPanelOpen(false)
                    guide.open()
                },
                onCopilotDescribe = {
                    // 收起面板：字幕條在面板開著時讓位
                    viewModel.setPanelOpen(false)
                    copilot.describe()
                },
                onCopilotSettings = {
                    viewModel.setPanelOpen(false)
                    onOpenCopilotSettings()
                },
                // 直播面板是疊層掛鉤（feature-live）：沒有任何掛鉤時開了也沒人接，不畫這一格
                liveEntry = overlayHooks.isNotEmpty(),
                liveActive = liveActive,
                onGoLive = viewModel::openLivePanel,
            )
        }

        // 開播時這一場還是 HDR（docs/28 §7.2 第 7 點）：不自動重連，講明顏色會偏淡與怎麼修。
        // 一般提示（notice）在時讓它先，兩條不疊在同一個位置
        if (liveHdrHint && state.notice == null && !inPip) {
            RpSnackbar(
                text = stringResource(R.string.stream_live_hdr_notice),
                actionText = stringResource(R.string.stream_ok),
                onAction = viewModel::dismissLiveHdrHint,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .avoidCutoutAndGestures()
                    .padding(12.dp),
            )
        }

        state.notice?.takeIf { !inPip }?.let { notice ->
            RpSnackbar(
                text = stringResource(
                    when (notice) {
                        StreamNotice.SCREENSHOT_SAVED -> R.string.stream_screenshot_saved
                        StreamNotice.SCREENSHOT_FAILED -> R.string.stream_screenshot_failed
                        StreamNotice.KEY_FRAME_REQUESTED -> R.string.stream_key_frame_requested
                        StreamNotice.HEVC_UNAVAILABLE -> R.string.stream_notice_hevc_unavailable
                        StreamNotice.HDR_UNAVAILABLE -> R.string.stream_notice_hdr_unavailable
                        StreamNotice.CODEC_PS4_H264 -> R.string.stream_notice_codec_ps4_h264
                        StreamNotice.FSR_UNAVAILABLE -> R.string.stream_notice_fsr_unavailable
                        StreamNotice.MIC_DENIED -> R.string.stream_notice_mic_denied
                        StreamNotice.MIC_FAILED -> R.string.stream_notice_mic_failed
                        StreamNotice.MIC_NOT_CONNECTED -> R.string.stream_notice_mic_not_connected
                    },
                ),
                // 截圖成功時那顆按鈕變成「分享」：使用者要的是把畫面連同診斷資訊寄出去，
                // 而 mailto 不能帶附件，所以走系統分享面板（01 §4.3）
                actionText = stringResource(
                    if (notice == StreamNotice.SCREENSHOT_SAVED && state.pendingShot != null) {
                        R.string.stream_share
                    } else {
                        R.string.stream_ok
                    },
                ),
                onAction = {
                    val shot = state.pendingShot
                    if (notice == StreamNotice.SCREENSHOT_SAVED && shot != null) {
                        // 分享面板是我們自己開的，不是使用者離開 app，別縮成小窗
                        pip.suppressUntilResume()
                        shareShot(context, shot)
                        viewModel.clearPendingShot()
                    } else {
                        viewModel.dismissNotice()
                    }
                },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .avoidCutoutAndGestures()
                    .padding(12.dp),
            )
        }

        if (inPip) {
            // 對話框在小窗裡點不到；結束了就留一行原因，放大回來再給完整的對話框（狀態還在）
            state.ended?.takeIf { it.reason != StreamEndReason.USER_STOPPED }?.let { ended ->
                PipStatusLine(
                    text = stringResource(endTitleRes(ended.reason)),
                    modifier = Modifier.align(Alignment.Center),
                )
            }
        } else {
            StreamDialogs(
                state = state,
                confirmEnd = confirmEnd,
                onCancelConfirm = { confirmEnd = false },
                onSubmitLoginPin = viewModel::submitLoginPin,
                onDismissLoginPin = viewModel::dismissLoginPin,
                // 以前靠離開組合時關會話；現在明確關（19 D1），不必等轉場結束後的 onCleared
                onOpenDoctor = {
                    viewModel.close()
                    onOpenDoctor(state.hostId)
                },
                onExit = exit,
                liveActive = liveActive,
            )
        }

        // 偵測到螢幕但還沒購買：系統鏡像照常，這裡只說明 Pro 多給什麼（13 §4.4）
        AnimatedVisibility(
            visible = state.externalDisplay == ExternalDisplayState.LOCKED && !state.panelOpen && !inPip,
            enter = fadeIn(tween(motion.overlayInMillis)),
            exit = fadeOut(tween(motion.overlayOutMillis)),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            ExternalDisplayLockedBar(
                onUnlock = { viewModel.openExternalDisplayPaywall(onOpenPaywall) },
            )
        }

        // 第一次接管時的提示卡：第一行講電視的遊戲模式（13 §5.1），一生只出現一次
        AnimatedVisibility(
            visible = state.externalHint && !state.panelOpen && !inPip,
            enter = fadeIn(tween(motion.overlayInMillis)),
            exit = fadeOut(tween(motion.overlayOutMillis)),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            ExternalDisplayHintCard(onDismiss = viewModel::dismissExternalHint)
        }

        // 疊層掛鉤放最上層（docs/23/06 §4.1）；公開建置集合為空，這裡什麼都不畫。小窗裡不畫
        if (overlayHooks.isNotEmpty() && !inPip) {
            val host = viewModel.overlayHost
            overlayHooks.forEach { it.Content(host) }
        }
    }
}

/** 照影片比例縮進 [maxWidth]×[maxHeight]（AI 取幀，docs/23/06 §3.1）。 */
private fun fitAspect(aspectRatio: Float, maxWidth: Int, maxHeight: Int): Pair<Int, Int> {
    val ratio = if (aspectRatio > 0f) aspectRatio else 16f / 9f
    return if (ratio >= maxWidth.toFloat() / maxHeight) {
        maxWidth to (maxWidth / ratio).roundToInt().coerceAtLeast(1)
    } else {
        (maxHeight * ratio).roundToInt().coerceAtLeast(1) to maxHeight
    }
}

/** 字幕條寬度：畫面寬的這個比例，但不超過上限（兩側的搖桿與面鍵留給手指）。 */
private const val COPILOT_BAR_WIDTH_FRACTION = 0.46f
private val COPILOT_BAR_MAX_WIDTH = 560.dp

/** 提問列只剩麥克風、辨識狀態與關閉，和字幕條差不多寬。 */
private const val COPILOT_PROMPT_WIDTH_FRACTION = 0.5f
private val COPILOT_PROMPT_MAX_WIDTH = 560.dp

/** 攻略面板寬度：畫面寬的這個比例，但不超過上限（docs/23/08 §2.2）。 */
private const val GUIDE_PANEL_WIDTH_FRACTION = 0.45f
private val GUIDE_PANEL_MAX_WIDTH = 440.dp

/** 字幕條與底排控件之間的空隙。 */
private val COPILOT_PAD_GAP = 8.dp

/** 子母畫面小窗裡的一行狀態字（01 §4.3）。 */
@Composable
private fun PipStatusLine(text: String, modifier: Modifier = Modifier) {
    val colors = RemotePadTheme.colors
    Text(
        text = text,
        style = RemotePadTheme.type.label.localized(),
        color = colors.text,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier
            .background(colors.surface.copy(alpha = PIP_STATUS_ALPHA))
            .padding(horizontal = 8.dp, vertical = 4.dp),
    )
}

/**
 * 串流頁量到的視窗狀態（01 §4.7）。
 *
 * 邊襯取挖孔與系統手勢區（04 §5.2 沉浸頁規則）；大螢幕判斷與沉浸效果同一條 `sw600dp` 界線。
 */
@Composable
private fun rememberStreamWindow(size: IntSize, inPip: Boolean): StreamWindow {
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val configuration = LocalConfiguration.current
    val insets = WindowInsets.displayCutout.union(WindowInsets.systemGestures)
    val hinge = rememberHinge()
    return StreamWindow(
        width = size.width.toFloat(),
        height = size.height.toFloat(),
        safeLeft = insets.getLeft(density, direction).toFloat(),
        safeTop = insets.getTop(density).toFloat(),
        safeRight = insets.getRight(density, direction).toFloat(),
        safeBottom = insets.getBottom(density).toFloat(),
        largeScreen = configuration.smallestScreenWidthDp >= LARGE_SCREEN_MIN_WIDTH_DP,
        smallestWidthDp = configuration.smallestScreenWidthDp,
        hinge = hinge,
        gap = with(density) { SPLIT_GAP.toPx() },
        inPip = inPip,
    )
}

/**
 * 會把畫面隔開的轉軸：半開（桌面或書本模式），或本身就把畫面切成兩塊的鉸鏈。
 * 完全攤平的摺疊機不算，那時就是一台平板。座標是視窗座標，與畫布同一個原點。
 */
@Composable
private fun rememberHinge(): Hinge? {
    val activity = LocalContext.current.findActivity()
    val layoutInfo: Flow<WindowLayoutInfo?> = remember(activity) {
        activity?.let { WindowInfoTracker.getOrCreate(it).windowLayoutInfo(it) } ?: emptyFlow()
    }
    val info by layoutInfo.collectAsStateWithLifecycle(initialValue = null)
    val fold = info?.displayFeatures
        ?.filterIsInstance<FoldingFeature>()
        ?.firstOrNull { it.state == FoldingFeature.State.HALF_OPENED || it.isSeparating }
        ?: return null
    val bounds = fold.bounds
    return Hinge(
        bounds = LayoutRect(
            left = bounds.left.toFloat(),
            top = bounds.top.toFloat(),
            right = bounds.right.toFloat(),
            bottom = bounds.bottom.toFloat(),
        ),
        vertical = fold.orientation == FoldingFeature.Orientation.VERTICAL,
    )
}

/**
 * PiP 轉場的起點：畫面在視窗裡的位置，取與影片同比例的那一塊。
 * 系統要求提示矩形與小窗同比例，裁切或拉伸模式下容器比影片寬，直接給容器會被忽略。
 */
private fun pipSourceRect(bounds: Rect, aspectRatio: Float): AndroidRect? {
    if (bounds.width <= 0f || bounds.height <= 0f) return null
    val ratio = if (aspectRatio > 0f) aspectRatio else 16f / 9f
    val width = minOf(bounds.width, bounds.height * ratio)
    val height = width / ratio
    val left = bounds.left + (bounds.width - width) / 2f
    val top = bounds.top + (bounds.height - height) / 2f
    return AndroidRect(left.roundToInt(), top.roundToInt(), (left + width).roundToInt(), (top + height).roundToInt())
}

/** 大螢幕界線，與 ImmersiveEffect、資源限定詞 `sw600dp` 一致。 */
private const val LARGE_SCREEN_MIN_WIDTH_DP = 600

/** 分割版面裡畫面與手柄之間、以及它們與轉軸之間的空隙。 */
private val SPLIT_GAP = 12.dp

private const val PIP_STATUS_ALPHA = 0.8f

/**
 * HUD 本體（四-2、四-4、四-5）。
 *
 * 抽成獨立的 composable 是為了把「每秒變一次的實測數字」關在這一個重組範圍裡：
 * 它以前是 `StreamUiState` 的欄位，每秒一次的更新會讓整頁（含影片層與手柄畫布）重組。
 */
@Composable
private fun StreamHud(
    state: StreamUiState,
    statsFlow: StateFlow<StreamStats?>,
    onOpenPanel: () -> Unit,
    onExit: () -> Unit,
    /** 手指按在右上角晶片或按住退出上時為 true：這段時間 HUD 不自動淡出。 */
    onControlsHeld: (Boolean) -> Unit,
    /** 要不要畫 AI 副駕駛的麥克風鍵（docs/23/06 §3.2）。 */
    copilotEntry: Boolean = false,
    /** 麥克風鍵：沒有辨識服務或拒絕了麥克風權限時不畫（§3.7）。 */
    copilotVoice: Boolean = true,
    /** AI 麥克風鍵按下／放開（按住說話）。按著的期間 HUD 不淡出：鍵在同一列，走上面那個旁聽。 */
    onCopilotMicDown: () -> Unit = {},
    onCopilotMicUp: () -> Unit = {},
    /** 要不要畫攻略鍵（docs/23/08 §2.3）：AI 入口在、且 Remote Config 的攻略開關開著。 */
    copilotGuide: Boolean = false,
    /** 攻略請求進行中：攻略鍵右上角畫一個小圓點。 */
    guideBusy: Boolean = false,
    /** 攻略鍵：開／關攻略面板。 */
    onCopilotGuide: () -> Unit = {},
) {
    val stats by statsFlow.collectAsStateWithLifecycle()
    val currentOnControlsHeld by rememberUpdatedState(onControlsHeld)
    Box(modifier = Modifier.fillMaxSize()) {
        HudTopScrim(modifier = Modifier.align(Alignment.TopCenter))
        HudScreenFrame(modifier = Modifier.hudSafeArea())

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopStart)
                .hudSafeArea()
                .padding(horizontal = HudContentInset),
            verticalAlignment = Alignment.Top,
        ) {
            val hostName = state.hostName
            HudLinkStatus(
                linkText = stringResource(R.string.stream_hud_link, hostName),
                hostName = hostName,
                secondaryText = hudSecondaryText(state, stats),
                status = streamStatus(state),
                modifier = Modifier.weight(1f).padding(top = 4.dp, end = 12.dp),
            )
            // 間距小：晶片與按鈕外層已經各自帶了透明的點擊區
            Row(
                modifier = Modifier.pointerInput(Unit) {
                    // 只旁聽不吃事件（Initial 階段、不 consume），晶片與按住退出照常收到
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        currentOnControlsHeld(true)
                        try {
                            do {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                            } while (event.changes.any { it.pressed })
                        } finally {
                            // 手勢被取消（HUD 離開組合）也要放掉，否則 HUD 會永遠不淡出
                            currentOnControlsHeld(false)
                        }
                    }
                },
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // 只留圖示（實機回饋：帶字的晶片太佔位）。文字留在無障礙描述裡，
                // 樣式與控制器頁的編輯佈局鈕同一種
                if (copilotEntry && copilotVoice) {
                    val micDown by rememberUpdatedState(onCopilotMicDown)
                    val micUp by rememberUpdatedState(onCopilotMicUp)
                    // 按住說話：HudIconButton 只有點擊，按下與放開另外在 Initial 階段旁聽（不吃事件）
                    HudIconButton(
                        label = stringResource(R.string.copilot_hud_voice),
                        onClick = {},
                        icon = { CopilotVoiceIcon(it) },
                        modifier = Modifier.pointerInput(Unit) {
                            awaitEachGesture {
                                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                                micDown()
                                try {
                                    do {
                                        val event = awaitPointerEvent(PointerEventPass.Initial)
                                    } while (event.changes.any { it.pressed })
                                } finally {
                                    micUp()
                                }
                            }
                        },
                    )
                }
                if (copilotGuide) {
                    val busyColor = RemotePadTheme.colors.primary
                    HudIconButton(
                        label = stringResource(R.string.copilot_hud_guide),
                        onClick = onCopilotGuide,
                        icon = { tint ->
                            Box {
                                CopilotGuideIcon(tint)
                                if (guideBusy) {
                                    // 進行中的小圓點：面板關著時也看得到請求還在跑
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.TopEnd)
                                            .offset(x = 3.dp, y = (-3).dp)
                                            .size(GUIDE_BUSY_DOT)
                                            .background(busyColor, CircleShape),
                                    )
                                }
                            }
                        },
                    )
                }
                HudIconButton(
                    label = stringResource(R.string.stream_panel_title),
                    onClick = onOpenPanel,
                    icon = { RpSlidersIcon(it) },
                )
                // 按住本身就是確認，走完直接結束；返回鍵仍然先問一次
                HudHoldToExit(
                    text = stringResource(R.string.stream_hold_to_exit),
                    onExit = onExit,
                )
            }
        }

        HudStageBars(
            filled = streamStage(state),
            failed = state.ended != null,
            modifier = Modifier
                .align(Alignment.BottomStart)
                .hudSafeArea()
                .padding(start = HudContentInset, bottom = 2.dp),
        )
    }
}

/**
 * HUD 第二行（回饋 四-4）。
 *
 * 以前只顯示**設定值**，使用者問「現在到底跑在幾 fps」時這一行答不了；免費使用者更是只能
 * 看到自己選的檔位。量到實際輸出就顯示實際的——兩個數字本來就在本地（解碼器的輸出 fps 與
 * 輸出尺寸），不必動原生、也不是 Pro 的效能疊層那一套。量不到才退回設定值。
 */
@Composable
private fun hudSecondaryText(state: StreamUiState, stats: StreamStats?): String {
    val live = stats?.takeIf { state.firstFrame && it.fps > 0 && it.height > 0 }
    return when {
        live != null -> stringResource(R.string.stream_quality_live, live.fps, live.height)
        state.quality != null ->
            stringResource(
                R.string.stream_quality_value,
                state.quality.height,
                state.quality.fps,
                state.quality.codec,
            )

        else -> stringResource(R.string.stream_connecting)
    }
}

/** 效能疊層的收流層（四-4）：數字只在這裡收，不經過 `uiState`。 */
@Composable
private fun PerformanceOverlaySlot(
    statsFlow: StateFlow<StreamStats?>,
    style: PerformanceOverlayStyle,
    modifier: Modifier = Modifier,
) {
    val stats by statsFlow.collectAsStateWithLifecycle()
    stats?.let { PerformanceOverlay(stats = it, style = style, modifier = modifier) }
}

@Composable
private fun ConnectingIndicator(modifier: Modifier = Modifier) {
    val colors = RemotePadTheme.colors
    Column(
        modifier = modifier.avoidCutoutAndGestures(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(RemotePadDimens.labelGap),
    ) {
        CircularProgressIndicator(
            modifier = Modifier.width(RemotePadDimens.iconLarge),
            color = colors.primary,
        )
        Text(
            text = stringResource(R.string.stream_connecting),
            style = RemotePadTheme.type.label.localized(),
            color = colors.textSecondary,
        )
    }
}

@Composable
private fun StreamDialogs(
    state: StreamUiState,
    confirmEnd: Boolean,
    onCancelConfirm: () -> Unit,
    onSubmitLoginPin: (String) -> Unit,
    onDismissLoginPin: () -> Unit,
    onOpenDoctor: () -> Unit,
    onExit: () -> Unit,
    /** 直播中：結束確認多一句，講清楚直播會切到「馬上回來」（docs/28 §7.6）。 */
    liveActive: Boolean = false,
) {
    if (state.loginPinRequested) {
        var pin by remember { mutableStateOf("") }
        RpDialog(
            title = stringResource(R.string.stream_login_pin_title),
            text = stringResource(R.string.stream_login_pin_text),
            confirmText = stringResource(R.string.stream_ok),
            onConfirm = { onSubmitLoginPin(pin) },
            onDismissRequest = onDismissLoginPin,
            dismissText = stringResource(R.string.stream_cancel),
            onDismiss = onDismissLoginPin,
            content = {
                RpTextField(
                    value = pin,
                    onValueChange = { pin = it.filter(Char::isDigit).take(LOGIN_PIN_LENGTH) },
                    label = stringResource(R.string.stream_login_pin_hint),
                    isError = state.loginPinIncorrect,
                    errorText = stringResource(R.string.stream_login_pin_incorrect),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    modifier = Modifier.fillMaxWidth(),
                )
            },
        )
    }

    val ended = state.ended
    when {
        // 使用者自己結束不彈對話框
        ended != null && ended.reason != StreamEndReason.USER_STOPPED -> {
            val context = LocalContext.current
            // 遠端會話的「連不上」不能叫人確認同一個 Wi-Fi：那是本地的說法，遠端時講錯了
            val remoteUnreachable = ended.remote && ended.message == null &&
                ended.reason == StreamEndReason.UNREACHABLE
            // 原生給了說明時優先用它：那只發生在原生連分類都說不出來的時候，
            // 這種情況下罐頭文案是猜的，原生那句反而準（二-12）
            val body = ended.message ?: stringResource(
                if (remoteUnreachable) R.string.stream_end_unreachable_remote_body else endBodyRes(ended.reason),
            )
            // 遠端版「連不上」本身就講了 VPN 繞過名單，不再重複
            val text = if (ended.vpnHint && !remoteUnreachable) {
                body + "\n\n" + stringResource(R.string.stream_end_vpn_hint)
            } else {
                body
            }
            // 只有遠端會話有診斷記錄可分享；本地串流不走打洞，快照是別次的事
            val canShare = ended.remote && RemoteDiagnostics.latest != null
            val shareTitle = stringResource(R.string.stream_share_diagnostics)
            RpDialog(
                title = stringResource(endTitleRes(ended.reason)),
                text = text,
                confirmText = stringResource(R.string.stream_back_home),
                onConfirm = onExit,
                onDismissRequest = onExit,
                content = if (ended.canOpenDoctor || canShare) {
                    {
                        if (ended.canOpenDoctor) {
                            SecondaryButton(
                                text = stringResource(R.string.stream_open_doctor),
                                onClick = onOpenDoctor,
                            )
                        }
                        if (canShare) {
                            TextActionButton(
                                text = shareTitle,
                                onClick = { shareRemoteDiagnostics(context, shareTitle) },
                            )
                        }
                    }
                } else {
                    null
                },
            )
        }

        ended != null -> Unit

        confirmEnd -> RpDialog(
            title = stringResource(R.string.stream_confirm_end_title),
            text = if (liveActive) {
                stringResource(R.string.stream_confirm_end_text) + "\n\n" + stringResource(R.string.stream_confirm_end_live)
            } else {
                stringResource(R.string.stream_confirm_end_text)
            },
            confirmText = stringResource(R.string.stream_end_session),
            onConfirm = onExit,
            onDismissRequest = onCancelConfirm,
            dismissText = stringResource(R.string.stream_cancel),
            onDismiss = onCancelConfirm,
        )
    }
}

/** 狀態點顏色：出畫面綠、結束紅、其餘（載入、連線、重連）黃。 */
private fun streamStatus(state: StreamUiState): RpStatus = when {
    state.ended != null -> RpStatus.FAILED
    state.phase is StreamPhase.Streaming && state.firstFrame -> RpStatus.READY
    else -> RpStatus.IDLE
}

/** 左下階段條：載入 1、連線中／重連 2、首幀出來 3。 */
private fun streamStage(state: StreamUiState): Int = when (state.phase) {
    // 後兩個只有 TV 會出現（docs/11 批次 9），手機頁走不到
    StreamPhase.Loading, StreamPhase.WaitingForGamepad, StreamPhase.ProRequired -> 1
    StreamPhase.Connecting, is StreamPhase.Reconnecting -> 2
    StreamPhase.Streaming -> if (state.firstFrame) 3 else 2
    is StreamPhase.Ended -> 3
}

/** 純淨模式裡預覽與導播台之間的空隙（docs/28 §4.5）。 */
private val CAPTURE_STAGE_GAP = 8.dp

/** HUD 攻略鍵上進行中的小圓點。 */
private val GUIDE_BUSY_DOT = 6.dp

/** 效能疊層與頂部 HUD 之間的距離（HUD 列高 48dp 再留一點）。 */
private val PERF_OVERLAY_TOP = 56.dp

/** 「主機畫面不能串流」提示條的最大寬度：橫屏時不拉滿整條，留著兩側的手柄（27 A3）。 */
private val CANT_DISPLAY_MAX_WIDTH = 420.dp

/** 連線中轉圈還在時，提示條往下錯開的距離：轉圈加字約 64dp 高、置中，再留一點空隙。 */
private val CANT_DISPLAY_CONNECTING_OFFSET = 76.dp

/**
 * 結束原因 → 標題（重連遮罩也用同一組短句當原因說明）。
 *
 * 公開給 feature-tv：TV 串流頁的結束與重連文案與手機同一份，分類只在這裡寫一次。
 */
fun endTitleRes(reason: StreamEndReason): Int = when (reason) {
    StreamEndReason.USER_STOPPED -> R.string.stream_end_stopped_title
    StreamEndReason.IN_USE -> R.string.stream_end_in_use_title
    StreamEndReason.SHUTDOWN -> R.string.stream_end_shutdown_title
    StreamEndReason.VERSION_MISMATCH -> R.string.stream_end_version_title
    StreamEndReason.UNREACHABLE -> R.string.stream_end_unreachable_title
    StreamEndReason.DISCONNECTED -> R.string.stream_end_disconnected_title
    StreamEndReason.UNKNOWN -> R.string.stream_end_unknown_title
    StreamEndReason.REGIST_FAILED -> R.string.stream_end_regist_title
    StreamEndReason.REMOTE_PLAY_OFF -> R.string.stream_end_remote_play_off_title
    StreamEndReason.HOST_NOT_FOUND -> R.string.stream_end_not_found_title
    StreamEndReason.HOST_NEEDS_REPAIR -> R.string.stream_end_repair_title
    StreamEndReason.HOST_NO_ADDRESS -> R.string.stream_end_no_address_title
    StreamEndReason.STREAM_SETUP_FAILED -> R.string.stream_end_setup_failed_title
}

/** 結束原因 → 內文。與 [endTitleRes] 同樣公開給 feature-tv。 */
fun endBodyRes(reason: StreamEndReason): Int = when (reason) {
    StreamEndReason.USER_STOPPED -> R.string.stream_end_stopped_body
    StreamEndReason.IN_USE -> R.string.stream_end_in_use_body
    StreamEndReason.SHUTDOWN -> R.string.stream_end_shutdown_body
    StreamEndReason.VERSION_MISMATCH -> R.string.stream_end_version_body
    StreamEndReason.UNREACHABLE -> R.string.stream_end_unreachable_body
    StreamEndReason.DISCONNECTED -> R.string.stream_end_disconnected_body
    StreamEndReason.UNKNOWN -> R.string.stream_end_unknown_body
    StreamEndReason.REGIST_FAILED -> R.string.stream_end_regist_body
    StreamEndReason.REMOTE_PLAY_OFF -> R.string.stream_end_remote_play_off_body
    StreamEndReason.HOST_NOT_FOUND -> R.string.stream_end_not_found_body
    StreamEndReason.HOST_NEEDS_REPAIR -> R.string.stream_end_repair_body
    StreamEndReason.HOST_NO_ADDRESS -> R.string.stream_end_no_address_body
    StreamEndReason.STREAM_SETUP_FAILED -> R.string.stream_end_setup_failed_body
}

private const val LOGIN_PIN_LENGTH = 4
