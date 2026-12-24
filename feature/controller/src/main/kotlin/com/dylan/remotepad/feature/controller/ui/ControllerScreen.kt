package com.dylan.remotepad.feature.controller.ui

import android.Manifest
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dylan.remotepad.core.data.prefs.InputPreferences
import com.dylan.remotepad.core.data.prefs.PadVisibility
import com.dylan.remotepad.core.session.QuitReason
import com.dylan.remotepad.core.session.QuitReasonCategory
import com.dylan.remotepad.core.session.QuitReasonText
import com.dylan.remotepad.core.ui.components.HudContentInset
import com.dylan.remotepad.core.ui.components.HudHoldToExit
import com.dylan.remotepad.core.ui.components.HudIconButton
import com.dylan.remotepad.core.ui.components.HudLinkStatus
import com.dylan.remotepad.core.ui.components.HudMenuChip
import com.dylan.remotepad.core.ui.components.HudScreenFrame
import com.dylan.remotepad.core.ui.components.HudStageBars
import com.dylan.remotepad.core.ui.components.hudSafeArea
import com.dylan.remotepad.core.ui.components.PrimaryButton
import com.dylan.remotepad.core.ui.components.RpPencilIcon
import com.dylan.remotepad.core.ui.theme.gridTexture
import com.dylan.remotepad.core.ui.components.RpDialog
import com.dylan.remotepad.core.ui.components.RpSnackbar
import com.dylan.remotepad.core.ui.components.RpTextField
import com.dylan.remotepad.core.ui.components.SecondaryButton
import com.dylan.remotepad.core.ui.components.SectionLabel
import com.dylan.remotepad.core.ui.components.SettingRow
import com.dylan.remotepad.core.ui.components.RpStatus
import com.dylan.remotepad.core.ui.components.TextActionButton
import com.dylan.remotepad.core.ui.input.GamepadCapture
import com.dylan.remotepad.core.ui.insets.ImmersiveEffect
import com.dylan.remotepad.core.ui.pad.PadCanvas
import com.dylan.remotepad.core.ui.insets.avoidCutoutAndGestures
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.localized
import com.dylan.remotepad.feature.controller.R
import com.dylan.remotepad.feature.controller.session.ControllerError
import com.dylan.remotepad.feature.controller.session.ControllerNotice
import com.dylan.remotepad.feature.controller.session.ControllerPhase
import com.dylan.remotepad.feature.controller.session.ControllerSessionViewModel
import kotlinx.coroutines.delay

/**
 * 控制器頁（01 §5.2、05 §9）：沉浸、固定深色、橫向；右側抽屜放佈局切換與快捷動作。
 */
