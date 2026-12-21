package com.dylan.remotepad.feature.stream.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.size
import androidx.compose.ui.graphics.drawscope.Stroke
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.dylan.remotepad.core.copilot.gate.CopilotAvailability
import com.dylan.remotepad.core.data.prefs.InputPreferences
import com.dylan.remotepad.core.data.prefs.PadVisibility
import com.dylan.remotepad.core.data.prefs.PerformanceOverlayStyle
import com.dylan.remotepad.core.data.prefs.StreamLayoutMode
import com.dylan.remotepad.core.data.prefs.StreamFps
import com.dylan.remotepad.core.data.prefs.StreamPadPreset
import com.dylan.remotepad.core.data.prefs.StreamResolution
import com.dylan.remotepad.core.input.dualsense.DualSenseUsbState
import com.dylan.remotepad.core.data.prefs.VideoScaling
import com.dylan.remotepad.core.ui.components.PrimaryButton
import com.dylan.remotepad.core.ui.components.RpSegment
import com.dylan.remotepad.core.ui.components.RpSegmented
import com.dylan.remotepad.core.ui.components.SecondaryButton
import com.dylan.remotepad.core.ui.components.SectionLabel
import com.dylan.remotepad.core.ui.components.SettingRow
import com.dylan.remotepad.core.ui.components.TextActionButton
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.localized
import com.dylan.remotepad.feature.stream.R
import com.dylan.remotepad.core.ui.R as CoreUiR
import com.dylan.remotepad.feature.stream.session.MAX_PAD_ALPHA
import com.dylan.remotepad.feature.stream.session.MIN_PAD_ALPHA
import com.dylan.remotepad.feature.stream.session.StreamUiState
import java.text.NumberFormat

/**
 * 串流快捷面板（01 §5.3、05 §9「快捷面板同側邊抽屜」）：長按畫面呼出，靠右側邊。
 *
 * Pro 檔位與效能疊層在本批只做停用佔位，**不呼叫付費牆**（付費牆 M1 第 5 週由主 agent 接）。
 */
