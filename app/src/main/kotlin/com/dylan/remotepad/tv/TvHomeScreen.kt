package com.dylan.remotepad.tv

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dylan.remotepad.R
import com.dylan.remotepad.core.ui.components.ProTag
import com.dylan.remotepad.core.ui.components.RpStatus
import com.dylan.remotepad.core.ui.components.StatusChip
import com.dylan.remotepad.core.ui.components.WarningBanner
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.displayCase
import com.dylan.remotepad.core.ui.theme.localized
import com.dylan.remotepad.feature.tv.input.rememberHasGamepad
import com.dylan.remotepad.feature.tv.ui.TvButton
import com.dylan.remotepad.feature.tv.ui.TvFocusSurface
import com.dylan.remotepad.feature.tv.ui.TvPage
import kotlinx.coroutines.delay

/**
 * Android TV 首頁（01 §4.7、05 §9「同首頁結構，橫向排列」、docs/11 批次 7）。
 *
 * 主機卡片橫向排一列，最後一張是「新增主機」；標題列右側是 Pro 狀態與設定。
 * 按卡片不先擋 Pro：串流頁與引擎層各自有硬約束（docs/11 批次 9），首頁再擋一次只會多一份要同步的判斷，
 * 卡片上的 PRO 標示已經先講清楚。沒接手柄時不進串流，就地提示——TV 首版不畫虛擬手柄，
 * 進去了也沒辦法操作。
 *
 * 返回鍵不攔：首頁是導航圖的根，交給系統離開 app。
 */
@Composable
fun TvHomeScreen(
    onOpenHost: (hostId: String) -> Unit,
    onAddHost: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenPaywall: (source: String) -> Unit,
    viewModel: TvHomeViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val hasGamepad = rememberHasGamepad()

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> viewModel.setDiscoveryActive(true)
                Lifecycle.Event.ON_PAUSE -> viewModel.setDiscoveryActive(false)
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            viewModel.setDiscoveryActive(false)
        }
    }

    // 每按一次沒接手柄的卡片就重新計時，連按時提示不會在第二下之後馬上消失
    var gamepadHintTick by remember { mutableIntStateOf(0) }
    var showGamepadHint by remember { mutableStateOf(false) }
    LaunchedEffect(gamepadHintTick) {
        if (gamepadHintTick == 0) return@LaunchedEffect
        showGamepadHint = true
        delay(GAMEPAD_HINT_MS)
        showGamepadHint = false
    }
    LaunchedEffect(hasGamepad) {
        if (hasGamepad) showGamepadHint = false
    }

    // 初始焦點：第一張主機卡，或空狀態的新增按鈕。遙控器沒有「點哪裡」，沒給焦點的話
    // 使用者第一下方向鍵落在哪裡要看版面猜，常常先跳到右上角的設定
    val firstFocus = remember { FocusRequester() }
    val isEmpty = state.hosts.isEmpty()
    LaunchedEffect(state.loaded, isEmpty) {
        if (!state.loaded) return@LaunchedEffect
        withFrameNanos { }
        runCatching { firstFocus.requestFocus() }
    }

    TvPage(
        title = stringResource(R.string.app_name),
        subtitle = stringResource(R.string.tv_home_subtitle),
        actions = {
            // 付費下載版標題列不放任何 Pro 露出（17 D3）：升級鍵沒有東西可買，
            // 「已解鎖 Pro」在人人都付過錢的版本上只是雜訊。17 D10：免費版也只在真的有功能在賣時才渲染
            if (state.proOffered) {
                if (state.isPro) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ProTag()
                        Text(
                            text = stringResource(R.string.settings_row_pro_unlocked),
                            style = RemotePadTheme.type.body.localized(),
                            color = RemotePadTheme.colors.textSecondary,
                        )
                    }
                } else {
                    TvButton(
                        text = stringResource(R.string.settings_row_pro),
                        onClick = { viewModel.openUpgrade(onOpenPaywall) },
                    )
                }
            }
            TvButton(
                text = stringResource(R.string.settings_title),
                onClick = onOpenSettings,
            )
        },
    ) {
        if (!state.loaded) return@TvPage

        if (isEmpty) {
            TvHomeEmpty(
                onAddHost = onAddHost,
                modifier = Modifier.weight(1f),
                actionModifier = Modifier.focusRequester(firstFocus),
            )
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(CARD_GAP),
            ) {
                state.hosts.forEachIndexed { index, host ->
                    TvHostCard(
                        host = host,
                        showProTag = state.tvLocked,
                        onClick = {
                            if (hasGamepad) onOpenHost(host.hostId) else gamepadHintTick++
                        },
                        modifier = if (index == 0) Modifier.focusRequester(firstFocus) else Modifier,
                    )
                }
                TvAddHostCard(onClick = onAddHost)
            }

            Spacer(modifier = Modifier.height(RemotePadDimens.sectionGap))
            if (showGamepadHint) {
                WarningBanner(
                    text = stringResource(R.string.tv_home_need_gamepad),
                    modifier = Modifier.widthIn(max = HINT_MAX_WIDTH),
                )
            }
            Spacer(modifier = Modifier.weight(1f))
        }

        Text(
            text = stringResource(R.string.home_footer_unofficial),
            style = RemotePadTheme.type.bodySmall.localized(),
            color = RemotePadTheme.colors.textMuted,
        )
    }
}

