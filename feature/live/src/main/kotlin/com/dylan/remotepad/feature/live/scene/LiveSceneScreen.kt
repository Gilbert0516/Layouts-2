package com.dylan.remotepad.feature.live.scene

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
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
import com.dylan.remotepad.core.live.api.LiveOrientation
import com.dylan.remotepad.core.ui.components.RpSegment
import com.dylan.remotepad.core.ui.components.RpSegmented
import com.dylan.remotepad.core.ui.components.TextActionButton
import com.dylan.remotepad.core.ui.components.TopBar
import com.dylan.remotepad.core.ui.insets.standardPageInsetsWithIme
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.gridTexture
import com.dylan.remotepad.core.ui.theme.skyGradient
import com.dylan.remotepad.feature.live.R
import com.dylan.remotepad.feature.live.panel.LivePanelViewModel
import com.dylan.remotepad.feature.live.panel.SceneSettingsContent
import com.dylan.remotepad.feature.live.setup.CONTENT_MAX_WIDTH
import com.dylan.remotepad.feature.live.ui.LiveBodyText
import com.dylan.remotepad.feature.live.ui.LiveSectionTitle

/**
 * 設定頁進來的「畫面設定」全頁：版面、鏡頭、浮水印、場景卡片，不用先開播、也不用先走開播精靈。
 *
 * 內容跟直播中的「場景」分頁是同一份（[SceneSettingsContent]），多一個「方向」切換：鏡頭的位置橫向與直向
 * 各記一份，這裡讓使用者自己選要調哪一張畫布。切換只影響這一頁在調哪一份，不改下一場要用的方向
 * （那個在開播前檢查頁選，直向還要過權益）。
 *
 * 版面照「直播目的地」頁：背景鋪滿、內容限寬置中；safeDrawing 與鍵盤一起避讓（場景卡片有輸入框）。
 */
@Composable
internal fun LiveSceneScreen(
    onBack: () -> Unit,
    onOpenPaywall: (source: String) -> Unit,
    viewModel: LivePanelViewModel = hiltViewModel(),
) {
    val colors = RemotePadTheme.colors
    val effective by viewModel.effective.collectAsStateWithLifecycle()
    // 一進來先調下一場會用的那個方向
    var orientation by rememberSaveable { mutableStateOf(effective.orientation) }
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
                .verticalScroll(rememberScrollState())
                .padding(horizontal = RemotePadDimens.pageHorizontal),
            verticalArrangement = Arrangement.spacedBy(RemotePadDimens.labelGap),
        ) {
            TopBar(
                title = stringResource(R.string.live_scene_settings_label),
                actions = { TextActionButton(text = stringResource(R.string.live_action_back), onClick = onBack) },
            )
            LiveSectionTitle(stringResource(R.string.live_check_orientation_label))
            val orientations = listOf(LiveOrientation.LANDSCAPE, LiveOrientation.PORTRAIT)
            RpSegmented(
                segments = listOf(
                    RpSegment(stringResource(R.string.live_check_landscape)),
                    RpSegment(stringResource(R.string.live_check_portrait)),
                ),
                selectedIndex = orientations.indexOf(orientation),
                onSelect = { orientation = orientations[it] },
            )
            LiveBodyText(stringResource(R.string.live_scene_orientation_hint))
            SceneSettingsContent(viewModel = viewModel, onOpenPaywall = onOpenPaywall, orientation = orientation)
            Box(modifier = Modifier.padding(bottom = 8.dp))
        }
    }
}