@Composable
fun ControllerScreen(
    onExit: () -> Unit,
    onSwitchToStream: (hostId: String) -> Unit,
    onOpenEditor: (layoutId: String, landscape: Boolean) -> Unit,
    onOpenGamepads: () -> Unit = {},
    onOpenDoctor: (hostId: String) -> Unit = {},
    viewModel: ControllerSessionViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val pad by viewModel.padOutput.collectAsStateWithLifecycle()
    val colors = RemotePadTheme.colors
    val motion = RemotePadTheme.motion

    ImmersiveEffect(enabled = true, landscape = true)
    DisposableEffect(Unit) { onDispose { viewModel.close() } }

    val pauseOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(pauseOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_PAUSE) viewModel.releaseTouches()
        }
        pauseOwner.lifecycle.addObserver(observer)
        onDispose { pauseOwner.lifecycle.removeObserver(observer) }
    }

    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) viewModel.enableMicrophone() else viewModel.onMicrophoneDenied()
    }

    /** 抽屜與畫面 MIC 鍵共用：沒權限就先要權限（先切靜音，拿不到權限再提示）。 */
    val toggleMic: () -> Unit = {
        if (!viewModel.toggleMicMuted()) micPermission.launch(Manifest.permission.RECORD_AUDIO)
    }

    /*
     * 虛擬手柄上的 MIC 鍵（觸控板上方那顆）以前只把按壓狀態放進引擎輸出，全專案沒有消費者，
     * 按下去等於裝飾品（實機回饋 一-4）。這裡接上升緣，與抽屜那顆走同一條路。
     * 引擎每次組合都會回報布林值，所以要自己判斷「這一刻才按下」。
     */
    var micKeyWasPressed by remember { mutableStateOf(false) }
    LaunchedEffect(pad.micPressed) {
        if (pad.micPressed && !micKeyWasPressed) toggleMic()
        micKeyWasPressed = pad.micPressed
    }

    var confirmEnd by remember { mutableStateOf(false) }
    // 這台裝置的電量；沉浸頁看不到系統列，放在連線狀態下面（參考畫面同位置）
    val batteryPercent = rememberBatteryPercent()
    val exit: () -> Unit = {
        viewModel.close()
        onExit()
    }
    // 返回鍵不直接斷線：跟串流頁一樣先問一次，誤觸不會把遊戲打斷。
    BackHandler {
        when {
            state.drawerOpen -> viewModel.setDrawerOpen(false)
            state.locked -> Unit
            confirmEnd -> confirmEnd = false
            else -> confirmEnd = true
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.immersiveBackground)
            // 背景格線（參考畫面）：只有帶格線的主題會畫，其他主題是 no-op。
            // 控制器頁沒有影像，不需要蒙層；格線本身就夠讓黑底有層次。
            .gridTexture(),
    ) {
        // 實體手柄事件的接收點（拿著焦點就能收到，不必改 Activity）
        // 面板與對話框關掉之後要把焦點要回來，不然實體手柄會失效
        GamepadCapture(
            sink = viewModel,
            modifier = Modifier.align(Alignment.TopStart),
            focusKey = listOf(state.drawerOpen, state.locked, state.loginPinRequested),
        )

        // 底層：長按空白處開選單（跟串流頁同一個手勢）。
        // 放在畫布下面，沒被按鍵吃掉的觸控才會落到這裡。
        if (!state.locked) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        detectTapGestures(onLongPress = { viewModel.setDrawerOpen(true) })
                    },
            )
        }

        // 四角角標：沉浸頁的背景裝飾，畫在按鍵圖層「之前」（＝背後），所以不會切過按鍵。
        // 位置是安全區的四個角（參考畫面），頂部 HUD 與左下階段條都對齊這個邊界。
        // 常駐不淡出：控制器頁沒有影像，角標不擋任何東西。
        HudScreenFrame(modifier = Modifier.hudSafeArea())

        val layout = state.layout
        if (layout != null && state.virtualPadVisible) {
            PadCanvas(
                layout = layout,
                visual = pad.visual,
                alpha = state.padAlpha,
                onCanvasSize = viewModel::onCanvasSize,
                onPointer = viewModel::onPointer,
                // 觸控板旁那顆在 PS5 上叫 CREATE、PS4 上才是 SHARE（實機回饋 一-2）。
                // 主機世代來自 StoredHost，core-ui 不去猜。
                isPs5 = state.isPs5,
                // 手柄畫布用全螢幕，跟佈局編輯器的座標系一致；避開挖孔與手勢區
                // 是編輯器擺放時的限制，不在這裡再縮一次畫布（否則位置會整體偏移）。
                modifier = Modifier.fillMaxSize(),
            )
        } else if (layout != null && state.gamepads.isNotEmpty()) {
            Text(
                text = stringResource(R.string.controller_gamepad_active, state.gamepads.firstOrNull()?.name.orEmpty()),
                style = RemotePadTheme.type.body.localized(),
                color = colors.textSecondary,
                modifier = Modifier.align(Alignment.Center).padding(24.dp),
            )
        }

        // HUD：一列三段（左：連線狀態／中：目前佈局＋編輯／右：設定與按住退出）。
        //
        // 用一個 Row + weight 而不是三個絕對定位的群組：絕對定位在內容變寬時會互相重疊
        // （按住退出的進度線曾經被撐成整個畫面寬，把三組全擠到左邊）。
        // 常駐不淡出：以前連線 2.5 秒後自動讓開，實機上連線狀態、編輯與退出入口「自己不見了」，
        // 使用者不知道要點畫面叫回來。只在抽屜打開時讓位。
        // 退出用按住而不是點一下：沉浸頁沒有系統列，普通按鈕在玩遊戲時太容易誤觸。
        AnimatedVisibility(
            visible = !state.drawerOpen,
            enter = fadeIn(tween(motion.overlayInMillis)),
            exit = fadeOut(tween(motion.overlayOutMillis)),
            modifier = Modifier.fillMaxSize(),
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                // 與四角角標共用 hudSafeArea，左右再內縮一個角標長度：文字落在角標橫線之後
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.TopStart)
                        .hudSafeArea()
                        .padding(horizontal = HudContentInset),
                    verticalAlignment = Alignment.Top,
                ) {
                    val hostName = state.hostName.ifBlank { stringResource(R.string.controller_title) }
                    HudLinkStatus(
                        linkText = stringResource(R.string.controller_hud_link, hostName),
                        hostName = hostName,
                        // 連線中／失敗時第二行顯示階段文字（比電量重要），連上線才顯示電量
                        secondaryText = if (state.phase is ControllerPhase.Connected) {
                            batteryPercent?.let { stringResource(R.string.controller_hud_battery, it) }
                        } else {
                            phaseText(state.phase)
                        },
                        status = phaseStatus(state.phase),
                        // weight：主機名很長時省略，不會把右邊那一組擠出畫面
                        modifier = Modifier.weight(1f).padding(top = 4.dp, end = 12.dp),
                    )

                    // 右邊：設定晶片（目前佈局名，點了開抽屜）＋鉛筆（直接進編輯器）＋按住退出
                    // 間距小：晶片與按鈕外層已經各自帶了透明的點擊區
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val currentLayout = state.layout
                        HudMenuChip(
                            text = currentLayout?.name ?: stringResource(R.string.controller_menu),
                            onClick = { viewModel.setDrawerOpen(true) },
                        )
                        if (currentLayout != null) {
                            HudIconButton(
                                label = stringResource(R.string.controller_edit_layout),
                                onClick = { onOpenEditor(currentLayout.id, true) },
                                icon = { RpPencilIcon(it) },
                            )
                        }
                        HudHoldToExit(
                            text = stringResource(R.string.controller_hold_to_exit),
                            onExit = exit,
                        )
                    }
                }

                // 左下：連線階段條，落在左下角標的橫線之上
                HudStageBars(
                    filled = phaseStage(state.phase),
                    failed = phaseStatus(state.phase) == RpStatus.FAILED,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .hudSafeArea()
                        .padding(start = HudContentInset, bottom = 2.dp),
                )
            }
        }

        // 接上實體手柄時的提示：按鍵照常顯示，只告訴使用者手柄連上了；
        // 想邊看遊戲畫面邊用手柄玩的人多半是走錯頁，給一顆直接切到串流。
        // 停留一段時間自己收起，不長期壓在底部的按鍵上。
        LaunchedEffect(state.gamepadHint) {
            if (state.gamepadHint) {
                delay(GAMEPAD_HINT_MILLIS)
                viewModel.dismissGamepadHint()
            }
        }
        AnimatedVisibility(
            visible = state.gamepadHint && !state.drawerOpen,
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
                    text = stringResource(
                        R.string.controller_gamepad_connected_hint,
                        state.gamepads.firstOrNull()?.name.orEmpty(),
                    ),
                    style = RemotePadTheme.type.bodySmall.localized(),
                    color = colors.textSecondary,
                    modifier = Modifier.weight(1f, fill = false),
                )
                TextActionButton(
                    text = stringResource(R.string.controller_switch_stream),
                    onClick = {
                        viewModel.close()
                        onSwitchToStream(state.hostId)
                    },
                )
                TextActionButton(
                    text = stringResource(R.string.controller_ok),
                    onClick = viewModel::dismissGamepadHint,
                )
            }
        }

        // 鎖定時吃掉所有觸控。必須畫在解鎖按鈕「之前」：Compose 後畫的在上層，
        // 這層遮罩排在後面的話會連解鎖按鈕一起吃掉，鎖上就再也解不開。
        if (state.locked) {
            Box(modifier = Modifier.fillMaxSize().clickable(enabled = true, onClick = {}))
        }

        // 選單入口：鎖定時只留一顆解鎖按鈕（未鎖定時的入口在 HUD 上，
        // 以前那條 14dp 拉柄已移除，實機上找不到它）。
        if (state.locked) {
            TextActionButton(
                text = stringResource(R.string.controller_unlock),
                onClick = viewModel::toggleLock,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .avoidCutoutAndGestures()
                    .padding(horizontal = 12.dp, vertical = 4.dp),
            )
        }

        AnimatedVisibility(
            visible = state.drawerOpen,
            enter = fadeIn(tween(motion.overlayInMillis)) + slideInHorizontally(tween(motion.overlayInMillis)) { it },
            exit = fadeOut(tween(motion.overlayOutMillis)) + slideOutHorizontally(tween(motion.overlayOutMillis)) { it },
            modifier = Modifier.align(Alignment.CenterEnd),
        ) {
            ControllerDrawer(
                state = state,
                onClose = { viewModel.setDrawerOpen(false) },
                onSelectLayout = viewModel::selectLayout,
                onToggleRemote = viewModel::toggleRemoteLayout,
                onEditLayout = { onOpenEditor(state.layout?.id.orEmpty(), true) },
                onPadVisibility = viewModel::setPadVisibility,
                onPadAlpha = viewModel::setPadAlpha,
                onOpenGamepads = {
                    viewModel.setDrawerOpen(false)
                    onOpenGamepads()
                },
                onGyro = viewModel::setGyroEnabled,
                onHaptic = viewModel::setHapticStrength,
                onMic = toggleMic,
                onWake = viewModel::wakeHost,
                onSleep = viewModel::sleepHost,
                onHome = viewModel::goHome,
                onLock = viewModel::toggleLock,
                onSwitchToStream = {
                    viewModel.close()
                    onSwitchToStream(state.hostId)
                },
                onExit = exit,
            )
        }

        state.notice?.let { notice ->
            RpSnackbar(
                text = stringResource(
                    when (notice) {
                        ControllerNotice.WAKE_SENT -> R.string.controller_notice_wake_sent
                        ControllerNotice.WAKE_FAILED -> R.string.controller_notice_wake_failed
                        ControllerNotice.SLEEP_SENT -> R.string.controller_notice_sleep_sent
                        ControllerNotice.MIC_DENIED -> R.string.controller_notice_mic_denied
                        ControllerNotice.MIC_FAILED -> R.string.controller_notice_mic_failed
                        ControllerNotice.MIC_NOT_CONNECTED -> R.string.controller_notice_mic_not_connected
                    },
                ),
                actionText = stringResource(R.string.controller_ok),
                onAction = viewModel::dismissNotice,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .avoidCutoutAndGestures()
                    .padding(12.dp),
            )
        }

        ControllerDialogs(
            state = state,
            confirmEnd = confirmEnd,
            onCancelConfirm = { confirmEnd = false },
            onSubmitLoginPin = viewModel::submitLoginPin,
            onDismissLoginPin = viewModel::dismissLoginPin,
            onRetry = viewModel::retry,
            onOpenDoctor = onOpenDoctor,
            onExit = exit,
        )
    }
}

