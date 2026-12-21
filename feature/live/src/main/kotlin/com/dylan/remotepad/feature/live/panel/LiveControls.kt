package com.dylan.remotepad.feature.live.panel

import android.Manifest
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.roundToInt
import com.dylan.remotepad.core.live.api.CameraShape
import com.dylan.remotepad.core.live.api.Corner
import com.dylan.remotepad.core.live.api.LiveOrientation
import com.dylan.remotepad.core.live.api.LiveSettings
import com.dylan.remotepad.core.live.api.LiveState
import com.dylan.remotepad.core.live.api.LiveStats
import com.dylan.remotepad.core.live.api.NormRect
import com.dylan.remotepad.core.live.api.OutputStatus
import com.dylan.remotepad.core.live.api.PublishError
import com.dylan.remotepad.core.live.api.PublishPhase
import com.dylan.remotepad.core.live.api.SceneKind
import com.dylan.remotepad.core.live.api.ThermalLevel
import com.dylan.remotepad.core.live.platform.AdviceAction
import com.dylan.remotepad.core.live.platform.LiveDestination
import com.dylan.remotepad.core.live.platform.PlatformEntry
import com.dylan.remotepad.core.live.platform.PublishErrorAdvice
import com.dylan.remotepad.core.session.ProFeature
import com.dylan.remotepad.core.ui.components.RpMicIcon
import com.dylan.remotepad.core.ui.components.RpSegment
import com.dylan.remotepad.core.ui.components.RpSegmented
import com.dylan.remotepad.core.ui.components.RpStatus
import com.dylan.remotepad.core.ui.components.RpTextField
import com.dylan.remotepad.core.ui.components.SecondaryButton
import com.dylan.remotepad.core.ui.components.StatTileData
import com.dylan.remotepad.core.ui.components.StatTileRow
import com.dylan.remotepad.core.ui.components.StatusChip
import com.dylan.remotepad.core.ui.components.TextActionButton
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.currentLocale
import com.dylan.remotepad.core.ui.theme.localized
import com.dylan.remotepad.feature.live.R
import com.dylan.remotepad.feature.live.broadcast.BroadcastFields
import com.dylan.remotepad.feature.live.chat.LiveChatTab
import com.dylan.remotepad.feature.live.model.CameraPlacement
import com.dylan.remotepad.feature.live.model.LiveFormat
import com.dylan.remotepad.feature.live.model.LiveHealthRules
import com.dylan.remotepad.feature.live.model.LiveVerdict
import com.dylan.remotepad.feature.live.model.PlanRules
import com.dylan.remotepad.feature.live.model.OutputFixRules
import com.dylan.remotepad.feature.live.ui.displayName
import com.dylan.remotepad.feature.live.setup.DestinationKeyDialog
import com.dylan.remotepad.feature.live.setup.NoteBlock
import com.dylan.remotepad.feature.live.ui.CameraIcon
import com.dylan.remotepad.feature.live.ui.ClipIcon
import com.dylan.remotepad.feature.live.ui.openVideo
import com.dylan.remotepad.feature.live.ui.shareVideo
import com.dylan.remotepad.feature.live.ui.LevelMeter
import com.dylan.remotepad.feature.live.ui.LiveBodyText
import com.dylan.remotepad.feature.live.ui.LiveSectionTitle
import com.dylan.remotepad.feature.live.ui.LiveToggleRow
import com.dylan.remotepad.feature.live.ui.MicOffSlash
import com.dylan.remotepad.feature.live.ui.PauseIcon
import com.dylan.remotepad.feature.live.ui.QuickActionTile
import com.dylan.remotepad.feature.live.ui.ShieldIcon
import com.dylan.remotepad.feature.live.ui.StopIcon
import com.dylan.remotepad.feature.live.ui.label
import com.dylan.remotepad.feature.live.ui.openAppSettings
import com.dylan.remotepad.feature.live.ui.openSystemSettings
import com.dylan.remotepad.feature.live.ui.openWebPage
import com.dylan.remotepad.feature.live.ui.rememberPermissionGate
import com.dylan.remotepad.feature.live.ui.stringByName
import kotlinx.coroutines.delay

/**
 * 直播面板與導播台共用的控制項（docs/28 §4.4）：最上面一排快捷動作，下面四個分頁。
 * 面板（[LivePanel]）與導播台（`LiveConsole`）只是兩種外框，裡面都呼叫這裡。
 */

enum class LiveTab { STATUS, SCENE, AUDIO, CHAT }

// ---- 快捷動作 ----

/**
 * 麥克風、鏡頭、隱私遮罩、馬上回來、結束（docs/28 §4.4「常用動作放在面板最上面一排」）。
 * 鏡頭是 Pro（LIVE_OVERLAYS）：沒解鎖時掛 PRO、點了開付費牆，不改設定。
 */
