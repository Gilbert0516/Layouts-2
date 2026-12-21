package com.dylan.remotepad.feature.live.stage

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import com.dylan.remotepad.core.ui.components.PrimaryButton
import com.dylan.remotepad.core.ui.components.RpDialog
import com.dylan.remotepad.core.ui.components.SettingRow
import com.dylan.remotepad.core.ui.components.TextActionButton
import com.dylan.remotepad.core.ui.hook.StreamOverlayHost
import com.dylan.remotepad.core.ui.hook.StreamStageHook
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.currentLocale
import com.dylan.remotepad.core.ui.theme.localized
import com.dylan.remotepad.feature.live.R
import com.dylan.remotepad.feature.live.model.LiveFormat
import com.dylan.remotepad.feature.live.model.LiveHealthRules
import com.dylan.remotepad.feature.live.model.SetupEntry
import com.dylan.remotepad.feature.live.panel.BackgroundLiveRow
import com.dylan.remotepad.feature.live.panel.BroadcastFailureBar
import com.dylan.remotepad.feature.live.panel.LiveOverlayHook
import com.dylan.remotepad.feature.live.panel.LivePanelViewModel
import com.dylan.remotepad.feature.live.panel.LiveTab
import com.dylan.remotepad.feature.live.panel.LiveTabBar
import com.dylan.remotepad.feature.live.panel.LiveTabContent
import com.dylan.remotepad.feature.live.panel.ProgressLine
import com.dylan.remotepad.feature.live.panel.QuickActionsRow
import com.dylan.remotepad.feature.live.panel.StartingBlock
import com.dylan.remotepad.feature.live.panel.shownWith
import com.dylan.remotepad.feature.live.panel.textRes
import com.dylan.remotepad.feature.live.setup.LiveSetupFlow
import com.dylan.remotepad.feature.live.ui.InlineStat
import com.dylan.remotepad.feature.live.ui.LiveBodyText
import com.dylan.remotepad.feature.live.ui.LiveDot
import com.dylan.remotepad.feature.live.ui.MoonIcon
import com.dylan.remotepad.feature.live.ui.ViewerIcon
import com.dylan.remotepad.feature.live.ui.rememberElapsedMs
import javax.inject.Inject

/**
 * 純淨模式的導播台（docs/28 §4.5）。串流頁把遊戲畫面縮成預覽，剩下的空間交給 [Console]。
 *
 * 串流頁傳進來的 [Modifier] 已經扣掉 safeDrawing，這裡不再加任何邊襯區（一段空間只由一方負責）。
 * 直向與橫向都用同一個可捲動的單欄：橫向時串流頁把它放在右側，寬度本來就像一個側欄。
 */
class LiveStageHook @Inject constructor() : StreamStageHook {

    @Composable
    override fun Console(host: StreamOverlayHost, modifier: Modifier) {
        val viewModel: LivePanelViewModel = hiltViewModel(key = LiveOverlayHook.PANEL_VM_KEY)
        LiveConsole(viewModel, host, modifier)
    }
}