/** 階段的狀態點顏色：連上線綠、連線中黃、失敗或結束紅。 */
private fun phaseStatus(phase: ControllerPhase): RpStatus = when (phase) {
    ControllerPhase.Connected -> RpStatus.READY
    is ControllerPhase.Ended, is ControllerPhase.Failed -> RpStatus.FAILED
    else -> RpStatus.IDLE
}

/** 左下階段條亮幾段：載入／喚醒 1、連線中 2、連上 3；失敗時整組轉紅（段數不重要）。 */
private fun phaseStage(phase: ControllerPhase): Int = when (phase) {
    ControllerPhase.Loading, is ControllerPhase.Waking -> 1
    ControllerPhase.Connecting -> 2
    ControllerPhase.Connected -> 3
    is ControllerPhase.Ended, is ControllerPhase.Failed -> 3
}

/** 階段的文字；連上線之後 HUD 第二行改顯示電量，所以這裡只在非連線狀態用到。 */
@Composable
private fun phaseText(phase: ControllerPhase): String = when (phase) {
    ControllerPhase.Loading -> stringResource(R.string.controller_phase_loading)
    ControllerPhase.Connecting -> stringResource(R.string.controller_phase_connecting)
    is ControllerPhase.Waking -> stringResource(R.string.controller_phase_waking, phase.attempt)
    ControllerPhase.Connected -> stringResource(R.string.controller_phase_connected)
    is ControllerPhase.Ended -> stringResource(R.string.controller_phase_ended)
    is ControllerPhase.Failed -> stringResource(R.string.controller_phase_failed)
}