@Composable
internal fun QuickActionsRow(
    viewModel: LivePanelViewModel,
    active: LiveState.Active,
    settings: LiveSettings,
    onOpenPaywall: (String) -> Unit,
    onEndRequest: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val mic = rememberPermissionGate(Manifest.permission.RECORD_AUDIO)
    val camera = rememberPermissionGate(Manifest.permission.CAMERA)
    val micOn = settings.audio.micToLive && !settings.audio.micMuted
    val cameraLocked = !viewModel.unlocked(ProFeature.LIVE_OVERLAYS)
    val effective by viewModel.effective.collectAsStateWithLifecycle()
    val clip by viewModel.clip.collectAsStateWithLifecycle()
    val replayOn = effective.replayBuffer
    val on = stringResource(R.string.live_state_on)
    val off = stringResource(R.string.live_state_off)
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            QuickActionTile(
                label = stringResource(R.string.live_quick_mic),
                active = micOn,
                stateText = if (micOn) on else off,
                onClick = {
                    // 開麥克風的兩條路（第一次進直播、取消靜音）都先確認權限：取消靜音時權限可能早被拔掉了。
                    // 拿到權限要告訴串流頁（onMicPermissionGranted），它才會補開擷取
                    when {
                        !settings.audio.micToLive -> mic.request {
                            viewModel.onMicPermissionGranted()
                            viewModel.setMicToLive(true)
                        }
                        settings.audio.micMuted -> mic.request {
                            viewModel.onMicPermissionGranted()
                            viewModel.setMicMuted(false)
                        }
                        else -> viewModel.setMicMuted(true)
                    }
                },
                modifier = Modifier.weight(1f),
            ) { tint ->
                Box(contentAlignment = Alignment.Center) {
                    RpMicIcon(color = tint, size = ICON)
                    if (!micOn) MicOffSlash(color = tint, size = ICON)
                }
            }
            QuickActionTile(
                label = stringResource(R.string.live_quick_camera),
                active = settings.camera.enabled && !cameraLocked,
                locked = cameraLocked,
                stateText = if (settings.camera.enabled && !cameraLocked) on else off,
                onClick = {
                    when {
                        cameraLocked -> viewModel.paywall(ProFeature.LIVE_OVERLAYS, onOpenPaywall)
                        settings.camera.enabled -> viewModel.setCameraEnabled(false)
                        else -> camera.request { viewModel.setCameraEnabled(true) }
                    }
                },
                modifier = Modifier.weight(1f),
            ) { tint -> CameraIcon(color = tint, size = ICON, off = !(settings.camera.enabled && !cameraLocked)) }
            QuickActionTile(
                label = stringResource(R.string.live_quick_privacy),
                active = active.privacyCover,
                stateText = if (active.privacyCover) on else off,
                onClick = { viewModel.setPrivacy(!active.privacyCover) },
                modifier = Modifier.weight(1f),
            ) { tint -> ShieldIcon(color = tint, size = ICON) }
            QuickActionTile(
                label = stringResource(R.string.live_quick_brb),
                active = active.scene == SceneKind.BRB,
                stateText = if (active.scene == SceneKind.BRB) on else off,
                onClick = viewModel::toggleBrb,
                modifier = Modifier.weight(1f),
            ) { tint -> PauseIcon(color = tint, size = ICON) }
            // 精彩回放開著才有「片段」：沒開的人多一顆按了沒用的鍵，只會擠掉其他五顆的字
            if (replayOn) {
                QuickActionTile(
                    label = stringResource(R.string.live_quick_clip),
                    active = clip == ClipUi.Saving,
                    onClick = viewModel::saveClip,
                    modifier = Modifier.weight(1f),
                ) { tint -> ClipIcon(color = tint, size = ICON) }
            }
            QuickActionTile(
                label = stringResource(R.string.live_quick_end),
                active = false,
                danger = true,
                onClick = onEndRequest,
                modifier = Modifier.weight(1f),
            ) { tint -> StopIcon(color = tint, size = ICON) }
        }
        val context = LocalContext.current
        if (mic.denied) {
            PermissionNote(stringResource(R.string.live_audio_mic_denied)) { context.openAppSettings() }
        }
        if (camera.denied) {
            PermissionNote(stringResource(R.string.live_camera_denied)) { context.openAppSettings() }
        }
        clip?.let { ClipResult(it, onDismiss = viewModel::dismissClip) }
    }
}

/** 「片段」的結果：成功給「打開／分享」，失敗一句話（docs/28 L8）。 */
@Composable
private fun ClipResult(clip: ClipUi, onDismiss: () -> Unit) {
    val context = LocalContext.current
    when (clip) {
        ClipUi.Saving -> LiveBodyText(stringResource(R.string.live_clip_saving), muted = false)
        ClipUi.Failed -> Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = stringResource(R.string.live_clip_failed),
                style = RemotePadTheme.type.bodySmall.localized(),
                color = RemotePadTheme.colors.error,
                modifier = Modifier.weight(1f),
            )
            TextActionButton(text = stringResource(R.string.live_action_close), onClick = onDismiss)
        }
        is ClipUi.Saved -> {
            val uri = remember(clip.contentUri) { clip.contentUri?.let { runCatching { Uri.parse(it) }.getOrNull() } }
            if (uri == null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    LiveBodyText(stringResource(R.string.live_clip_saved_folder), muted = false, modifier = Modifier.weight(1f))
                    TextActionButton(text = stringResource(R.string.live_action_close), onClick = onDismiss)
                }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LiveBodyText(stringResource(R.string.live_clip_saved), muted = false, modifier = Modifier.weight(1f))
                    TextActionButton(text = stringResource(R.string.live_action_open), onClick = { context.openVideo(uri) })
                    TextActionButton(text = stringResource(R.string.live_action_share), onClick = { context.shareVideo(uri) })
                }
            }
        }
    }
}

@Composable
private fun PermissionNote(text: String, onOpenSettings: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        LiveBodyText(text, muted = false)
        TextActionButton(text = stringResource(R.string.live_action_open_settings), onClick = onOpenSettings)
    }
}

// ---- 分頁 ----

/** [chatAvailable] 為 false 時沒有 Chat 分頁（[LivePanelViewModel.chatAvailable]）。 */
@Composable
internal fun LiveTabBar(
    selected: LiveTab,
    onSelect: (LiveTab) -> Unit,
    chatAvailable: Boolean,
    modifier: Modifier = Modifier,
) {
    val tabs = visibleTabs(chatAvailable)
    RpSegmented(
        segments = tabs.map { tab ->
            RpSegment(
                stringResource(
                    when (tab) {
                        LiveTab.STATUS -> R.string.live_tab_status
                        LiveTab.SCENE -> R.string.live_tab_scene
                        LiveTab.AUDIO -> R.string.live_tab_audio
                        LiveTab.CHAT -> R.string.live_tab_chat
                    },
                ),
            )
        },
        selectedIndex = tabs.indexOf(selected).coerceAtLeast(0),
        onSelect = { onSelect(tabs[it]) },
        modifier = modifier,
    )
}