@Composable
private fun LiveConsole(viewModel: LivePanelViewModel, host: StreamOverlayHost, modifier: Modifier) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val stats by viewModel.stats.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val effective by viewModel.effective.collectAsStateWithLifecycle()
    val destinations by viewModel.destinations.collectAsStateWithLifecycle()
    val last by viewModel.lastDestinations.collectAsStateWithLifecycle()
    val trialLeft by viewModel.trialStreamsLeft.collectAsStateWithLifecycle()
    val colors = RemotePadTheme.colors
    val openPaywall: (String) -> Unit = { source -> viewModel.paywallSource(source, host::openPaywall) }

    var showSetup by rememberSaveable { mutableStateOf(false) }
    var savedTab by rememberSaveable { mutableStateOf(LiveTab.STATUS) }
    val tab = savedTab.shownWith(viewModel.chatAvailable)
    var saver by rememberSaveable { mutableStateOf(false) }
    var confirmEnd by rememberSaveable { mutableStateOf(false) }
    val hasGamepad = rememberHasGamepad()

    // 開播後收起設定流程；結束後省電黑屏也收掉，總結卡才看得到
    LaunchedEffect(state) {
        if (state is LiveState.Active) showSetup = false
        if (state is LiveState.Ended || state is LiveState.Failed) {
            saver = false
            confirmEnd = false
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.background)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // 試用還有額度才講剩幾場（docs/28 §9.2）；null 與 0 都不出現試用字樣
        trialLeft?.takeIf { it > 0 }?.let { left ->
            LiveBodyText(
                androidx.compose.ui.res.pluralStringResource(R.plurals.live_panel_trial, left, left),
                muted = false,
            )
        }
        BroadcastFailureBar(viewModel)

        // 1. 直播狀態列：沒開播是一顆大的開播鍵，開播中是時長、碼率、觀看人數
        when (val s = state) {
            is LiveState.Active -> {
                ActiveStrip(s, stats)
                QuickActionsRow(viewModel, s, settings, openPaywall, onEndRequest = { confirmEnd = true })
            }
            is LiveState.Armed, LiveState.Preparing -> StartingBlock(onCancel = viewModel::cancelStart)
            LiveState.Ending -> ProgressLine(stringResource(R.string.live_panel_ending))
            else -> if (showSetup || last.isEmpty()) {
                LiveSetupFlow(
                    entry = SetupEntry.CONSOLE,
                    onReady = { plan ->
                        viewModel.start(plan)
                        showSetup = false
                    },
                    onOpenPaywall = openPaywall,
                    onExit = { showSetup = false },
                    fillHeight = false,
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                IdleStrip(
                    destinationLabel = last.joinToString(stringResource(R.string.live_list_separator)) { it.label },
                    onGoLive = { if (!viewModel.startWithLast()) showSetup = true },
                    onChange = { showSetup = true },
                )
            }
        }

        // 2. 沒接手把就教怎麼接：純淨模式沒有虛擬手把（docs/28 §4.5）
        if (!hasGamepad) GamepadGuideCard()

        // 3. 四個分頁（與直播面板同一批 composable）
        LiveTabBar(selected = tab, onSelect = { savedTab = it }, chatAvailable = viewModel.chatAvailable)
        LiveTabContent(
            tab, viewModel, state, stats, settings, effective, destinations, openPaywall,
            // 導播台整頁在捲，聊天分頁要一段固定高度給它自己的清單
            chatModifier = Modifier.fillMaxWidth().height(CONSOLE_CHAT_HEIGHT),
            showBackgroundRow = false,
        )

        // 4. 省電黑屏與離開純淨模式
        SettingRow(
            title = stringResource(R.string.live_console_saver),
            subtitle = stringResource(R.string.live_console_saver_subtitle),
            icon = { MoonIcon(color = colors.textSecondary) },
            onClick = { saver = true },
        )
        // 熄屏繼續直播放在省電黑屏旁邊：兩個都在回答「想讓螢幕暗下來」，說明裡也互相指路
        BackgroundLiveRow(viewModel)
        val captureName = stringResource(R.string.live_capture_mode_name)
        SettingRow(
            title = stringResource(R.string.live_console_exit, captureName),
            subtitle = stringResource(R.string.live_console_exit_subtitle),
            onClick = { viewModel.setCaptureMode(false) },
        )
    }

    if (saver) {
        PowerSaveCover(
            startedAtElapsedMs = (state as? LiveState.Active)?.startedAtElapsedMs,
            onWake = { saver = false },
        )
    }

    // 面板與導播台各自管自己的結束確認：純淨模式下面板通常不開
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

@Composable
private fun IdleStrip(destinationLabel: String, onGoLive: () -> Unit, onChange: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        PrimaryButton(
            text = stringResource(R.string.live_action_go_live),
            onClick = onGoLive,
            leading = { LiveDot(color = RemotePadTheme.colors.onPrimary, size = 10.dp) },
            modifier = Modifier.fillMaxWidth().heightIn(min = GO_LIVE_HEIGHT),
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            LiveBodyText(stringResource(R.string.live_console_to, destinationLabel), modifier = Modifier.weight(1f), muted = false)
            TextActionButton(text = stringResource(R.string.live_action_change), onClick = onChange)
        }
    }
}

@Composable
private fun ActiveStrip(active: LiveState.Active, stats: com.dylan.remotepad.core.live.api.LiveStats) {
    val colors = RemotePadTheme.colors
    val elapsed = rememberElapsedMs(active.startedAtElapsedMs)
    val (bitrate, mbps) = LiveFormat.bitrate(stats.bitrateKbps, currentLocale())
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            LiveDot(color = colors.error, size = 10.dp)
            Text(text = LiveFormat.duration(elapsed), style = RemotePadTheme.type.number, color = colors.text)
            if (active.outputs.isNotEmpty()) {
                InlineStat(bitrate, stringResource(if (mbps) R.string.live_unit_mbps else R.string.live_unit_kbps))
            }
            stats.viewers?.let { viewers ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    ViewerIcon(color = colors.textSecondary)
                    Text(text = viewers.toString(), style = RemotePadTheme.type.button, color = colors.text)
                }
            }
        }
        Text(
            text = stringResource(LiveHealthRules.verdict(active, stats).textRes()),
            style = RemotePadTheme.type.bodySmall.localized(),
            color = colors.textSecondary,
        )
    }
}

private val GO_LIVE_HEIGHT = 56.dp
private val CONSOLE_CHAT_HEIGHT = 440.dp
