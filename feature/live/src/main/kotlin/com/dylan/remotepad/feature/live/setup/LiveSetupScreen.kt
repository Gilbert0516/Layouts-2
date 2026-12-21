package com.dylan.remotepad.feature.live.setup

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.dylan.remotepad.core.live.api.LivePlan
import com.dylan.remotepad.core.ui.components.TextActionButton
import com.dylan.remotepad.core.ui.components.TopBar
import com.dylan.remotepad.core.ui.insets.standardPageInsetsWithIme
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.gridTexture
import com.dylan.remotepad.core.ui.theme.skyGradient
import com.dylan.remotepad.feature.live.R
import com.dylan.remotepad.feature.live.home.LiveHomeViewModel
import com.dylan.remotepad.feature.live.model.SetupEntry

/**
 * 首頁進來的開播精靈全頁（docs/28 §4.1）：第 0 步問怎麼玩，最後一步按「開播」後把計劃交給首頁，
 * 首頁走跟「串流」同一條探索與喚醒，接上主機的那一刻才 arm（見 [com.dylan.remotepad.feature.live.home.LiveLaunchRequests]）。
 *
 * 版面照首頁：背景鋪滿、內容限寬置中（平板與橫放不拉成一條）；safeDrawing 與鍵盤一起避讓，
 * 填金鑰時主按鈕留在鍵盤上方。
 */
@Composable
internal fun LiveSetupScreen(
    hostId: String?,
    onBack: () -> Unit,
    onStartStream: (hostId: String) -> Unit,
    onOpenPaywall: (source: String) -> Unit,
    /** 沒有主機時精靈最後一步的「設定主機」（docs/38 B5）：由 app 的 NavHost 接到主機精靈。 */
    onSetupHost: () -> Unit,
    homeViewModel: LiveHomeViewModel = hiltViewModel(),
) {
    val colors = RemotePadTheme.colors
    val ready: (LivePlan) -> Unit = { plan ->
        if (hostId.isNullOrBlank()) {
            // 沒主機時最後一步走的是 onSetupHost，照理到不了這裡；萬一到了，設定已存好，回上一頁
            onBack()
        } else {
            homeViewModel.request(hostId, plan)
            onStartStream(hostId)
        }
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .skyGradient()
            .gridTexture(),
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = CONTENT_MAX_WIDTH)
                .fillMaxWidth()
                .fillMaxHeight()
                .align(Alignment.TopCenter)
                .standardPageInsetsWithIme()
                .padding(horizontal = RemotePadDimens.pageHorizontal),
            verticalArrangement = Arrangement.spacedBy(RemotePadDimens.labelGap),
        ) {
            TopBar(
                title = stringResource(R.string.live_feature_name),
                actions = { TextActionButton(text = stringResource(R.string.live_action_back), onClick = onBack) },
            )
            LiveSetupFlow(
                entry = SetupEntry.HOME,
                onReady = ready,
                onOpenPaywall = onOpenPaywall,
                onExit = onBack,
                hasHost = !hostId.isNullOrBlank(),
                onSetupHost = onSetupHost,
                modifier = Modifier.fillMaxWidth().weight(1f).padding(bottom = 8.dp),
            )
        }
    }
}

/** 與首頁同一個上限（首頁 CONTENT_MAX_WIDTH）。 */
internal val CONTENT_MAX_WIDTH = 560.dp