internal fun visibleTabs(chatAvailable: Boolean): List<LiveTab> =
    if (chatAvailable) LiveTab.entries else LiveTab.entries - LiveTab.CHAT

/** 分頁被收起來時（遠端關了聊天、存下來的是 Chat）退回狀態分頁。 */
internal fun LiveTab.shownWith(chatAvailable: Boolean): LiveTab =
    if (this in visibleTabs(chatAvailable)) this else LiveTab.STATUS

/**
 * @param chatModifier 聊天分頁要有一段有界的高度（裡面是 LazyColumn）：面板給剩下的整段，導播台給固定高度
 * @param showBackgroundRow 狀態分頁底下的「熄屏繼續直播」；導播台自己把它放在省電黑屏旁邊，這裡就不重複
 */
@Composable
internal fun LiveTabContent(
    tab: LiveTab,
    viewModel: LivePanelViewModel,
    state: LiveState,
    stats: LiveStats,
    settings: LiveSettings,
    effective: LiveSettings,
    destinations: List<LiveDestination>,
    onOpenPaywall: (String) -> Unit,
    chatModifier: Modifier = Modifier,
    showBackgroundRow: Boolean = true,
) {
    when (tab) {
        LiveTab.STATUS -> StatusTab(viewModel, state, stats, settings, destinations, onOpenPaywall, showBackgroundRow)
        LiveTab.SCENE -> SceneTab(viewModel, state, settings, effective, effective.orientation, destinations, onOpenPaywall)
        LiveTab.AUDIO -> AudioTab(viewModel, state, stats, settings)
        LiveTab.CHAT -> LiveChatTab(modifier = chatModifier)
    }
}

// ---- 狀態 ----

@Composable
private fun StatusTab(
    viewModel: LivePanelViewModel,
    state: LiveState,
    stats: LiveStats,
    settings: LiveSettings,
    destinations: List<LiveDestination>,
    onOpenPaywall: (String) -> Unit,
    showBackgroundRow: Boolean,
) {
    val active = state as? LiveState.Active
    if (active == null) {
        LiveBodyText(stringResource(R.string.live_status_not_live), muted = false)
        StatusSettings(viewModel, settings, onOpenPaywall, showBackgroundRow)
        return
    }
    val colors = RemotePadTheme.colors
    val locale = currentLocale()
    Text(
        text = stringResource(LiveHealthRules.verdict(active, stats).textRes()),
        style = RemotePadTheme.type.titleSmall.localized(),
        color = colors.text,
    )
    val (bitrate, mbps) = LiveFormat.bitrate(stats.bitrateKbps, locale)
    val unitKbps = stringResource(R.string.live_unit_kbps)
    val unitMbps = stringResource(R.string.live_unit_mbps)
    StatTileRow(
        tiles = listOf(
            StatTileData(stringResource(R.string.live_stat_bitrate), bitrate, if (mbps) unitMbps else unitKbps),
            StatTileData(
                stringResource(R.string.live_stat_fps),
                String.format(locale, "%.0f", stats.encodedFps),
                stringResource(R.string.live_unit_fps),
            ),
            StatTileData(stringResource(R.string.live_stat_dropped), stats.droppedFrames.toString(), null),
        ),
        modifier = Modifier.fillMaxWidth(),
    )
    StatTileRow(
        tiles = listOf(
            StatTileData(stringResource(R.string.live_stat_queue), stats.queuedMs.toString(), stringResource(R.string.live_unit_ms)),
            StatTileData(stringResource(R.string.live_stat_temp), stringResource(stats.thermal.textRes()), null),
            StatTileData(stringResource(R.string.live_stat_quality), stats.effectiveQuality.label(), null),
        ),
        modifier = Modifier.fillMaxWidth(),
    )
    stats.viewers?.let { viewers ->
        Text(
            text = pluralStringResource(R.plurals.live_viewers_cd, viewers, viewers),
            style = RemotePadTheme.type.body.localized(),
            color = colors.textSecondary,
        )
    }

    if (active.outputs.isNotEmpty()) {
        LiveSectionTitle(stringResource(R.string.live_status_outputs))
        // 同播兩路、雙格式第二路都在這裡各一列（引擎每一路一個 OutputStatus）。Active 不帶「哪一路是主畫布」，
        // 用開播時記下的主目的地（lastDestinationIds，面板與精靈開播時都會寫）反推直式那一路
        val dualId = PlanRules.effectiveDual(settings.dualDestinationId, settings.lastDestinationIds)
            ?.takeIf { active.outputs.size > 1 }
        active.outputs.forEach { output ->
            OutputRow(
                viewModel,
                output,
                destinations.firstOrNull { it.id == output.destinationId },
                dualOrientation = if (output.destinationId == dualId) PlanRules.dualOrientation(settings.orientation) else null,
            )
        }
    }
    if (active.recording) {
        StatusChip(text = stringResource(R.string.live_status_recording), status = RpStatus.READY)
    }

    // 標題與分類：直播中改了也能送（docs/28 L6）
    val broadcast by viewModel.broadcast.ui.collectAsStateWithLifecycle()
    BroadcastFields(
        ui = broadcast,
        onTitle = viewModel.broadcast::onTitle,
        onQuery = viewModel.broadcast::onQuery,
        onPick = viewModel.broadcast::pickCategory,
        onRevertCategory = viewModel.broadcast::revertCategory,
        onSend = viewModel.broadcast::sendNow,
    )

    StatusSettings(viewModel, settings, onOpenPaywall, showBackgroundRow)
}

