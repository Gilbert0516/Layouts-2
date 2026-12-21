package com.dylan.remotepad.feature.live.panel

import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.dylan.remotepad.core.live.api.LiveSettings
import com.dylan.remotepad.core.live.api.LiveState
import com.dylan.remotepad.core.live.api.LiveStats
import com.dylan.remotepad.core.live.platform.LiveDestination
import com.dylan.remotepad.core.ui.components.RpCloseIcon
import com.dylan.remotepad.core.ui.components.SecondaryButton
import com.dylan.remotepad.core.ui.insets.findActivity
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.localized
import com.dylan.remotepad.feature.live.R
import com.dylan.remotepad.feature.live.model.LiveFormat
import com.dylan.remotepad.feature.live.model.SetupEntry
import com.dylan.remotepad.feature.live.setup.LiveSetupFlow
import com.dylan.remotepad.feature.live.setup.LiveSetupViewModel
import com.dylan.remotepad.feature.live.ui.LiveBodyText
import com.dylan.remotepad.feature.live.ui.LiveIconButton
import com.dylan.remotepad.feature.live.ui.rememberElapsedMs
import com.dylan.remotepad.feature.live.ui.swallowTouches

/**
 * 串流頁右側的直播面板（docs/28 §4.4）。外觀與互動照串流頁既有的右側面板（快捷面板、攻略面板）：
 * 從右滑入、`surfaceElevated` 半透明底、只避讓右側與上下的挖孔；寬度同攻略面板
 * （`min(440dp, 畫面寬 × 0.45)`，直向窄螢幕再保底）；點面板外或返回鍵關閉。
 *
 * 內容跟著直播狀態換：沒開播是設定流程（從選平台開始，按「開播」直接 start），
 * 準備中是一句進度，直播中是快捷動作加四個分頁。
 */
@Composable
internal fun LivePanel(
    viewModel: LivePanelViewModel,
    setupViewModel: LiveSetupViewModel,
    state: LiveState,
    stats: LiveStats,
    settings: LiveSettings,
    effective: LiveSettings,
    trialStreamsLeft: Int?,
    destinations: List<LiveDestination>,
    width: Dp,
    onClose: () -> Unit,
    onOpenPaywall: (String) -> Unit,
    onEndRequest: () -> Unit,
) {
    val colors = RemotePadTheme.colors
    KeyboardResizeWhileShown()
    Row(modifier = Modifier.fillMaxSize()) {
        // 左側透明區：點一下關面板（同快捷面板）
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClose),
        )
        Column(
            modifier = Modifier
                .width(width)
                .fillMaxHeight()
                .swallowTouches()
                .background(colors.surfaceElevated.copy(alpha = PANEL_ALPHA))
                .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.End + WindowInsetsSides.Vertical))
                .windowInsetsPadding(WindowInsets.ime)
                .padding(start = 12.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PanelHeader(state = state, onClose = onClose)
            // 試用（docs/28 §9.2）：還有額度才講剩幾場；null（已擁有或不收費）與 0 都不出現試用字樣，
            // 0 的時候是 PRO 標籤在講話
            trialStreamsLeft?.takeIf { it > 0 }?.let { left ->
                LiveBodyText(pluralStringResource(R.plurals.live_panel_trial, left, left), muted = false)
            }
            when (state) {
                LiveState.Idle, is LiveState.Ended, is LiveState.Failed -> LiveSetupFlow(
                    entry = SetupEntry.PANEL,
                    onReady = viewModel::start,
                    onOpenPaywall = onOpenPaywall,
                    onExit = onClose,
                    viewModel = setupViewModel,
                    modifier = Modifier.fillMaxWidth().weight(1f),
                )
                is LiveState.Armed, LiveState.Preparing -> StartingBlock(onCancel = viewModel::cancelStart)
                LiveState.Ending -> ProgressLine(stringResource(R.string.live_panel_ending))
                is LiveState.Active -> ActiveContent(
                    viewModel = viewModel,
                    active = state,
                    stats = stats,
                    settings = settings,
                    effective = effective,
                    destinations = destinations,
                    onOpenPaywall = onOpenPaywall,
                    onEndRequest = onEndRequest,
                    modifier = Modifier.fillMaxWidth().weight(1f),
                )
            }
        }
    }
}