@Composable
private fun ControllerDrawer(
    state: com.dylan.remotepad.feature.controller.session.ControllerUiState,
    onClose: () -> Unit,
    onSelectLayout: (String) -> Unit,
    onToggleRemote: () -> Unit,
    onEditLayout: () -> Unit,
    onPadVisibility: (PadVisibility) -> Unit,
    onPadAlpha: (Float) -> Unit,
    onOpenGamepads: () -> Unit,
    onGyro: (Boolean) -> Unit,
    onHaptic: (Int) -> Unit,
    onMic: () -> Unit,
    onWake: () -> Unit,
    onSleep: () -> Unit,
    onHome: () -> Unit,
    onLock: () -> Unit,
    onSwitchToStream: () -> Unit,
    onExit: () -> Unit,
) {
    val colors = RemotePadTheme.colors
    Row(modifier = Modifier.fillMaxSize()) {
        // 左側透明區：點一下關抽屜
        Box(modifier = Modifier.weight(1f).fillMaxHeight().clickable(onClick = onClose))
        // 只避讓挖孔、不避手勢區：手勢區只攔邊緣滑動，算進去時橫屏上下左右各多空出 40dp 以上，
        // 內容被擠到只剩中間一小段（實機回饋）。寬度 340dp：300dp 時「切換到串流」會斷成兩行。
        Column(
            modifier = Modifier
                .width(DRAWER_WIDTH)
                .fillMaxHeight()
                .background(colors.surfaceElevated.copy(alpha = 0.92f))
                // 挖孔只避右側與上下：抽屜貼著右緣，鏡頭在左邊時挖孔寬度會被算成左內距
                .windowInsetsPadding(
                    WindowInsets.displayCutout.only(WindowInsetsSides.End + WindowInsetsSides.Vertical),
                )
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            // 表頭：主機名 + 關閉。關閉搬到這裡之後，底下那顆 CLOSE 就不需要了
            // （它與頂部的 EXIT 並排，被讀成「兩個退出」）
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = state.hostName.ifBlank { stringResource(R.string.controller_title) },
                    style = RemotePadTheme.type.titleSmall.localized(),
                    color = colors.text,
                    modifier = Modifier.weight(1f),
                )
                TextActionButton(
                    text = stringResource(R.string.controller_close_menu),
                    onClick = onClose,
                )
            }

            // 固定在頂部、不跟著捲動：退出以前埋在整個清單的最底下，找不到（實機回報）。
            // 一顆一列而不是兩欄：德語／俄語的「切換到串流」在兩欄寬度裡會斷成四行
            // （實機截圖上的 SWITCH / TO / STREAMI / NG）
            //
            // 主次對調（實機回饋 四-3）：結束連線不該是整頁最顯眼的動作——它只會被按一次，
            // 而且 HUD 上已經有按住退出；「切換到串流」才是在這個面板裡真的會反覆用到的那顆。
            // 位置不動：EXIT 仍排在第一列，習慣了它在頂部的人不必重新找。
            SecondaryButton(
                text = stringResource(R.string.controller_exit),
                onClick = onExit,
                modifier = Modifier.fillMaxWidth(),
            )
            PrimaryButton(
                text = stringResource(R.string.controller_switch_stream),
                onClick = onSwitchToStream,
                modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp),
            )

            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
            SectionLabel(text = stringResource(R.string.controller_section_layout))
            SettingRow(dense = true,
                title = stringResource(R.string.controller_remote_layout),
                subtitle = stringResource(R.string.controller_remote_layout_subtitle),
                onClick = onToggleRemote,
                trailing = { Switch(checked = state.remoteMode, onCheckedChange = { onToggleRemote() }) },
            )
            // 遠端模式下整份清單以前是「畫出來但全部 disable」，一整排灰字既佔位又解釋不了為什麼
            // （實機回饋 四-3）。改成隱藏清單、留一行說明：畫面短了，理由反而講清楚了。
            if (state.remoteMode) {
                Text(
                    text = stringResource(R.string.controller_layout_remote_note),
                    style = RemotePadTheme.type.bodySmall.localized(),
                    color = colors.textMuted,
                )
            } else {
                state.layouts.forEach { item ->
                    SettingRow(dense = true,
                        title = item.name,
                        value = if (item.id == state.layout?.id) stringResource(R.string.controller_layout_current) else null,
                        onClick = { onSelectLayout(item.id) },
                    )
                }
                SettingRow(dense = true, title = stringResource(R.string.controller_edit_layout), onClick = onEditLayout)
            }

            SectionLabel(
                text = stringResource(R.string.controller_section_gamepad),
                modifier = Modifier.padding(top = SECTION_TOP_PADDING),
            )
            if (state.gamepads.isEmpty()) {
                Text(
                    text = stringResource(R.string.controller_gamepad_none),
                    style = RemotePadTheme.type.bodySmall.localized(),
                    color = colors.textSecondary,
                )
            } else {
                state.gamepads.forEach { pad ->
                    SettingRow(dense = true,title = pad.name, subtitle = pad.deviceKey)
                }
            }
            SettingRow(dense = true,title = stringResource(R.string.controller_gamepad_mapping), onClick = onOpenGamepads)

            // 虛擬手柄三態：自動／永遠顯示／永遠隱藏。選「永遠顯示」時兩套手柄同時生效，
            // 觸控板、MIC 這些實體手柄沒有的鍵才有地方按。
            SectionLabel(
                text = stringResource(R.string.controller_virtual_pad),
                modifier = Modifier.padding(top = SECTION_TOP_PADDING),
            )
            // 縱向一列一顆：德語這類語言的「隱藏」放不進三等分的按鈕
            PadModeButton(
                text = stringResource(R.string.controller_pad_auto),
                selected = state.padVisibility == PadVisibility.AUTO,
                onClick = { onPadVisibility(PadVisibility.AUTO) },
                modifier = Modifier.fillMaxWidth(),
            )
            PadModeButton(
                text = stringResource(R.string.controller_pad_always),
                selected = state.padVisibility == PadVisibility.ALWAYS,
                onClick = { onPadVisibility(PadVisibility.ALWAYS) },
                modifier = Modifier.fillMaxWidth(),
            )
            PadModeButton(
                text = stringResource(R.string.controller_pad_hidden),
                selected = state.padVisibility == PadVisibility.HIDDEN,
                onClick = { onPadVisibility(PadVisibility.HIDDEN) },
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                text = stringResource(R.string.controller_virtual_pad_subtitle),
                style = RemotePadTheme.type.bodySmall.localized(),
                color = colors.textMuted,
            )
            Text(
                text = stringResource(R.string.controller_pad_alpha),
                style = RemotePadTheme.type.label.localized(),
                color = colors.textMuted,
            )
            Slider(
                value = state.padAlpha,
                onValueChange = onPadAlpha,
                valueRange = InputPreferences.MIN_PAD_ALPHA..InputPreferences.MAX_PAD_ALPHA,
                enabled = state.virtualPadVisible,
                modifier = Modifier.fillMaxWidth(),
            )

            SectionLabel(
                text = stringResource(R.string.controller_section_input),
                modifier = Modifier.padding(top = SECTION_TOP_PADDING),
            )
            SettingRow(dense = true,
                title = stringResource(R.string.controller_gyro),
                subtitle = stringResource(R.string.controller_gyro_subtitle),
                onClick = { onGyro(!state.gyroEnabled) },
                trailing = { Switch(checked = state.gyroEnabled, onCheckedChange = onGyro) },
            )
            SettingRow(dense = true,
                title = stringResource(R.string.controller_haptics),
                value = state.hapticStrength.toString(),
                onClick = { onHaptic((state.hapticStrength + 1) % (InputPreferences.MAX_BUTTON_HAPTIC_STRENGTH + 1)) },
            )
            SettingRow(dense = true,
                title = stringResource(R.string.controller_mic),
                value = stringResource(
                    when {
                        !state.micActive -> R.string.controller_mic_off
                        state.micMuted -> R.string.controller_mic_muted
                        else -> R.string.controller_mic_live
                    },
                ),
                onClick = onMic,
            )

            SectionLabel(
                text = stringResource(R.string.controller_section_actions),
                modifier = Modifier.padding(top = SECTION_TOP_PADDING),
            )
            SettingRow(dense = true,title = stringResource(R.string.controller_wake), onClick = onWake)
            SettingRow(dense = true,title = stringResource(R.string.controller_sleep), onClick = onSleep)
            SettingRow(dense = true,title = stringResource(R.string.controller_home), onClick = onHome)
            SettingRow(dense = true,title = stringResource(R.string.controller_lock), subtitle = stringResource(R.string.controller_lock_subtitle), onClick = onLock)
            }

            // 固定在底部、不跟著捲動：內容不多的時候下面原本是一整片空白（回饋 四-3）。
            // 兩邊都是既有字串，沒有新增 key：左邊是目前佈局、右邊是虛擬手柄模式。
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = state.layout?.let {
                        "${it.name} · ${stringResource(R.string.controller_layout_current)}"
                    }.orEmpty(),
                    style = RemotePadTheme.type.bodySmall.localized(),
                    color = colors.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = when (state.padVisibility) {
                        PadVisibility.AUTO -> stringResource(R.string.controller_pad_auto)
                        PadVisibility.ALWAYS -> stringResource(R.string.controller_pad_always)
                        PadVisibility.HIDDEN -> stringResource(R.string.controller_pad_hidden)
                    },
                    style = RemotePadTheme.type.bodySmall.localized(),
                    color = colors.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** 三態選擇的單顆按鈕：選中用主按鈕、其餘用次要按鈕（與快捷面板的比例選擇同一套語彙）。 */