/** 狀態分頁底下的設定：精彩回放（Pro）與熄屏繼續直播。 */
@Composable
private fun StatusSettings(
    viewModel: LivePanelViewModel,
    settings: LiveSettings,
    onOpenPaywall: (String) -> Unit,
    showBackgroundRow: Boolean,
) {
    LiveSectionTitle(stringResource(R.string.live_settings_section))
    val replayUnlocked = viewModel.unlocked(ProFeature.LIVE_REPLAY)
    LiveToggleRow(
        title = stringResource(R.string.live_replay_toggle),
        subtitle = stringResource(R.string.live_replay_subtitle),
        checked = settings.replayBuffer && replayUnlocked,
        onCheckedChange = { viewModel.setReplay(it, onOpenPaywall) },
        locked = !replayUnlocked,
        onLocked = { viewModel.paywall(ProFeature.LIVE_REPLAY, onOpenPaywall) },
    )
    if (showBackgroundRow) BackgroundLiveRow(viewModel)
}

@Composable
private fun OutputRow(
    viewModel: LivePanelViewModel,
    output: OutputStatus,
    destination: LiveDestination?,
    dualOrientation: LiveOrientation? = null,
) {
    val colors = RemotePadTheme.colors
    val platform = viewModel.platform(output.platformId)
    val baseName = destination?.label ?: platform?.displayName() ?: output.platformId
    // 雙格式那一路標出方向，兩列同一個平台名時才分得出哪一列是直式
    val name = when (dualOrientation) {
        LiveOrientation.PORTRAIT -> stringResource(R.string.live_status_output_vertical, baseName)
        LiveOrientation.LANDSCAPE -> stringResource(R.string.live_status_output_landscape, baseName)
        null -> baseName
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.surface, RemotePadTheme.shapes.row)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = name,
                style = RemotePadTheme.type.body.localized(),
                color = colors.text,
                modifier = Modifier.weight(1f),
            )
            StatusChip(
                text = when (output.phase) {
                    PublishPhase.IDLE -> stringResource(R.string.live_phase_idle)
                    PublishPhase.CONNECTING -> stringResource(R.string.live_phase_connecting)
                    PublishPhase.PUBLISHING -> stringResource(R.string.live_phase_publishing)
                    PublishPhase.RECONNECTING -> stringResource(R.string.live_phase_reconnecting, output.reconnectAttempt)
                    PublishPhase.FAILED -> stringResource(R.string.live_phase_failed)
                    PublishPhase.CLOSED -> stringResource(R.string.live_phase_closed)
                },
                status = when (output.phase) {
                    PublishPhase.PUBLISHING -> RpStatus.READY
                    PublishPhase.FAILED -> RpStatus.FAILED
                    else -> RpStatus.IDLE
                },
            )
        }
        val error = output.error
        if (error != null && output.phase != PublishPhase.PUBLISHING) {
            OutputErrorFix(viewModel, output, error, destination, platform)
        }
    }
}

/**
 * 輸出錯誤的說明與按鈕（docs/33 §4.6）。動作清單照 core 的 `PublishErrorAdvice`（[OutputFixRules]）：
 * 「重新貼上金鑰」「修正伺服器位址」在 app 裡開小對話框，存好只重連這一路（`retryOutput`），
 * 其他平台與錄影不受影響；「開啟平台頁面」留成次要按鈕；被拒而平台有門檻時多一顆「看資格門檻」。
 */
@Composable
private fun OutputErrorFix(
    viewModel: LivePanelViewModel,
    output: OutputStatus,
    error: PublishError,
    destination: LiveDestination?,
    platform: PlatformEntry?,
) {
    val context = LocalContext.current
    // 錯誤說明先找平台代理放的字串（docs/28 §4.6），找不到用這裡的通用句
    val text = context.stringByName(PublishErrorAdvice.messageKey(error)) ?: stringResource(error.fallbackRes())
    LiveBodyText(text, muted = false)
    var showRequirement by rememberSaveable(output.destinationId) { mutableStateOf(false) }
    var fixAction by rememberSaveable(output.destinationId) { mutableStateOf<AdviceAction?>(null) }
    val requirement = context.stringByName(platform?.requirementKey) ?: platform?.fallbackNote
    val actions = OutputFixRules.actions(
        error = error,
        platform = platform,
        oneClick = destination?.accountId != null,
        hasRequirementText = requirement != null,
    ).filter { action ->
        // 目的地已經不在（被刪了）就沒有東西可以修，只剩看網路與門檻
        destination != null || !OutputFixRules.opensFixDialog(action)
    }
    val run: (AdviceAction) -> Unit = { action ->
        when (action) {
            AdviceAction.REPASTE_KEY, AdviceAction.EDIT_SERVER -> {
                fixAction = action
            }
            AdviceAction.CHECK_NETWORK -> context.openSystemSettings(Settings.ACTION_WIFI_SETTINGS)
            AdviceAction.SEE_REQUIREMENTS -> {
                showRequirement = !showRequirement
            }
            AdviceAction.RETRY -> viewModel.retryOutput(output.destinationId)
        }
    }
    val primary = actions.firstOrNull()
    if (primary != null) {
        SecondaryButton(text = actionLabel(primary), onClick = { run(primary) }, modifier = Modifier.fillMaxWidth())
    }
    // 次要：其餘動作，加上「開啟平台頁面」（要去平台拿新金鑰或看位址的時候）
    val keyPage = platform?.keyPageUrl?.takeIf { actions.any(OutputFixRules::opensFixDialog) }
    val others = actions.drop(1)
    if (others.isNotEmpty() || keyPage != null) {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            others.forEach { action -> TextActionButton(text = actionLabel(action), onClick = { run(action) }) }
            if (keyPage != null) {
                TextActionButton(
                    text = stringResource(R.string.live_key_open_page, platform?.displayName() ?: output.platformId),
                    onClick = { context.openWebPage(keyPage) },
                )
            }
        }
    }
    if (showRequirement && requirement != null) NoteBlock(requirement)

    val fixing = fixAction
    if (fixing != null && destination != null) {
        DestinationKeyDialog(
            destination = destination,
            platform = platform,
            editServer = fixing == AdviceAction.EDIT_SERVER,
            parse = viewModel::parseInput,
            looksLike = viewModel::looksLikeInput,
            onSave = { url, key, onDone ->
                viewModel.fixOutput(destination.id, url, key) { ok ->
                    onDone(ok)
                    if (ok) fixAction = null
                }
            },
            onDismiss = { fixAction = null },
        )
    }
}