@Composable
private fun TvHostCard(
    host: TvHostItem,
    showProTag: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = RemotePadTheme.colors
    TvFocusSurface(
        onClick = onClick,
        modifier = modifier.size(CARD_WIDTH, CARD_HEIGHT),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(RemotePadDimens.cardPadding),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = displayCase(host.name),
                    style = RemotePadTheme.type.title.localized(),
                    color = colors.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (showProTag) ProTag()
            }
            Text(
                text = stringResource(
                    if (host.isPs5) R.string.console_generation_5 else R.string.console_generation_4,
                ),
                style = RemotePadTheme.type.label.localized(),
                color = colors.textMuted,
            )
            Spacer(modifier = Modifier.weight(1f))
            StatusChip(text = statusText(host.status), status = rpStatus(host.status))
            host.runningAppName?.let { app ->
                Text(
                    text = stringResource(R.string.tv_host_playing, app),
                    style = RemotePadTheme.type.bodySmall.localized(),
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun TvAddHostCard(onClick: () -> Unit) {
    val colors = RemotePadTheme.colors
    TvFocusSurface(
        onClick = onClick,
        modifier = Modifier.size(CARD_WIDTH, CARD_HEIGHT),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(RemotePadDimens.cardPadding),
            verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = displayCase(stringResource(R.string.tv_home_add_host)),
                style = RemotePadTheme.type.title.localized(),
                color = colors.primaryBright,
                textAlign = TextAlign.Center,
            )
            Text(
                text = stringResource(R.string.tv_home_add_host_subtitle),
                style = RemotePadTheme.type.bodySmall.localized(),
                color = colors.textMuted,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/** 沒有主機時整頁是空狀態加一顆主按鈕（05 §7 空狀態）。 */
@Composable
private fun TvHomeEmpty(
    onAddHost: () -> Unit,
    modifier: Modifier = Modifier,
    actionModifier: Modifier = Modifier,
) {
    val colors = RemotePadTheme.colors
    Box(modifier = modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Column(
            modifier = Modifier.widthIn(max = HINT_MAX_WIDTH),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.home_empty_title),
                style = RemotePadTheme.type.title.localized(),
                color = colors.text,
                textAlign = TextAlign.Center,
            )
            Text(
                text = stringResource(R.string.tv_home_empty_description),
                style = RemotePadTheme.type.body.localized(),
                color = colors.textSecondary,
                textAlign = TextAlign.Center,
            )
            Spacer(modifier = Modifier.height(8.dp))
            TvButton(
                text = stringResource(R.string.tv_home_add_host),
                onClick = onAddHost,
                primary = true,
                modifier = actionModifier,
            )
        }
    }
}

@Composable
private fun statusText(status: TvHostStatus): String = stringResource(
    when (status) {
        TvHostStatus.READY -> R.string.host_state_ready
        TvHostStatus.STANDBY -> R.string.tv_host_status_standby
        TvHostStatus.OFFLINE -> R.string.tv_host_status_offline
        TvHostStatus.SEARCHING -> R.string.tv_host_status_searching
    },
)

private fun rpStatus(status: TvHostStatus): RpStatus = when (status) {
    TvHostStatus.READY -> RpStatus.READY
    // 離線不用 FAILED 的紅色：主機關機是日常狀態，不是錯誤
    TvHostStatus.STANDBY, TvHostStatus.OFFLINE, TvHostStatus.SEARCHING -> RpStatus.IDLE
}

private val CARD_WIDTH = 280.dp
private val CARD_HEIGHT = 172.dp
private val CARD_GAP = 20.dp
private val HINT_MAX_WIDTH = 640.dp
private const val GAMEPAD_HINT_MS = 6_000L