@Composable
private fun PadModeButton(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (selected) {
        PrimaryButton(text = text, onClick = onClick, modifier = modifier)
    } else {
        SecondaryButton(text = text, onClick = onClick, modifier = modifier)
    }
}

/** 右側抽屜寬度。 */
private val DRAWER_WIDTH = 340.dp

/** 分區標題上方多留一點距離，讓抽屜裡的群組讀得出來（四-3）。 */
private val SECTION_TOP_PADDING = 8.dp

/** 「偵測到手柄」提示停留多久：夠讀完並決定要不要切串流，又不長期壓住底部按鍵。 */
private const val GAMEPAD_HINT_MILLIS = 8_000L

@Composable
private fun ControllerDialogs(
    state: com.dylan.remotepad.feature.controller.session.ControllerUiState,
    confirmEnd: Boolean,
    onCancelConfirm: () -> Unit,
    onSubmitLoginPin: (String) -> Unit,
    onDismissLoginPin: () -> Unit,
    onRetry: () -> Unit,
    onOpenDoctor: (hostId: String) -> Unit,
    onExit: () -> Unit,
) {
    if (state.loginPinRequested) {
        var pin by remember { mutableStateOf("") }
        RpDialog(
            title = stringResource(R.string.controller_login_pin_title),
            text = if (state.loginPinIncorrect) stringResource(R.string.controller_login_pin_incorrect) else "",
            confirmText = stringResource(R.string.controller_ok),
            onConfirm = { onSubmitLoginPin(pin) },
            onDismissRequest = onDismissLoginPin,
            dismissText = stringResource(R.string.controller_cancel),
            onDismiss = onDismissLoginPin,
            content = {
                RpTextField(
                    value = pin,
                    onValueChange = { pin = it.filter(Char::isDigit) },
                    label = stringResource(R.string.controller_login_pin_hint),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    modifier = Modifier.fillMaxWidth(),
                )
            },
        )
    }

    if (confirmEnd && state.phase !is ControllerPhase.Ended && state.phase !is ControllerPhase.Failed) {
        RpDialog(
            title = stringResource(R.string.controller_confirm_end_title),
            text = stringResource(R.string.controller_confirm_end_text),
            confirmText = stringResource(R.string.controller_exit),
            onConfirm = onExit,
            onDismissRequest = onCancelConfirm,
            dismissText = stringResource(R.string.controller_cancel),
            onDismiss = onCancelConfirm,
        )
    }

    when (val phase = state.phase) {
        is ControllerPhase.Ended -> RpDialog(
            title = stringResource(R.string.controller_ended_title),
            text = quitReasonText(phase.reason) + (phase.message?.let { "\n$it" } ?: ""),
            confirmText = stringResource(R.string.controller_retry),
            onConfirm = onRetry,
            onDismissRequest = onExit,
            dismissText = stringResource(R.string.controller_exit),
            onDismiss = onExit,
            // 連不上時最有用的一步是自我檢測：不用先退出再自己找連線醫生（二-12）
            content = {
                TextActionButton(
                    text = stringResource(R.string.controller_open_doctor),
                    onClick = { onOpenDoctor(state.hostId) },
                )
            },
        )

        is ControllerPhase.Failed -> RpDialog(
            title = stringResource(R.string.controller_failed_title),
            text = stringResource(
                when (phase.error) {
                    ControllerError.HOST_NOT_FOUND -> R.string.controller_error_not_found
                    ControllerError.HOST_NEEDS_REPAIR -> R.string.controller_error_needs_repair
                    ControllerError.HOST_NO_ADDRESS -> R.string.controller_error_no_address
                    ControllerError.START_FAILED -> R.string.controller_error_start_failed
                },
            ),
            confirmText = stringResource(R.string.controller_exit),
            onConfirm = onExit,
            onDismissRequest = onExit,
        )

        else -> Unit
    }
}

