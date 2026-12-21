package com.dylan.remotepad.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dylan.remotepad.R
import com.dylan.remotepad.core.data.prefs.BitrateMode
import com.dylan.remotepad.core.data.prefs.DecoderSelection
import com.dylan.remotepad.core.data.prefs.StreamCodec
import com.dylan.remotepad.core.data.prefs.StreamFps
import com.dylan.remotepad.core.data.prefs.StreamResolution
import com.dylan.remotepad.core.data.prefs.StreamSettings
import com.dylan.remotepad.core.data.prefs.VideoScaling
import com.dylan.remotepad.core.media.DecoderInfo
import com.dylan.remotepad.core.ui.components.ProTag
import com.dylan.remotepad.core.ui.components.RpCheckIcon
import com.dylan.remotepad.core.ui.components.SectionLabel
import com.dylan.remotepad.core.ui.components.SettingRow
import com.dylan.remotepad.core.ui.components.TextActionButton
import com.dylan.remotepad.core.ui.components.TopBar
import com.dylan.remotepad.core.ui.insets.standardPageInsets
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.gridTexture
import com.dylan.remotepad.core.ui.theme.localized
import com.dylan.remotepad.core.ui.theme.skyGradient
import kotlin.math.roundToInt

/**
 * 畫質頁（01 §4.3、05 §9 設定列）。標準頁邊襯區（04 §5.2）。
 *
 * Pro 檔位（1080p、60 fps、手調位元率）先過 [QualityViewModel] 的 gate，
 * 未解鎖不寫入設定，只把選擇記著；購買回來後自動套用一次（01 §4.10）。
 *
 * @param onOpenPaywall 開付費牆，參數為來源代號（04 §5.5，本頁固定為 `quality`）。
 */