/** 動作按鈕的字：core 放的字串（`AdviceAction.labelKey`），取不到用這裡的。 */
@Composable
internal fun actionLabel(action: AdviceAction): String {
    val context = LocalContext.current
    return context.stringByName(action.labelKey) ?: stringResource(
        when (action) {
            AdviceAction.REPASTE_KEY -> R.string.live_fix_new_key
            AdviceAction.EDIT_SERVER -> R.string.live_fix_check_url
            AdviceAction.CHECK_NETWORK -> R.string.live_fix_wifi
            AdviceAction.SEE_REQUIREMENTS -> R.string.live_fix_requirements
            AdviceAction.RETRY -> R.string.live_fix_retry
        },
    )
}

/** 結論句的字串（狀態分頁與導播台狀態列共用）。 */
internal fun LiveVerdict.textRes(): Int = when (this) {
    LiveVerdict.SMOOTH -> R.string.live_verdict_smooth
    LiveVerdict.CONNECTING -> R.string.live_verdict_connecting
    LiveVerdict.RECONNECTING -> R.string.live_verdict_reconnecting
    LiveVerdict.SOME_OUTPUT_FAILED -> R.string.live_verdict_some_failed
    LiveVerdict.ONLY_RECORDING -> R.string.live_verdict_only_recording
    LiveVerdict.HOST_AWAY -> R.string.live_verdict_host_away
    LiveVerdict.NETWORK_BITRATE -> R.string.live_verdict_network_bitrate
    LiveVerdict.NETWORK_FPS -> R.string.live_verdict_network_fps
    LiveVerdict.THERMAL_FPS -> R.string.live_verdict_thermal_fps
    LiveVerdict.THERMAL_CAMERA_SLOW -> R.string.live_verdict_thermal_camera_slow
    LiveVerdict.THERMAL_CAMERA_OFF -> R.string.live_verdict_thermal_camera_off
    LiveVerdict.THERMAL_SECOND_CANVAS_OFF -> R.string.live_verdict_thermal_second_off
    LiveVerdict.OVERHEATED -> R.string.live_verdict_overheated
    LiveVerdict.QUALITY_LOWERED -> R.string.live_verdict_quality_lowered
    LiveVerdict.ENCODER_BEHIND -> R.string.live_verdict_encoder_behind
}

private fun ThermalLevel.textRes(): Int = when (this) {
    ThermalLevel.NORMAL -> R.string.live_thermal_normal
    ThermalLevel.WARM -> R.string.live_thermal_warm
    ThermalLevel.HOT -> R.string.live_thermal_hot
    ThermalLevel.CRITICAL -> R.string.live_thermal_critical
}

internal fun com.dylan.remotepad.core.live.api.PublishError.fallbackRes(): Int = when (this) {
    com.dylan.remotepad.core.live.api.PublishError.BAD_URL -> R.string.live_err_bad_url
    com.dylan.remotepad.core.live.api.PublishError.DNS -> R.string.live_err_dns
    com.dylan.remotepad.core.live.api.PublishError.CONNECT_TIMEOUT -> R.string.live_err_timeout
    com.dylan.remotepad.core.live.api.PublishError.TLS -> R.string.live_err_tls
    com.dylan.remotepad.core.live.api.PublishError.HANDSHAKE -> R.string.live_err_handshake
    com.dylan.remotepad.core.live.api.PublishError.REJECTED -> R.string.live_err_rejected
    com.dylan.remotepad.core.live.api.PublishError.NETWORK_LOST -> R.string.live_err_network
    com.dylan.remotepad.core.live.api.PublishError.CLOSED_BY_SERVER -> R.string.live_err_closed
    com.dylan.remotepad.core.live.api.PublishError.MISSING_KEY -> R.string.live_err_missing_key
    com.dylan.remotepad.core.live.api.PublishError.UNKNOWN -> R.string.live_err_unknown
}

// ---- 畫面 ----

/**
 * 畫面設定的內容（版面、鏡頭、浮水印、場景卡片），給直播中的「場景」分頁以外的入口用：
 * 開播前檢查那一頁、設定頁的「畫面設定」。沒開播時「切場景」與「隱私遮罩」兩塊自己不畫。
 *
 * @param orientation 要調哪一張畫布；null 用目前生效的方向。鏡頭的位置橫直各記一份，
 *   設定頁讓使用者自己選要調哪一份
 */
@Composable
internal fun SceneSettingsContent(
    viewModel: LivePanelViewModel,
    onOpenPaywall: (String) -> Unit,
    orientation: LiveOrientation? = null,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val effective by viewModel.effective.collectAsStateWithLifecycle()
    val destinations by viewModel.destinations.collectAsStateWithLifecycle()
    SceneTab(viewModel, state, settings, effective, orientation ?: effective.orientation, destinations, onOpenPaywall)
}

