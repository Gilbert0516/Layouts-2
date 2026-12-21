package com.dylan.remotepad.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dylan.remotepad.R
import com.dylan.remotepad.core.ui.components.BigActionButton
import com.dylan.remotepad.core.ui.components.HostCard
import com.dylan.remotepad.core.ui.components.RpStatus
import com.dylan.remotepad.core.ui.components.SectionLabel
import com.dylan.remotepad.core.ui.components.TextActionButton
import com.dylan.remotepad.core.ui.components.TopBar
import com.dylan.remotepad.core.ui.insets.standardPageInsets
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.UiTheme
import com.dylan.remotepad.core.ui.theme.gridTexture
import com.dylan.remotepad.core.ui.theme.localized
import com.dylan.remotepad.core.ui.theme.skyGradient

/**
 * 外觀 → 主題（05 §2.1）：即時渲染的預覽卡，各自用該主題包起來。
 * 主題數超過兩套後改成每行兩張，單張寬度才夠讓卡片內容維持原比例。
 */
@Composable
fun AppearanceScreen(
    onBack: () -> Unit,
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val current by viewModel.theme.collectAsStateWithLifecycle()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(RemotePadTheme.colors.background)
            .skyGradient()
            .gridTexture()
            .standardPageInsets()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = RemotePadDimens.pageHorizontal),
        verticalArrangement = Arrangement.spacedBy(RemotePadDimens.sectionGap),
    ) {
        TopBar(
            title = stringResource(R.string.appearance_title),
            actions = { TextActionButton(text = stringResource(R.string.action_back), onClick = onBack) },
        )
        SectionLabel(text = stringResource(R.string.settings_row_theme))
        UiTheme.displayOrder.chunked(THEMES_PER_ROW).forEach { row ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(RemotePadDimens.sectionGap),
            ) {
                row.forEach { theme ->
                    ThemePreviewCard(
                        theme = theme,
                        selected = theme == current,
                        onClick = { viewModel.setTheme(theme) },
                        modifier = Modifier.weight(1f),
                    )
                }
                // 最後一行不滿時補空位，卡片才不會被拉寬成滿行
                repeat(THEMES_PER_ROW - row.size) {
                    Spacer(modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

/** 每行預覽卡張數（05 §2.1）。 */
private const val THEMES_PER_ROW = 2

@Composable
private fun ThemePreviewCard(
    theme: UiTheme,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val outer = RemotePadTheme.colors
    val shapes = RemotePadTheme.shapes
    val borderColor = if (selected) outer.primary else outer.outline
    val borderWidth = if (selected) shapes.focusWidth else shapes.border

    Column(
        modifier = modifier
            .border(borderWidth, borderColor, shapes.panel)
            .clickable(onClick = onClick),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        RemotePadTheme(theme = theme) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(RemotePadTheme.colors.background, shapes.panel)
                    .skyGradient()
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                HostCard(
                    name = stringResource(R.string.theme_preview_host),
                    address = "192.168.1.20",
                    statusText = stringResource(R.string.host_state_ready),
                    status = RpStatus.READY,
                    selected = true,
                    unitLabel = "UNIT 01",
                )
                BigActionButton(
                    title = stringResource(R.string.action_controller_mode),
                    subtitle = stringResource(R.string.home_controller_subtitle),
                    onClick = onClick,
                )
            }
        }
        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
            Text(
                text = stringResource(themeNameRes(theme)),
                style = RemotePadTheme.type.titleSmall.localized(),
                color = outer.text,
            )
            Text(
                text = stringResource(
                    when (theme) {
                        UiTheme.HUD -> R.string.theme_hud_description
                        UiTheme.MECHA -> R.string.theme_mecha_description
                        UiTheme.SUNSET -> R.string.theme_sunset_description
                    },
                ),
                style = RemotePadTheme.type.bodySmall.localized(),
                color = outer.textSecondary,
            )
        }
    }
}