@Composable
fun QualityScreen(
    onBack: () -> Unit,
    onOpenPaywall: (source: String) -> Unit,
    viewModel: QualityViewModel = hiltViewModel(),
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    // 17 D10：PRO 標籤問「功能被不被鎖」（收費且未購買），不是 !isPro；現在畫質與 FSR 都免費，兩者恆 false
    val qualityLocked by viewModel.qualityLocked.collectAsStateWithLifecycle()
    val fsrLocked by viewModel.fsrLocked.collectAsStateWithLifecycle()

    // 從付費牆回到本頁時重讀一次購買狀態
    LaunchedEffect(Unit) { viewModel.refreshProState() }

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
            title = stringResource(R.string.quality_title),
            actions = {
                TextActionButton(text = stringResource(R.string.action_back), onClick = onBack)
            },
        )

        // PRO 標籤與 ViewModel 的 gate 讀同一份免費層上限（實機回饋 三-1）：以前這裡是硬編的
        // 720p30，後台把 free_stream_max_profile 放寬時只有設定頁摘要跟著動，畫質頁照樣打 PRO。
        val freeTierCap = viewModel.freeTierCap

        SectionLabel(text = stringResource(R.string.quality_section_resolution))
        StreamResolution.entries.forEach { value ->
            OptionRow(
                title = stringResource(resolutionLabel(value)),
                selected = settings.resolution == value,
                proOnly = QualityRules.isProOnly(value, freeTierCap) && qualityLocked,
                onClick = { viewModel.selectResolution(value, onOpenPaywall) },
            )
        }

        SectionLabel(text = stringResource(R.string.quality_section_fps))
        StreamFps.entries.forEach { value ->
            OptionRow(
                title = stringResource(R.string.quality_fps_format, value.value),
                selected = settings.fps == value,
                proOnly = QualityRules.isProOnly(value, freeTierCap) && qualityLocked,
                onClick = { viewModel.selectFps(value, onOpenPaywall) },
            )
        }

        SectionLabel(text = stringResource(R.string.quality_section_codec))
        StreamCodec.entries.forEach { value ->
            val unavailable = QualityRules.unavailableReason(value, viewModel.capability, viewModel.hevcEnabled)
            val available = unavailable == null
            OptionRow(
                title = stringResource(codecLabel(value)),
                // 不可用的原因優先；可用時 HEVC／HDR 要說明只有 PS5 會送，設定是全域的、不綁主機，
                // 所以連 PS4 時由串流頁自動降 H.264 並提示，而不是在這裡把選項鎖掉
                subtitle = when {
                    unavailable != null -> stringResource(codecUnavailableText(unavailable))
                    value != StreamCodec.H264 -> stringResource(R.string.quality_codec_ps5_only)
                    else -> null
                },
                selected = available && settings.codec == value,
                enabled = available,
                // 與 selectCodec 的 gate 同源：能選但會被付費牆擋的檔位要先掛 PRO 標
                proOnly = available && QualityRules.isProOnly(value) && qualityLocked,
                onClick = { viewModel.selectCodec(value, onOpenPaywall) },
            )
        }

        // 解碼器（畫質 Pro 檔，02 §4；17 D10 起免費）：自動／只挑硬體／指定。清單由系統列舉，不是寫死的。
        SectionLabel(text = stringResource(R.string.quality_section_decoder))
        val decoderOptions = remember(settings.codec) {
            viewModel.decoderOptions(settings.codec)
        }
        OptionRow(
            title = stringResource(R.string.quality_decoder_auto),
            subtitle = stringResource(R.string.quality_decoder_auto_desc),
            selected = settings.decoder == DecoderSelection.Auto,
            proOnly = qualityLocked,
            onClick = { viewModel.selectDecoder(DecoderSelection.Auto, onOpenPaywall) },
        )
        OptionRow(
            title = stringResource(R.string.quality_decoder_hardware),
            subtitle = stringResource(R.string.quality_decoder_hardware_desc),
            selected = settings.decoder == DecoderSelection.Hardware,
            proOnly = qualityLocked,
            onClick = { viewModel.selectDecoder(DecoderSelection.Hardware, onOpenPaywall) },
        )
        decoderOptions.forEach { decoder ->
            val selection = DecoderSelection.Named(decoder.name)
            OptionRow(
                title = decoder.name,
                subtitle = decoderSubtitle(decoder),
                selected = settings.decoder == selection,
                proOnly = qualityLocked,
                onClick = { viewModel.selectDecoder(selection, onOpenPaywall) },
            )
        }

        // FSR（02 §4；17 D10 起免費）：另一條 GL 管線，設定改了要下一場串流才生效。
        SectionLabel(text = stringResource(R.string.quality_section_enhance))
        val fsrOn = settings.fsrEnabled && !fsrLocked
        OptionRow(
            title = stringResource(R.string.quality_fsr),
            subtitle = stringResource(R.string.quality_fsr_subtitle),
            selected = fsrOn,
            proOnly = fsrLocked,
            onClick = { viewModel.selectFsr(!settings.fsrEnabled, onOpenPaywall) },
        )
        if (fsrOn) {
            FsrSharpnessSlider(
                sharpness = settings.fsrSharpness,
                onCommit = viewModel::commitFsrSharpness,
            )
            Text(
                text = stringResource(R.string.quality_fsr_restart),
                style = RemotePadTheme.type.bodySmall.localized(),
                color = RemotePadTheme.colors.textMuted,
            )
        }

        // 畫面比例：免費功能，不過付費牆。預設完整顯示（有黑邊），
        // 串流頁的快捷面板改的是同一份設定。
        SectionLabel(text = stringResource(R.string.quality_section_scaling))
        VideoScaling.entries.forEach { value ->
            OptionRow(
                title = stringResource(scalingLabel(value)),
                subtitle = stringResource(scalingSubtitle(value)),
                selected = settings.scaling == value,
                onClick = { viewModel.selectScaling(value) },
            )
        }

        SectionLabel(text = stringResource(R.string.quality_section_bitrate))
        OptionRow(
            title = stringResource(R.string.quality_bitrate_auto),
            subtitle = stringResource(R.string.quality_bitrate_auto_subtitle),
            selected = settings.bitrate is BitrateMode.Auto,
            onClick = viewModel::selectAutoBitrate,
        )
        val manual = settings.bitrate as? BitrateMode.Manual
        OptionRow(
            title = stringResource(R.string.quality_bitrate_manual),
            value = manual?.let { stringResource(R.string.quality_bitrate_mbps_format, it.kbps / KBPS_PER_MBPS) },
            selected = manual != null,
            proOnly = qualityLocked,
            onClick = { viewModel.selectManualBitrate(onPaywall = onOpenPaywall) },
        )
        if (manual != null && !qualityLocked) {
            BitrateSlider(
                kbps = manual.kbps,
                onCommit = viewModel::commitManualBitrate,
            )
        }

        // 只有畫質真的被鎖時才講上限：付費版、已購買、或畫質不收費（17 D10，現在）都沒有免費層，這行只會誤導
        if (qualityLocked) {
            Text(
                text = stringResource(R.string.quality_hint),
                style = RemotePadTheme.type.bodySmall.localized(),
                color = RemotePadTheme.colors.textMuted,
            )
        }

        Spacer(modifier = Modifier.height(RemotePadDimens.sectionGap))
    }
}

/**
 * 選項列：選中時右側一個勾（05 §7 設定列）。
 * [proOnly] 為 true 時右側改掛 `PRO` 標籤，點下去會走 gate。
 */
@Composable
private fun OptionRow(
    title: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    value: String? = null,
    enabled: Boolean = true,
    proOnly: Boolean = false,
) {
    SettingRow(
        title = title,
        modifier = modifier,
        subtitle = subtitle,
        value = value,
        enabled = enabled,
        onClick = onClick,
        trailing = when {
            proOnly -> {
                { ProTag() }
            }
            selected -> {
                { RpCheckIcon(color = RemotePadTheme.colors.primary) }
            }
            else -> null
        },
    )
}

