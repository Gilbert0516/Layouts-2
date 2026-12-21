package com.dylan.remotepad.tv

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dylan.remotepad.BuildConfig
import com.dylan.remotepad.R
import com.dylan.remotepad.core.data.prefs.StreamCodec
import com.dylan.remotepad.core.data.prefs.StreamFps
import com.dylan.remotepad.core.data.prefs.StreamResolution
import com.dylan.remotepad.core.data.prefs.VideoScaling
import com.dylan.remotepad.core.ui.components.ProTag
import com.dylan.remotepad.core.ui.components.SectionLabel
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.core.ui.theme.UiTheme
import com.dylan.remotepad.feature.tv.ui.TvPage
import com.dylan.remotepad.feature.tv.ui.TvRow
import com.dylan.remotepad.settings.QualityRules
import com.dylan.remotepad.settings.QualityViewModel
import com.dylan.remotepad.settings.SettingsViewModel
import com.dylan.remotepad.settings.codecLabel
import com.dylan.remotepad.settings.codecUnavailableText
import com.dylan.remotepad.settings.resolutionLabel
import com.dylan.remotepad.settings.scalingLabel
import com.dylan.remotepad.settings.scalingSubtitle

/**
 * Android TV 設定頁（docs/11 批次 7）：Pro、畫質、主題、關於，一頁直向捲動，全部 D-Pad 可達。
 *
 * 畫質沿用 [QualityViewModel] 的選項與 Pro gate（來源仍是 quality，和手機同一個付費點），
 * 只收解析度、幀率、編碼、畫面比例四組：解碼器清單、手調位元率與 FSR 銳化都要靠滑桿或長清單，
 * 遙控器上難操作，TV 首版先不放，偏好維持預設。
 *
 * 返回鍵不攔，交給 NavHost 退回首頁。
 */