/** @param orientation 觀眾那張畫布的方向；面板傳 `effective.orientation`（過了權益之後的方向） */
@Composable
private fun SceneTab(
    viewModel: LivePanelViewModel,
    state: LiveState,
    settings: LiveSettings,
    effective: LiveSettings,
    orientation: LiveOrientation,
    destinations: List<LiveDestination>,
    onOpenPaywall: (String) -> Unit,
) {
    val active = state as? LiveState.Active
    val proBadge = stringResource(com.dylan.remotepad.core.ui.R.string.rp_tag_pro)
    val overlaysUnlocked = viewModel.unlocked(ProFeature.LIVE_OVERLAYS)

    // 場景：只在直播中有意義（沒開播時引擎沒有畫面可以切）
    if (active != null) {
        LiveSectionTitle(stringResource(R.string.live_scene_section))
        val scenes = listOf(SceneKind.LIVE, SceneKind.STARTING, SceneKind.BRB, SceneKind.ENDED)
        RpSegmented(
            segments = scenes.map { RpSegment(stringResource(it.labelRes())) },
            selectedIndex = scenes.indexOf(active.scene).coerceAtLeast(0),
            onSelect = { viewModel.setScene(scenes[it]) },
        )
    }

    // 示意圖放最上面：下面每一項改了，這裡馬上看得到
    SceneSketchView(viewModel.sketch(effective, orientation), orientation)

    // 版面：照觀眾那張畫布的方向列
    val templates = viewModel.templates(orientation)
    if (templates.isNotEmpty()) {
        LiveSectionTitle(stringResource(R.string.live_layout_section))
        val selected = templates.indexOfFirst { it.id == settings.layoutId }.coerceAtLeast(0)
        RpSegmented(
            segments = templates.map { t ->
                RpSegment(
                    label = layoutName(t.id),
                    badge = proBadge.takeIf { t.needsOverlays && !overlaysUnlocked },
                )
            },
            selectedIndex = selected,
            onSelect = { index ->
                val t = templates[index]
                if (t.needsOverlays && !overlaysUnlocked) {
                    viewModel.paywall(ProFeature.LIVE_OVERLAYS, onOpenPaywall)
                } else {
                    viewModel.setLayout(t.id)
                }
            },
        )
    }

    CameraSection(viewModel, settings, orientation, overlaysUnlocked, onOpenPaywall)

    // 這一場（或沒開播時上次）的平台：同播含 Twitch 時要講疊加只畫 Twitch 的訊息（docs/28 §6.4）。
    // 沒有哪家的聊天室接得上（一鍵登入還沒開）就整塊不畫
    if (viewModel.chatAvailable) {
        val platformIds = active?.outputs?.map { it.platformId }
            ?: settings.lastDestinationIds.mapNotNull { id -> destinations.firstOrNull { it.id == id }?.platformId }
        ChatOverlaySection(viewModel, settings, orientation, overlaysUnlocked, platformIds, onOpenPaywall)
    }

    // 浮水印：免費層固定顯示、只能換角落（docs/28 §9.2）
    LiveSectionTitle(stringResource(R.string.live_watermark_section))
    val watermarkUnlocked = viewModel.unlocked(ProFeature.LIVE_NO_WATERMARK)
    LiveToggleRow(
        title = stringResource(R.string.live_watermark_toggle),
        subtitle = if (watermarkUnlocked) null else stringResource(R.string.live_watermark_free),
        checked = settings.watermarkEnabled || !watermarkUnlocked,
        onCheckedChange = viewModel::setWatermark,
        locked = !watermarkUnlocked,
        onLocked = { viewModel.paywall(ProFeature.LIVE_NO_WATERMARK, onOpenPaywall) },
    )
    if (settings.watermarkEnabled || !watermarkUnlocked) {
        CornerPicker(selected = settings.watermarkCorner, onSelect = viewModel::setWatermarkCorner)
    }

    // 場景卡片的字
    LiveSectionTitle(stringResource(R.string.live_cards_section))
    SceneTextField(stringResource(R.string.live_cards_starting), settings.sceneCards.startingText) {
        viewModel.setSceneText(SceneKind.STARTING, it)
    }
    SceneTextField(stringResource(R.string.live_cards_brb), settings.sceneCards.brbText) {
        viewModel.setSceneText(SceneKind.BRB, it)
    }
    SceneTextField(stringResource(R.string.live_cards_ended), settings.sceneCards.endedText) {
        viewModel.setSceneText(SceneKind.ENDED, it)
    }
    LiveBodyText(stringResource(R.string.live_cards_hint))

    if (active != null) {
        LiveSectionTitle(stringResource(R.string.live_privacy_section))
        LiveToggleRow(
            title = stringResource(R.string.live_privacy_toggle),
            subtitle = stringResource(R.string.live_privacy_subtitle),
            checked = active.privacyCover,
            onCheckedChange = viewModel::setPrivacy,
        )
    }
}

@Composable
private fun CameraSection(
    viewModel: LivePanelViewModel,
    settings: LiveSettings,
    orientation: LiveOrientation,
    unlocked: Boolean,
    onOpenPaywall: (String) -> Unit,
) {
    val context = LocalContext.current
    val gate = rememberPermissionGate(Manifest.permission.CAMERA)
    val camera = settings.camera
    LiveSectionTitle(stringResource(R.string.live_camera_section))
    LiveToggleRow(
        title = stringResource(R.string.live_camera_toggle),
        checked = camera.enabled && unlocked,
        onCheckedChange = { on ->
            if (on) gate.request { viewModel.setCameraEnabled(true) } else viewModel.setCameraEnabled(false)
        },
        locked = !unlocked,
        onLocked = { viewModel.paywall(ProFeature.LIVE_OVERLAYS, onOpenPaywall) },
    )
    if (gate.denied) {
        PermissionNote(stringResource(R.string.live_camera_denied)) { context.openAppSettings() }
    }
    if (!unlocked || !camera.enabled) return

    RpSegmented(
        segments = listOf(RpSegment(stringResource(R.string.live_camera_front)), RpSegment(stringResource(R.string.live_camera_back))),
        selectedIndex = if (camera.front) 0 else 1,
        onSelect = { viewModel.setCameraFront(it == 0) },
    )
    LiveToggleRow(stringResource(R.string.live_camera_mirror), camera.mirror, viewModel::setCameraMirror)
    LiveToggleRow(stringResource(R.string.live_camera_border), camera.border, viewModel::setCameraBorder)
    LiveSectionTitle(stringResource(R.string.live_camera_shape))
    val shapes = listOf(CameraShape.RECT, CameraShape.ROUNDED, CameraShape.CIRCLE)
    RpSegmented(
        segments = listOf(
            RpSegment(stringResource(R.string.live_shape_rect)),
            RpSegment(stringResource(R.string.live_shape_rounded)),
            RpSegment(stringResource(R.string.live_shape_circle)),
        ),
        selectedIndex = shapes.indexOf(camera.shape).coerceAtLeast(0),
        onSelect = { viewModel.setCameraShape(shapes[it]) },
    )

    // 位置：一張縮小的畫布可以直接拖（放開吸到最近的角），下面再給四角快捷與大小滑桿
    LiveSectionTitle(stringResource(R.string.live_camera_position))
    val rect = LivePanelViewModel.cameraRect(settings, orientation)
    PlacementPad(
        rect = rect,
        orientation = orientation,
        circle = camera.shape == CameraShape.CIRCLE,
        description = stringResource(R.string.live_camera_pad_cd),
        onCommit = { viewModel.setCameraRect(orientation, it) },
    )
    LiveBodyText(stringResource(R.string.live_camera_drag_hint))
    CornerPicker(selected = CameraPlacement.cornerOf(rect), onSelect = { viewModel.snapCamera(orientation, it) })
    LiveSectionTitle(stringResource(R.string.live_camera_size))
    val range = CameraPlacement.widthRange(orientation)
    var width by remember(rect) { mutableFloatStateOf(rect.width.coerceIn(range.start, range.endInclusive)) }
    Slider(
        value = width,
        onValueChange = { width = it },
        onValueChangeFinished = { viewModel.resizeCamera(orientation, width) },
        valueRange = range,
        modifier = Modifier.fillMaxWidth(),
    )
}