/**
 * FSR 銳化滑桿。
 *
 * 內部用的是 AMD 的 sharpness（0 最銳、2 最鈍，見 02 §4），但那個數字對使用者沒有意義，
 * 所以顯示的是反過來的百分比：100% 最銳、0% 完全不銳化。
 */
@Composable
private fun FsrSharpnessSlider(sharpness: Float, onCommit: (Float) -> Unit) {
    var draft by remember(sharpness) { mutableFloatStateOf(sharpness) }
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = stringResource(
                R.string.quality_fsr_sharpening_format,
                "${((StreamSettings.MAX_FSR_SHARPNESS - draft) /
                    (StreamSettings.MAX_FSR_SHARPNESS - StreamSettings.MIN_FSR_SHARPNESS) * 100).roundToInt()}%",
            ),
            style = RemotePadTheme.type.number.localized(),
            color = RemotePadTheme.colors.text,
        )
        Slider(
            value = draft,
            onValueChange = { draft = it },
            onValueChangeFinished = { onCommit(draft) },
            valueRange = StreamSettings.MIN_FSR_SHARPNESS..StreamSettings.MAX_FSR_SHARPNESS,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** 手調位元率滑桿（2 到 50 Mbps）。拖曳期間只動本地狀態，放開才寫入。 */
@Composable
private fun BitrateSlider(kbps: Int, onCommit: (Int) -> Unit) {
    var draft by remember(kbps) { mutableFloatStateOf(kbps.toFloat()) }
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = stringResource(
                R.string.quality_bitrate_mbps_format,
                (draft / KBPS_PER_MBPS).toInt(),
            ),
            style = RemotePadTheme.type.number.localized(),
            color = RemotePadTheme.colors.text,
        )
        Slider(
            value = draft,
            onValueChange = { draft = it },
            onValueChangeFinished = { onCommit(draft.toInt()) },
            valueRange = BitrateMode.MIN_KBPS.toFloat()..BitrateMode.MAX_KBPS.toFloat(),
            steps = BITRATE_STEPS,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

// 以下四個對照表是 internal：TV 設定頁（app/.../tv）用同一套選項文案，不另抄一份
internal fun resolutionLabel(value: StreamResolution): Int = when (value) {
    StreamResolution.P360 -> R.string.quality_resolution_360
    StreamResolution.P540 -> R.string.quality_resolution_540
    StreamResolution.P720 -> R.string.quality_resolution_720
    StreamResolution.P1080 -> R.string.quality_resolution_1080
}

internal fun scalingLabel(value: VideoScaling): Int = when (value) {
    VideoScaling.FIT -> R.string.quality_scaling_fit
    VideoScaling.STRETCH -> R.string.quality_scaling_stretch
    VideoScaling.CROP -> R.string.quality_scaling_crop
}

internal fun scalingSubtitle(value: VideoScaling): Int = when (value) {
    VideoScaling.FIT -> R.string.quality_scaling_fit_subtitle
    VideoScaling.STRETCH -> R.string.quality_scaling_stretch_subtitle
    VideoScaling.CROP -> R.string.quality_scaling_crop_subtitle
}

/**
 * 解碼器那一列的副標：硬體／軟體 + 有沒有低延遲。
 *
 * 這兩個資訊是使用者選它的唯一理由——名字本身（`c2.qti.hevc.decoder.low_latency`）看不出差別。
 */
@Composable
private fun decoderSubtitle(decoder: DecoderInfo): String = buildString {
    append(
        stringResource(
            if (decoder.hardware) R.string.quality_decoder_hw else R.string.quality_decoder_sw,
        ),
    )
    if (decoder.lowLatency) {
        append(" · ")
        append(stringResource(R.string.quality_decoder_low_latency))
    }
}

internal fun codecLabel(value: StreamCodec): Int = when (value) {
    StreamCodec.H264 -> R.string.quality_codec_h264
    StreamCodec.HEVC -> R.string.quality_codec_hevc
    StreamCodec.HEVC_HDR -> R.string.quality_codec_hevc_hdr
}

internal fun codecUnavailableText(reason: CodecUnavailableReason): Int = when (reason) {
    CodecUnavailableReason.REMOTE_DISABLED -> R.string.quality_codec_unavailable
    CodecUnavailableReason.DEVICE -> R.string.quality_codec_unsupported_device
    CodecUnavailableReason.SCREEN -> R.string.quality_codec_unsupported_screen
}

private const val KBPS_PER_MBPS = 1_000

/** 2 到 50 Mbps 每 1 Mbps 一格，扣掉兩端共 47 個中間停點。 */
private const val BITRATE_STEPS =
    (BitrateMode.MAX_KBPS - BitrateMode.MIN_KBPS) / KBPS_PER_MBPS - 1