@Composable
internal fun QuickPanel(
    state: StreamUiState,
    onClose: () -> Unit,
    onScaling: (VideoScaling) -> Unit,
    onPadVisibility: (PadVisibility) -> Unit,
    onPadAlpha: (Float) -> Unit,
    /** 畫面遮罩濃度（四-6）。 */
    onPadScrim: (Float) -> Unit,
    /** 版面三選一：自動／疊加／分割（01 §4.7）。 */
    onLayoutMode: (StreamLayoutMode) -> Unit,
    /** 手柄佈局檔位快切：精簡／標準（15 §2.5）。 */
    onPadPreset: (StreamPadPreset) -> Unit,
    /** 「自訂」底下挑了一份使用者佈局（19 B2a）。 */
    onCustomLayout: (layoutId: String) -> Unit,
    /** 面板內直接選解析度；Pro 檔位未解鎖時 ViewModel 會要求開付費牆。 */
    onResolution: (StreamResolution) -> Unit,
    /** 面板內直接選幀率，規則同上。 */
    onFps: (StreamFps) -> Unit,
    /** 本地會話：照新檔位重新連線。 */
    onApplyQuality: () -> Unit,
    onScreenshot: () -> Unit,
    /** 切換效能疊層；未解鎖時 ViewModel 會回頭要求開付費牆。 */
    onTogglePerformanceOverlay: (Boolean) -> Unit,
    /** 效能疊層樣式：精簡／詳細。 */
    onPerformanceOverlayStyle: (PerformanceOverlayStyle) -> Unit,
    /** 切換精簡串流模式；未解鎖時同樣由 ViewModel 要求開付費牆。 */
    onToggleMinimalMode: (Boolean) -> Unit,
    /** 要求 USB 權限（02 §6 的 DualSense 效果）。 */
    onRequestDualSense: () -> Unit,
    onRequestKeyFrame: () -> Unit,
    onSwitchToController: () -> Unit,
    onEnd: () -> Unit,
    modifier: Modifier = Modifier,
    /**
     * AI 副駕駛那一列（docs/23/06 §3.2）：只有 READY 與 NO_KEY 會出現；
     * 其餘狀態（Remote Config 關掉、使用者沒開）整段不畫。
     */
    copilotAvailability: CopilotAvailability = CopilotAvailability.DISABLED_REMOTE,
    /** 攻略開關（Remote Config）開著：畫「攻略面板」鍵（docs/23/08 §2.3）。 */
    copilotGuide: Boolean = false,
    /** 總開關；在這裡只會被關掉（關掉後這一列就不再出現，要回設定頁打開）。 */
    onCopilotEnabled: (Boolean) -> Unit = {},
    /** 開攻略面板（呼叫端負責收起快捷面板）。 */
    onCopilotGuide: () -> Unit = {},
    /** 口述畫面：以口述模式問一次。 */
    onCopilotDescribe: () -> Unit = {},
    /** 沒填 key 時的「去設定」。 */
    onCopilotSettings: () -> Unit = {},
    /** 直播入口（docs/28 §4.1）：有直播面板可開時才畫；TV 與沒掛面板的建置不畫。 */
    liveEntry: Boolean = false,
    /** 正在推流或錄影：那一格亮紅點、換一句說明。 */
    liveActive: Boolean = false,
    /** 開直播面板（呼叫端負責收起快捷面板）。 */
    onGoLive: () -> Unit = {},
) {
    val colors = RemotePadTheme.colors
    Row(modifier = modifier.fillMaxSize()) {
        // 左側透明區：點一下關面板
        Box(modifier = Modifier.weight(1f).fillMaxHeight().clickable(onClick = onClose))
        Column(
            modifier = Modifier
                .width(PANEL_WIDTH)
                .fillMaxHeight()
                .background(colors.surfaceElevated.copy(alpha = PANEL_ALPHA))
                // 只避讓挖孔、不避手勢區（與控制器抽屜同一個修正）：手勢區只攔邊緣滑動，
                // 算進去時上下左右各多空出 40dp 以上，內容被擠到只剩中間一小段。
                // 挖孔也只避右側與上下：面板貼著右緣，鏡頭在左邊時整條挖孔寬度會被算成
                // 面板的左內距，左側空出一大塊（實機回饋）
                .windowInsetsPadding(
                    WindowInsets.displayCutout.only(WindowInsetsSides.End + WindowInsetsSides.Vertical),
                )
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            // 表頭：主機名 + 關閉。關閉搬到這裡之後，底下那顆 CLOSE 就不需要了
            // （它與頂部的結束連線並排，被讀成兩個退出）
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = state.hostName.ifBlank { stringResource(R.string.stream_panel_title) },
                    style = RemotePadTheme.type.titleSmall.localized(),
                    color = colors.text,
                    modifier = Modifier.weight(1f),
                )
                TextActionButton(
                    text = stringResource(R.string.stream_close_panel),
                    onClick = onClose,
                )
            }

            // 固定在頂部、不跟著捲動：結束連線以前埋在整個面板的最底下，找不到（實機回報）。
            // 一顆一列：兩欄寬度在德語／俄語會把「切換到控制器」斷成四行（控制器頁同一問題）
            PrimaryButton(
                text = stringResource(R.string.stream_end_session),
                onClick = onEnd,
                modifier = Modifier.fillMaxWidth(),
            )
            SecondaryButton(
                text = stringResource(R.string.stream_switch_controller),
                onClick = onSwitchToController,
                modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp),
            )

            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
            // 1. 手柄：三態而不是開關，選「永遠顯示」就能和實體手柄同時用。
            // 排在最前面是因為回饋 四-6 的主訴求就是它（「串流頁無法控制按鍵的顯示／隱藏」），
            // 以前埋在畫質與比例之後，捲一段才看得到。
            SectionLabel(text = stringResource(R.string.stream_panel_pad))
            ScalingButton(
                text = stringResource(R.string.stream_pad_auto),
                selected = state.padVisibility == PadVisibility.AUTO,
                onClick = { onPadVisibility(PadVisibility.AUTO) },
                modifier = Modifier.fillMaxWidth(),
            )
            ScalingButton(
                text = stringResource(R.string.stream_pad_always),
                selected = state.padVisibility == PadVisibility.ALWAYS,
                onClick = { onPadVisibility(PadVisibility.ALWAYS) },
                modifier = Modifier.fillMaxWidth(),
            )
            ScalingButton(
                text = stringResource(R.string.stream_pad_hidden),
                selected = state.padVisibility == PadVisibility.HIDDEN,
                onClick = { onPadVisibility(PadVisibility.HIDDEN) },
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                text = stringResource(R.string.stream_pad_visible_subtitle),
                style = RemotePadTheme.type.bodySmall.localized(),
                color = colors.textMuted,
            )
            Text(
                text = stringResource(R.string.stream_pad_alpha),
                style = RemotePadTheme.type.label.localized(),
                color = colors.textMuted,
            )
            Slider(
                value = state.padAlpha,
                onValueChange = onPadAlpha,
                valueRange = MIN_PAD_ALPHA..MAX_PAD_ALPHA,
                enabled = state.padVisible,
                modifier = Modifier.fillMaxWidth(),
            )

            // 1b. 畫面遮罩（四-6）：透明度拉到 1.0 只是讓鍵更實，在亮色遊戲畫面上仍然分不出邊界；
            // 這條調的是墊在畫面上那層暗底的濃度。以前是手柄區塊裡一行小字、手柄藏起來就停用，
            // 實機上被讀成「遮罩不能調」——拉成獨立一段、旁邊直接標出百分比，也不再跟手柄顯示綁在一起。
            SectionLabel(text = stringResource(R.string.stream_pad_scrim))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Slider(
                    value = state.padScrim,
                    onValueChange = onPadScrim,
                    valueRange = InputPreferences.MIN_PAD_SCRIM..InputPreferences.MAX_PAD_SCRIM,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = rememberPercentFormat().format(state.padScrim.toDouble()),
                    style = RemotePadTheme.type.numberUnit.localized(),
                    color = colors.primaryBright,
                    textAlign = TextAlign.End,
                    modifier = Modifier.widthIn(min = 40.dp),
                )
            }
            Text(
                text = stringResource(R.string.stream_pad_scrim_subtitle),
                style = RemotePadTheme.type.bodySmall.localized(),
                color = colors.textMuted,
            )

            // 2. 畫質：目前生效值（已過免費層硬約束）
            SectionLabel(text = stringResource(R.string.stream_panel_quality))
            val quality = state.quality
            Text(
                text = if (quality == null) {
                    stringResource(R.string.stream_quality_unknown)
                } else {
                    stringResource(R.string.stream_quality_value, quality.height, quality.fps, quality.codec)
                },
                style = RemotePadTheme.type.number.localized(),
                color = colors.primaryBright,
                modifier = Modifier.padding(bottom = 4.dp),
            )
            // 解析度與幀率直接在面板裡選（實機回饋）：以前這裡是一列「到設定改畫質」，
            // 點下去整個離開串流頁，會話跟著結束。編碼、位元率、解碼器仍在設定頁。
            Text(
                text = stringResource(R.string.stream_quality_resolution),
                style = RemotePadTheme.type.label.localized(),
                color = colors.textMuted,
            )
            val resolutions = StreamResolution.entries
            RpSegmented(
                segments = resolutions.map { value ->
                    RpSegment(
                        label = "${value.height}p",
                        badge = if (value in state.lockedResolutions) stringResource(CoreUiR.string.rp_tag_pro) else null,
                    )
                },
                selectedIndex = resolutions.indexOf(state.qualityResolution),
                onSelect = { index -> onResolution(resolutions[index]) },
            )
            Text(
                text = stringResource(R.string.stream_quality_fps),
                style = RemotePadTheme.type.label.localized(),
                color = colors.textMuted,
            )
            val frameRates = StreamFps.entries
            RpSegmented(
                segments = frameRates.map { value ->
                    RpSegment(
                        label = stringResource(R.string.stream_quality_fps_format, value.value),
                        badge = if (value in state.lockedFps) stringResource(CoreUiR.string.rp_tag_pro) else null,
                    )
                },
                selectedIndex = frameRates.indexOf(state.qualityFps),
                onSelect = { index -> onFps(frameRates[index]) },
            )
            when {
                // 遠端會話的打洞在建立時就用掉了，就地重連必定失敗，只能講清楚下次生效
                !state.qualityApplicable -> Text(
                    text = stringResource(R.string.stream_quality_remote_note),
                    style = RemotePadTheme.type.bodySmall.localized(),
                    color = colors.textMuted,
                )

                state.qualityPending -> {
                    PrimaryButton(
                        text = stringResource(R.string.stream_quality_apply),
                        onClick = onApplyQuality,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        text = stringResource(R.string.stream_quality_apply_note),
                        style = RemotePadTheme.type.bodySmall.localized(),
                        color = colors.textMuted,
                    )
                }
            }
            // 「1080p 與 60 fps 是 Pro」只在真的有鎖住的檔位時說（17 D10：畫質現在免費，兩個集合恆空）
            val qualityGated = state.lockedResolutions.isNotEmpty() || state.lockedFps.isNotEmpty()
            Text(
                text = stringResource(
                    if (qualityGated) R.string.stream_quality_more_note else R.string.stream_quality_more_note_free,
                ),
                style = RemotePadTheme.type.bodySmall.localized(),
                color = colors.textMuted,
            )

            // 3. 比例：與設定頁用同一組說法（「完整顯示」這種），三等分放不下，改成縱向一列一顆
            SectionLabel(text = stringResource(R.string.stream_panel_scaling))
            ScalingButton(
                text = stringResource(R.string.stream_scaling_fit),
                selected = state.scaling == VideoScaling.FIT,
                onClick = { onScaling(VideoScaling.FIT) },
                modifier = Modifier.fillMaxWidth(),
            )
            ScalingButton(
                text = stringResource(R.string.stream_scaling_stretch),
                selected = state.scaling == VideoScaling.STRETCH,
                onClick = { onScaling(VideoScaling.STRETCH) },
                modifier = Modifier.fillMaxWidth(),
            )
            ScalingButton(
                text = stringResource(R.string.stream_scaling_crop),
                selected = state.scaling == VideoScaling.CROP,
                onClick = { onScaling(VideoScaling.CROP) },
                modifier = Modifier.fillMaxWidth(),
            )

            // 3b. 版面（01 §4.7、15 §2.5）
            SectionLabel(text = stringResource(R.string.stream_panel_layout))
            /*
             * 手柄佈局檔位快切：精簡是串流頁的預設（15 §2.5），但它把鍵縮到 0.7 倍，
             * 手指粗一點、或就是想要大鍵的人要有一步就換回去的路——埋進佈局編輯器等於沒有。
             * 這一組不受 splitAvailable 影響：手機沒有分割可選，但一樣要能換檔位。
             *
             * 第三檔「自訂」（19 B2a）：使用者在編輯器裡調好的佈局，以前只有手柄頁用得到。
             * 三等分在德語／俄語會把字擠成好幾行，所以和畫面比例那組一樣改成一列一顆。
             * 按「自訂」只是展開清單，挑了其中一份才真的切過去；已經在用自訂時清單直接展開。
             */
            var customExpanded by rememberSaveable { mutableStateOf(false) }
            ScalingButton(
                text = stringResource(R.string.stream_pad_preset_compact),
                selected = state.padPreset == StreamPadPreset.COMPACT,
                onClick = {
                    customExpanded = false
                    onPadPreset(StreamPadPreset.COMPACT)
                },
                modifier = Modifier.fillMaxWidth(),
            )
            ScalingButton(
                text = stringResource(R.string.stream_pad_preset_standard),
                selected = state.padPreset == StreamPadPreset.STANDARD,
                onClick = {
                    customExpanded = false
                    onPadPreset(StreamPadPreset.STANDARD)
                },
                modifier = Modifier.fillMaxWidth(),
            )
            val usingCustom = state.padPreset == StreamPadPreset.CUSTOM
            ScalingButton(
                text = stringResource(R.string.stream_pad_preset_custom),
                selected = usingCustom,
                onClick = { customExpanded = !customExpanded },
                modifier = Modifier.fillMaxWidth(),
            )
            if (customExpanded || usingCustom) {
                if (state.customLayouts.isEmpty()) {
                    // 沒有任何自訂佈局：不給一顆按了沒反應的鍵，直接講去哪裡建
                    Text(
                        text = stringResource(R.string.stream_pad_preset_custom_empty),
                        style = RemotePadTheme.type.bodySmall.localized(),
                        color = colors.textMuted,
                    )
                } else {
                    Column(
                        // 縮排一階，看得出這幾顆是「自訂」底下的選項，不是和上面三檔平行的檔位
                        modifier = Modifier.fillMaxWidth().padding(start = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        state.customLayouts.forEach { item ->
                            ScalingButton(
                                text = item.name,
                                selected = usingCustom && item.id == state.customLayoutId,
                                onClick = { onCustomLayout(item.id) },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }
            Text(
                text = stringResource(R.string.stream_pad_preset_subtitle),
                style = RemotePadTheme.type.bodySmall.localized(),
                color = colors.textMuted,
            )

            // 版面三選一（01 §4.7，免費）：只有平板與摺疊機有得選。手機一律疊加，列出來只會是一組按了沒反應的鍵
            if (state.splitAvailable) {
                ScalingButton(
                    text = stringResource(R.string.stream_layout_auto),
                    selected = state.layoutMode == StreamLayoutMode.AUTO,
                    onClick = { onLayoutMode(StreamLayoutMode.AUTO) },
                    modifier = Modifier.fillMaxWidth(),
                )
                ScalingButton(
                    text = stringResource(R.string.stream_layout_overlay),
                    selected = state.layoutMode == StreamLayoutMode.OVERLAY,
                    onClick = { onLayoutMode(StreamLayoutMode.OVERLAY) },
                    modifier = Modifier.fillMaxWidth(),
                )
                ScalingButton(
                    text = stringResource(R.string.stream_layout_split),
                    selected = state.layoutMode == StreamLayoutMode.SPLIT,
                    onClick = { onLayoutMode(StreamLayoutMode.SPLIT) },
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = stringResource(R.string.stream_layout_subtitle),
                    style = RemotePadTheme.type.bodySmall.localized(),
                    color = colors.textMuted,
                )
            }

            // 4. 截圖與畫面修復
            SectionLabel(text = stringResource(R.string.stream_panel_actions))
            // 直播（docs/28 §4.1）：已經在玩的人從這裡開播，不用退出重連。放在動作區第一格，
            // 不擠到頂部固定區：橫屏手機上固定區再多一列，可捲的部分就只剩一小段
            if (liveEntry) {
                SettingRow(dense = true,
                    title = stringResource(R.string.stream_live_entry),
                    subtitle = stringResource(
                        if (liveActive) R.string.stream_live_entry_active else R.string.stream_live_entry_subtitle,
                    ),
                    onClick = onGoLive,
                    icon = { LiveDot(active = liveActive) },
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SecondaryButton(
                    text = stringResource(R.string.stream_screenshot),
                    onClick = onScreenshot,
                    modifier = Modifier.weight(1f),
                )
                SecondaryButton(
                    text = stringResource(R.string.stream_key_frame),
                    onClick = onRequestKeyFrame,
                    modifier = Modifier.weight(1f),
                )
            }

            // 4b. AI 副駕駛（docs/23/06 §3.2、docs/23/08 §2.3）：開關、攻略面板、口述畫面；沒填 key 時只給「去設定」
            if (copilotAvailability == CopilotAvailability.READY || copilotAvailability == CopilotAvailability.NO_KEY) {
                SectionLabel(text = stringResource(R.string.copilot_panel_title))
                SettingRow(dense = true,
                    title = stringResource(R.string.copilot_panel_enabled),
                    subtitle = stringResource(R.string.copilot_panel_enabled_subtitle),
                    onClick = { onCopilotEnabled(false) },
                    trailing = {
                        Switch(
                            checked = true,
                            onCheckedChange = onCopilotEnabled,
                        )
                    },
                )
                if (copilotAvailability == CopilotAvailability.NO_KEY) {
                    SettingRow(dense = true,
                        title = stringResource(R.string.copilot_bar_error_no_key),
                        onClick = onCopilotSettings,
                        trailing = {
                            TextActionButton(
                                text = stringResource(R.string.copilot_open_settings),
                                onClick = onCopilotSettings,
                            )
                        },
                    )
                } else {
                    if (copilotGuide) {
                        SecondaryButton(
                            text = stringResource(R.string.copilot_panel_guide),
                            onClick = onCopilotGuide,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    SecondaryButton(
                        text = stringResource(R.string.copilot_panel_describe),
                        onClick = onCopilotDescribe,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            // USB DualSense（02 §6）：接上但沒授權、或被系統驅動佔住時要在這裡講
            when (state.dualSense) {
                DualSenseUsbState.PermissionRequired -> SettingRow(dense = true,
                    title = stringResource(R.string.stream_usb_pad_title),
                    subtitle = stringResource(R.string.stream_usb_pad_permission),
                    onClick = onRequestDualSense,
                    trailing = {
                        TextActionButton(
                            text = stringResource(R.string.stream_usb_pad_grant),
                            onClick = onRequestDualSense,
                        )
                    },
                )

                DualSenseUsbState.InterfaceBusy -> SettingRow(dense = true,
                    title = stringResource(R.string.stream_usb_pad_busy_title),
                    subtitle = stringResource(R.string.stream_usb_pad_busy_body),
                )

                DualSenseUsbState.Ready, DualSenseUsbState.Absent -> Unit
            }

            // 精簡串流模式（免費）：只顯示畫面，給外接手柄的使用者
            SettingRow(dense = true,
                title = stringResource(R.string.stream_minimal_mode),
                subtitle = stringResource(R.string.stream_minimal_mode_subtitle),
                onClick = { onToggleMinimalMode(!state.minimalMode) },
                trailing = {
                    Switch(
                        checked = state.minimalMode,
                        onCheckedChange = onToggleMinimalMode,
                    )
                },
            )

            // 效能疊層（Pro）：開著才去量渲染耗時並輪詢會話統計，關掉時完全不跑
            SettingRow(dense = true,
                title = stringResource(R.string.stream_perf_overlay),
                subtitle = stringResource(R.string.stream_perf_overlay_subtitle),
                onClick = { onTogglePerformanceOverlay(!state.performanceOverlay) },
                trailing = {
                    Switch(
                        checked = state.performanceOverlay,
                        onCheckedChange = onTogglePerformanceOverlay,
                    )
                },
            )
            // 樣式只在疊層開著時給：關著時兩顆鍵按了看不到差別
            if (state.performanceOverlay) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ScalingButton(
                        text = stringResource(R.string.stream_perf_style_compact),
                        selected = state.performanceOverlayStyle == PerformanceOverlayStyle.COMPACT,
                        onClick = { onPerformanceOverlayStyle(PerformanceOverlayStyle.COMPACT) },
                        modifier = Modifier.weight(1f),
                    )
                    ScalingButton(
                        text = stringResource(R.string.stream_perf_style_detailed),
                        selected = state.performanceOverlayStyle == PerformanceOverlayStyle.DETAILED,
                        onClick = { onPerformanceOverlayStyle(PerformanceOverlayStyle.DETAILED) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            }
        }
    }
}

/** 百分比照語系格式化（土耳其語是「%35」、法語「35 %」），不自己拼字串。 */
@Composable
private fun rememberPercentFormat(): NumberFormat {
    val locale = LocalConfiguration.current.locales[0]
    return remember(locale) { NumberFormat.getPercentInstance(locale) }
}

/**
 * 直播那一格的圖示：沒在播是空心圈、播出中是實心紅點（跟膠囊的紅點同一個意思，docs/28 §4.4）。
 * 圖示集裡沒有「直播」，用畫的，筆畫粗細跟 RpIcons 同一套。
 */
@Composable
private fun LiveDot(active: Boolean) {
    val colors = RemotePadTheme.colors
    val shapes = RemotePadTheme.shapes
    Canvas(Modifier.size(RemotePadDimens.iconRow)) {
        val radius = size.minDimension * LIVE_DOT_RADIUS
        if (active) {
            drawCircle(color = colors.error, radius = radius)
        } else {
            drawCircle(color = colors.textSecondary, radius = radius, style = Stroke(width = shapes.iconStroke.toPx()))
        }
    }
}

/** 紅點半徑佔圖示框的比例。 */
private const val LIVE_DOT_RADIUS = 0.28f

@Composable
private fun ScalingButton(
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

private val PANEL_WIDTH = 320.dp
private const val PANEL_ALPHA = 0.92f