@Composable
private fun PanelHeader(state: LiveState, onClose: () -> Unit) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = stringResource(R.string.live_feature_name),
            style = RemotePadTheme.type.titleSmall.localized(),
            color = RemotePadTheme.colors.text,
            modifier = Modifier.weight(1f),
        )
        if (state is LiveState.Active) {
            Text(
                text = LiveFormat.duration(rememberElapsedMs(state.startedAtElapsedMs)),
                style = RemotePadTheme.type.button,
                color = RemotePadTheme.colors.primaryBright,
                modifier = Modifier.padding(end = 4.dp),
            )
        }
        LiveIconButton(contentDescription = stringResource(R.string.live_panel_close_cd), onClick = onClose) {
            RpCloseIcon(color = RemotePadTheme.colors.textSecondary)
        }
    }
}

@Composable
private fun ActiveContent(
    viewModel: LivePanelViewModel,
    active: LiveState.Active,
    stats: LiveStats,
    settings: LiveSettings,
    effective: LiveSettings,
    destinations: List<LiveDestination>,
    onOpenPaywall: (String) -> Unit,
    onEndRequest: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var savedTab by rememberSaveable { mutableStateOf(LiveTab.STATUS) }
    val tab = savedTab.shownWith(viewModel.chatAvailable)
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // 快捷動作與分頁列固定在上面，不跟著捲動：直播中最常按的就是這一排
        QuickActionsRow(viewModel, active, settings, onOpenPaywall, onEndRequest)
        LiveTabBar(selected = tab, onSelect = { savedTab = it }, chatAvailable = viewModel.chatAvailable)
        if (tab == LiveTab.CHAT) {
            // 聊天分頁自己捲（訊息清單是 LazyColumn），不能包在外面這層捲動裡：給它剩下的整段高度
            LiveTabContent(
                tab, viewModel, active, stats, settings, effective, destinations, onOpenPaywall,
                chatModifier = Modifier.fillMaxWidth().weight(1f),
            )
        } else {
            Column(
                modifier = Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                LiveTabContent(tab, viewModel, active, stats, settings, effective, destinations, onOpenPaywall)
            }
        }
    }
}

@Composable
internal fun StartingBlock(onCancel: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        ProgressLine(stringResource(R.string.live_panel_starting_title))
        LiveBodyText(stringResource(R.string.live_panel_starting_body))
        SecondaryButton(text = stringResource(R.string.live_action_cancel), onClick = onCancel)
    }
}

@Composable
internal fun ProgressLine(text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        CircularProgressIndicator(color = RemotePadTheme.colors.primary, modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
        Text(text = text, style = RemotePadTheme.type.body.localized(), color = RemotePadTheme.colors.text)
    }
}

/**
 * 面板在畫面上時改 adjustResize，離開時還原（同攻略面板踩過的坑：沒設時系統對 Compose 視窗走 pan，
 * 加上面板自己的 ime 內距會把整個串流畫面推上去）。unspecified 要還原成 pan，不然會停在 resize。
 */
@Composable
private fun KeyboardResizeWhileShown() {
    val activity = LocalContext.current.findActivity()
    DisposableEffect(activity) {
        val window = activity?.window
        val previous = window?.attributes?.softInputMode
        window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        onDispose {
            if (previous != null) {
                val mask = WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST
                val restored = if (previous and mask == WindowManager.LayoutParams.SOFT_INPUT_ADJUST_UNSPECIFIED) {
                    (previous and mask.inv()) or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
                } else {
                    previous
                }
                window.setSoftInputMode(restored)
            }
        }
    }
}

/** 同攻略面板：要讀字，比快捷面板的 0.92 再實一點。 */
private const val PANEL_ALPHA = 0.96f