@Composable
fun TvSettingsScreen(
    onOpenPaywall: (source: String) -> Unit,
    onOpenPrivacy: () -> Unit,
    onOpenLicenses: () -> Unit,
    settingsViewModel: SettingsViewModel = hiltViewModel(),
    qualityViewModel: QualityViewModel = hiltViewModel(),
) {
    // 購買狀態只用來在 Pro 區分「已解鎖／升級」；畫質列的 PRO 標籤問 qualityLocked（17 D10）
    val isPro by settingsViewModel.isPro.collectAsStateWithLifecycle()
    // TV 上不顯示 Pro 列（docs/28 §9）：現在賣的 Pro 全是直播的功能，而 TV 上沒有直播；
    // 跟 TvHomeViewModel 一樣一律當作沒在賣，直播收費的總開關打開後這裡也不會露出購買入口。
    val proOffered = false
    val qualityLocked by qualityViewModel.qualityLocked.collectAsStateWithLifecycle()
    val theme by settingsViewModel.theme.collectAsStateWithLifecycle()
    val quality by qualityViewModel.settings.collectAsStateWithLifecycle()
    val debugLocalLanBypass by settingsViewModel.debugLocalLanBypass.collectAsStateWithLifecycle()

    // 從付費牆回來時重讀：買完或還原完，這頁的 PRO 標示要立刻消失
    LaunchedEffect(Unit) { settingsViewModel.refreshProState() }

    val firstFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        runCatching { firstFocus.requestFocus() }
    }

    TvPage(title = stringResource(R.string.settings_title)) {
        Column(
            modifier = Modifier
                .weight(1f)
                .widthIn(max = CONTENT_MAX_WIDTH)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                // 焦點描邊畫在列的邊上，左右留一點空間，捲到頭時描邊才不會被裁掉
                .padding(horizontal = 4.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(ROW_GAP),
        ) {
            // ---- Pro ----
            // 付費下載版整區不渲染（17 D3）：沒有內購，Pro 列與還原購買列都沒有意義。
            // 17 D10：免費版也只在真的有功能在賣時才渲染，現在既有功能全部免費，整區不出現。
            // 不渲染時初始焦點改落在畫質第一列（見下方解析度列），不然 D-Pad 第一下沒有起點
            if (proOffered) {
                SectionLabel(text = stringResource(R.string.settings_section_pro))
                if (isPro) {
                    TvRow(
                        title = stringResource(R.string.settings_row_pro_unlocked),
                        subtitle = stringResource(R.string.settings_row_pro_unlocked_subtitle),
                        // 沒有動作，但仍要可聚焦：否則初始焦點與往下捲的起點都落不下來
                        onClick = {},
                        trailing = { ProTag() },
                        modifier = Modifier.focusRequester(firstFocus),
                    )
                } else {
                    TvRow(
                        title = stringResource(R.string.settings_row_pro),
                        subtitle = stringResource(R.string.settings_row_pro_subtitle),
                        onClick = { settingsViewModel.openPaywall(onOpenPaywall) },
                        trailing = { ProTag() },
                        modifier = Modifier.focusRequester(firstFocus),
                    )
                    // 還原不直接在這裡呼叫 billing：付費牆已經有還原、結果提示與成功後的返回，
                    // 另做一份會多一套要維護的提示與錯誤處理
                    TvRow(
                        title = stringResource(R.string.pro_restore),
                        subtitle = stringResource(R.string.tv_settings_restore_subtitle),
                        onClick = { settingsViewModel.openPaywall(onOpenPaywall) },
                    )
                }
            }

            // ---- 畫質 ----
            // PRO 標籤與 gate 讀同一份免費層上限（實機回饋 三-1），與手機畫質頁一致
            val freeTierCap = qualityViewModel.freeTierCap
            SectionGap()
            SectionLabel(text = stringResource(R.string.quality_section_resolution))
            StreamResolution.entries.forEachIndexed { index, value ->
                QualityRow(
                    title = stringResource(resolutionLabel(value)),
                    selected = quality.resolution == value,
                    proOnly = QualityRules.isProOnly(value, freeTierCap) && qualityLocked,
                    onClick = { qualityViewModel.selectResolution(value, onOpenPaywall) },
                    // 沒有 Pro 區（付費版，或 17 D10 起沒東西在賣）時這一列就是頁面第一列，初始焦點落在這裡
                    modifier = if (!proOffered && index == 0) {
                        Modifier.focusRequester(firstFocus)
                    } else {
                        Modifier
                    },
                )
            }

            SectionGap()
            SectionLabel(text = stringResource(R.string.quality_section_fps))
            StreamFps.entries.forEach { value ->
                QualityRow(
                    title = stringResource(R.string.quality_fps_format, value.value),
                    selected = quality.fps == value,
                    proOnly = QualityRules.isProOnly(value, freeTierCap) && qualityLocked,
                    onClick = { qualityViewModel.selectFps(value, onOpenPaywall) },
                )
            }

            SectionGap()
            SectionLabel(text = stringResource(R.string.quality_section_codec))
            StreamCodec.entries.forEach { value ->
                val unavailable = QualityRules.unavailableReason(
                    value,
                    qualityViewModel.capability,
                    qualityViewModel.hevcEnabled,
                )
                val available = unavailable == null
                QualityRow(
                    title = stringResource(codecLabel(value)),
                    subtitle = unavailable?.let { stringResource(codecUnavailableText(it)) },
                    selected = available && quality.codec == value,
                    proOnly = available && value != StreamCodec.H264 && qualityLocked,
                    enabled = available,
                    onClick = { qualityViewModel.selectCodec(value, onOpenPaywall) },
                )
            }

            SectionGap()
            SectionLabel(text = stringResource(R.string.quality_section_scaling))
            VideoScaling.entries.forEach { value ->
                QualityRow(
                    title = stringResource(scalingLabel(value)),
                    subtitle = stringResource(scalingSubtitle(value)),
                    selected = quality.scaling == value,
                    onClick = { qualityViewModel.selectScaling(value) },
                )
            }

            // ---- 主題 ----
            SectionGap()
            SectionLabel(text = stringResource(R.string.settings_row_theme))
            UiTheme.displayOrder.forEach { entry ->
                TvRow(
                    title = stringResource(themeName(entry)),
                    subtitle = stringResource(themeDescription(entry)),
                    selected = entry == theme,
                    onClick = { settingsViewModel.setTheme(entry) },
                )
            }

            // ---- 關於 ----
            SectionGap()
            SectionLabel(text = stringResource(R.string.settings_section_about))
            TvRow(
                title = stringResource(R.string.settings_row_privacy),
                onClick = onOpenPrivacy,
            )
            TvRow(
                title = stringResource(R.string.settings_row_licenses),
                onClick = onOpenLicenses,
            )
            TvRow(
                title = stringResource(R.string.settings_row_version),
                value = BuildConfig.VERSION_NAME,
                // 可聚焦但沒有動作：最後一列若不能聚焦，D-Pad 捲不到頁尾，版本號永遠看不到
                onClick = {},
            )

            // ---- Debug（只在 debug 包顯示）----
            // 本地區網直連（跳過 VPN）：跟手機設定頁同一個偏好與同一個原生基底路由
            if (BuildConfig.DEBUG) {
                SectionGap()
                SectionLabel(text = stringResource(R.string.settings_section_debug))
                TvRow(
                    title = stringResource(R.string.settings_debug_lan_bypass),
                    subtitle = stringResource(R.string.settings_debug_lan_bypass_subtitle),
                    selected = debugLocalLanBypass,
                    onClick = {
                        settingsViewModel.setDebugLocalLanBypass(!debugLocalLanBypass)
                    },
                )
            }
        }
    }
}

/** 畫質選項列：Pro 檔位右側掛 PRO，選中時掛勾；兩者不同時出現，規則同手機畫質頁。 */
@Composable
private fun QualityRow(
    title: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    proOnly: Boolean = false,
    enabled: Boolean = true,
) {
    TvRow(
        title = title,
        modifier = modifier,
        subtitle = subtitle,
        selected = selected && !proOnly,
        enabled = enabled,
        onClick = onClick,
        trailing = if (proOnly) {
            { ProTag() }
        } else {
            null
        },
    )
}

@Composable
private fun SectionGap() {
    Spacer(modifier = Modifier.height(RemotePadDimens.sectionGap))
}

private fun themeName(theme: UiTheme): Int = when (theme) {
    UiTheme.HUD -> R.string.theme_hud_name
    UiTheme.MECHA -> R.string.theme_mecha_name
    UiTheme.SUNSET -> R.string.theme_sunset_name
}

private fun themeDescription(theme: UiTheme): Int = when (theme) {
    UiTheme.HUD -> R.string.theme_hud_description
    UiTheme.MECHA -> R.string.theme_mecha_description
    UiTheme.SUNSET -> R.string.theme_sunset_description
}

private val CONTENT_MAX_WIDTH = 760.dp
private val ROW_GAP = 8.dp