/**
 * 結束原因的文案。
 *
 * 分類只有 core-session 的 [QuitReasonText] 一份（回饋 二-12：以前三個模組各寫一份 when，
 * `PSN_REGIST_FAILED` 只有這一頁補上，串流頁還落在「原因不明」），這裡只把分類接到本模組的字串。
 */
@Composable
private fun quitReasonText(reason: QuitReason): String = when (QuitReasonText.categorize(reason)) {
    QuitReasonCategory.STOPPED -> stringResource(R.string.controller_quit_stopped)
    QuitReasonCategory.CONNECTION_REFUSED -> stringResource(R.string.controller_quit_refused)
    QuitReasonCategory.IN_USE -> stringResource(R.string.controller_quit_in_use)
    QuitReasonCategory.CRASH -> stringResource(R.string.controller_quit_crash)
    QuitReasonCategory.VERSION_MISMATCH -> stringResource(R.string.controller_quit_version)
    QuitReasonCategory.UNREACHABLE -> stringResource(R.string.controller_quit_unreachable)
    QuitReasonCategory.DISCONNECTED -> stringResource(R.string.controller_quit_disconnected)
    QuitReasonCategory.SHUTDOWN -> stringResource(R.string.controller_quit_shutdown)
    // 配對成功卻連不上的典型：主機沒登入 PSN／沒開遠端遊玩／app 用的帳號不同。
    // 以前這條落到「原因不明」，使用者完全無從下手（回饋 二-12）
    QuitReasonCategory.REGIST_FAILED -> stringResource(R.string.controller_quit_regist_failed)
    // 主機醒著但遠端遊玩開關關著；以前落到「原因不明」，還先白等 30 秒喚醒重試
    QuitReasonCategory.REMOTE_PLAY_OFF -> stringResource(R.string.controller_quit_remote_play_off)
    QuitReasonCategory.NONE,
    QuitReasonCategory.STREAM_INTERRUPTED,
    QuitReasonCategory.UNKNOWN,
    -> stringResource(R.string.controller_quit_unknown)
}
