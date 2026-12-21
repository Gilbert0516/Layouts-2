package com.dylan.remotepad.about

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Switch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dylan.remotepad.R
import com.dylan.remotepad.core.ui.components.SettingRow
import com.dylan.remotepad.core.ui.components.TextActionButton
import com.dylan.remotepad.core.ui.components.TopBar
import com.dylan.remotepad.core.ui.insets.standardPageInsets
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.gridTexture
import com.dylan.remotepad.core.ui.theme.skyGradient
import com.dylan.remotepad.settings.SettingsViewModel

/**
 * 隱私頁（01 §4.8、04 §5.4）：收集什麼、不收集什麼、為什麼需要登入，一頁講完。
 * 底部的統計開關與設定頁是同一個 `PrivacyPreferences`，兩邊會即時同步。
 */
@Composable
fun PrivacyScreen(
    onBack: () -> Unit,
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val analyticsEnabled by viewModel.analyticsEnabled.collectAsStateWithLifecycle()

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
            title = stringResource(R.string.privacy_title),
            actions = { TextActionButton(text = stringResource(R.string.action_back), onClick = onBack) },
        )

        AboutSectionTitle(text = stringResource(R.string.privacy_collect_title))
        AboutBodyText(text = stringResource(R.string.privacy_collect_body))

        AboutSectionTitle(text = stringResource(R.string.privacy_no_collect_title))
        AboutBodyText(text = stringResource(R.string.privacy_no_collect_body))

        AboutSectionTitle(text = stringResource(R.string.privacy_signin_title))
        AboutBodyText(text = stringResource(R.string.privacy_signin_body))

        AboutSectionTitle(text = stringResource(R.string.settings_section_privacy))
        SettingRow(
            title = stringResource(R.string.settings_row_analytics),
            subtitle = stringResource(R.string.settings_row_analytics_subtitle),
            onClick = { viewModel.setAnalyticsEnabled(!analyticsEnabled) },
            trailing = {
                Switch(checked = analyticsEnabled, onCheckedChange = viewModel::setAnalyticsEnabled)
            },
        )

        Spacer(modifier = Modifier.height(RemotePadDimens.sectionGap))
    }
}