/**
 * 聊天疊加與 alert（docs/28 §5.1，LIVE_OVERLAYS）。位置沿用鏡頭小窗那一套：小畫布直接拖、四角吸附、大小滑桿，
 * 改的是 `chatOverlay.rect*`。
 */
@Composable
private fun ChatOverlaySection(
    viewModel: LivePanelViewModel,
    settings: LiveSettings,
    orientation: LiveOrientation,
    unlocked: Boolean,
    platformIds: List<String>,
    onOpenPaywall: (String) -> Unit,
) {
    val overlay = settings.chatOverlay
    val locked = { viewModel.paywall(ProFeature.LIVE_OVERLAYS, onOpenPaywall) }
    LiveSectionTitle(stringResource(R.string.live_chat_overlay_section))
    LiveToggleRow(
        title = stringResource(R.string.live_chat_overlay_toggle),
        checked = overlay.enabled && unlocked,
        onCheckedChange = viewModel::setChatOverlay,
        locked = !unlocked,
        onLocked = locked,
    )
    if (unlocked && overlay.enabled) {
        if (PlanRules.overlayTwitchOnly(platformIds)) {
            NoteBlock(stringResource(R.string.live_chat_overlay_twitch_only))
        }
        GainLikeSlider(
            label = stringResource(R.string.live_chat_overlay_opacity),
            value = overlay.opacity,
            range = LivePanelViewModel.CHAT_OPACITY_MIN..1f,
            onCommit = viewModel::setChatOpacity,
        )
        LiveSectionTitle(stringResource(R.string.live_camera_position))
        val rect = LivePanelViewModel.chatRect(settings, orientation)
        PlacementPad(
            rect = rect,
            orientation = orientation,
            circle = false,
            description = stringResource(R.string.live_chat_overlay_pad_cd),
            onCommit = { viewModel.setChatRect(orientation, it) },
        )
        CornerPicker(selected = CameraPlacement.cornerOf(rect), onSelect = { viewModel.snapChat(orientation, it) })
        LiveSectionTitle(stringResource(R.string.live_camera_size))
        val range = CameraPlacement.chatWidthRange(orientation)
        var width by remember(rect) { mutableFloatStateOf(rect.width.coerceIn(range.start, range.endInclusive)) }
        Slider(
            value = width,
            onValueChange = { width = it },
            onValueChangeFinished = { viewModel.resizeChat(orientation, width) },
            valueRange = range,
            modifier = Modifier.fillMaxWidth(),
        )
    }
    LiveToggleRow(
        title = stringResource(R.string.live_alerts_toggle),
        subtitle = stringResource(R.string.live_alerts_subtitle),
        checked = settings.alertsEnabled && unlocked,
        onCheckedChange = viewModel::setAlerts,
        locked = !unlocked,
        onLocked = locked,
    )
}

/** 0 到 1 的比例滑桿（聊天疊加的不透明度）。拖動中只動本地值，放開才寫設定。 */
@Composable
private fun GainLikeSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, onCommit: (Float) -> Unit) {
    var local by remember(value) { mutableFloatStateOf(value.coerceIn(range.start, range.endInclusive)) }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = label,
                style = RemotePadTheme.type.body.localized(),
                color = RemotePadTheme.colors.text,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = stringResource(R.string.live_percent, (local * 100f).roundToInt()),
                style = RemotePadTheme.type.numberUnit.localized(),
                color = RemotePadTheme.colors.primaryBright,
                textAlign = TextAlign.End,
                modifier = Modifier.widthIn(min = 48.dp),
            )
        }
        Slider(
            value = local,
            onValueChange = { local = it },
            onValueChangeFinished = { onCommit(local) },
            valueRange = range,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp),
        )
    }
}

/**
 * 鏡頭位置的小畫布：外框是觀眾看到的畫面比例，裡面那一塊是鏡頭。
 * 拖動時只改本地狀態，放開才吸附並寫回設定：每一幀都寫設定會讓引擎每一幀重組場景、DataStore 每一幀落盤。
 */
@Composable
private fun PlacementPad(
    rect: NormRect,
    orientation: LiveOrientation,
    circle: Boolean,
    description: String,
    onCommit: (NormRect) -> Unit,
) {
    val colors = RemotePadTheme.colors
    val shapes = RemotePadTheme.shapes
    var local by remember(rect) { mutableStateOf(rect) }
    val latestCommit by rememberUpdatedState(onCommit)
    val aspect = CameraPlacement.canvasAspect(orientation)
    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Canvas(
            modifier = Modifier
                .widthIn(max = if (orientation == LiveOrientation.PORTRAIT) 120.dp else 320.dp)
                .heightIn(max = 220.dp)
                .fillMaxWidth()
                .aspectRatio(aspect)
                .background(colors.immersiveBackground, shapes.small)
                .border(shapes.hairline, colors.outline, shapes.small)
                .semantics { contentDescription = description }
                .pointerInput(orientation) {
                    detectDragGestures(
                        onDragEnd = {
                            local = CameraPlacement.snapToNearest(local, orientation)
                            latestCommit(local)
                        },
                        onDragCancel = { local = CameraPlacement.snapToNearest(local, orientation) },
                    ) { change, drag ->
                        change.consume()
                        local = CameraPlacement.move(local, drag.x / size.width, drag.y / size.height)
                    }
                },
        ) {
            val stroke = shapes.iconStroke.toPx()
            val topLeft = Offset(local.left * size.width, local.top * size.height)
            val box = Size(local.width * size.width, local.height * size.height)
            if (circle) {
                drawOval(colors.primaryContainer, topLeft, box)
                drawOval(colors.primaryBright, topLeft, box, style = Stroke(stroke))
            } else {
                drawRoundRect(colors.primaryContainer, topLeft, box, CornerRadius(stroke * 2))
                drawRoundRect(colors.primaryBright, topLeft, box, CornerRadius(stroke * 2), style = Stroke(stroke))
            }
        }
    }
}

@Composable
private fun CornerPicker(selected: Corner, onSelect: (Corner) -> Unit) {
    val corners = listOf(Corner.TOP_LEFT, Corner.TOP_RIGHT, Corner.BOTTOM_LEFT, Corner.BOTTOM_RIGHT)
    RpSegmented(
        segments = listOf(
            RpSegment(stringResource(R.string.live_corner_top_left)),
            RpSegment(stringResource(R.string.live_corner_top_right)),
            RpSegment(stringResource(R.string.live_corner_bottom_left)),
            RpSegment(stringResource(R.string.live_corner_bottom_right)),
        ),
        selectedIndex = corners.indexOf(selected),
        onSelect = { onSelect(corners[it]) },
    )
}

/** 打字時不每個字都寫設定：停手 0.6 秒才寫，場景卡片才不會每打一個字就重畫一次。 */
@Composable
private fun SceneTextField(label: String, value: String?, onCommit: (String) -> Unit) {
    var text by rememberSaveable(label) { mutableStateOf(value.orEmpty()) }
    val latest by rememberUpdatedState(onCommit)
    LaunchedEffect(text) {
        if (text == value.orEmpty()) return@LaunchedEffect
        delay(TEXT_COMMIT_DELAY_MS)
        latest(text)
    }
    RpTextField(value = text, onValueChange = { text = it }, label = label)
}

@Composable
private fun layoutName(id: String): String {
    val context = LocalContext.current
    // 版面代號由場景代理定（full、pip、side、stack、center、fullcrop）；新代號沒有字串時顯示代號本身
    return context.stringByName("live_layout_$id") ?: id
}

private fun SceneKind.labelRes(): Int = when (this) {
    SceneKind.LIVE -> R.string.live_scene_live
    SceneKind.STARTING -> R.string.live_scene_starting
    SceneKind.BRB -> R.string.live_scene_brb
    SceneKind.ENDED -> R.string.live_scene_ended
}

// ---- 聲音 ----

@Composable
private fun AudioTab(viewModel: LivePanelViewModel, state: LiveState, stats: LiveStats, settings: LiveSettings) {
    val context = LocalContext.current
    val mic = rememberPermissionGate(Manifest.permission.RECORD_AUDIO)
    val audio = settings.audio

    GainSlider(stringResource(R.string.live_audio_game), audio.gameGain, viewModel::setGameGain)
    LiveToggleRow(
        title = stringResource(R.string.live_audio_mic_to_live),
        subtitle = stringResource(R.string.live_audio_mic_to_live_subtitle),
        checked = audio.micToLive,
        onCheckedChange = { on ->
            if (on) {
                mic.request {
                    viewModel.onMicPermissionGranted()
                    viewModel.setMicToLive(true)
                }
            } else {
                viewModel.setMicToLive(false)
            }
        },
    )
    if (mic.denied) {
        PermissionNote(stringResource(R.string.live_audio_mic_denied)) { context.openAppSettings() }
    }
    if (audio.micToLive) {
        GainSlider(stringResource(R.string.live_audio_mic), audio.micGain, viewModel::setMicGain)
        LiveToggleRow(stringResource(R.string.live_audio_noise), audio.noiseSuppression, viewModel::setNoiseSuppression)
    }
    if (settings.captureMode && audio.micToLive) {
        NoteBlock(stringResource(R.string.live_audio_capture_tip))
    }
    if (state is LiveState.Active) {
        LiveSectionTitle(stringResource(R.string.live_audio_levels))
        LevelMeter(stringResource(R.string.live_audio_level_game), stats.gameLevel)
        if (audio.micToLive) LevelMeter(stringResource(R.string.live_audio_level_mic), stats.micLevel)
    }
}

/** 增益滑桿（0 到 200%）。拖動中只動本地值，放開才寫設定。 */
@Composable
private fun GainSlider(label: String, gain: Float, onCommit: (Float) -> Unit) {
    var value by remember(gain) { mutableFloatStateOf(gain) }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = label,
                style = RemotePadTheme.type.body.localized(),
                color = RemotePadTheme.colors.text,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = stringResource(R.string.live_percent, LiveFormat.gainPercent(value)),
                style = RemotePadTheme.type.numberUnit.localized(),
                color = RemotePadTheme.colors.primaryBright,
                textAlign = TextAlign.End,
                modifier = Modifier.widthIn(min = 48.dp),
            )
        }
        Slider(
            value = value,
            onValueChange = { value = it },
            onValueChangeFinished = { onCommit(value) },
            valueRange = 0f..2f,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp),
        )
    }
}

private val ICON = 22.dp
private const val TEXT_COMMIT_DELAY_MS = 600L
