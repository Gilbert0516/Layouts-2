package com.dylan.remotepad.feature.live.panel

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.dylan.remotepad.core.live.api.LiveError
import com.dylan.remotepad.core.live.api.LiveSummary
import com.dylan.remotepad.core.session.PaywallSource
import com.dylan.remotepad.core.ui.components.PrimaryButton
import com.dylan.remotepad.core.ui.components.SecondaryButton
import com.dylan.remotepad.core.ui.components.StatTileData
import com.dylan.remotepad.core.ui.components.StatTileRow
import com.dylan.remotepad.core.ui.insets.avoidCutoutAndGestures
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.carbonTexture
import com.dylan.remotepad.core.ui.theme.currentLocale
import com.dylan.remotepad.core.ui.theme.localized
import com.dylan.remotepad.feature.live.R
import com.dylan.remotepad.feature.live.model.LiveFormat
import com.dylan.remotepad.feature.live.setup.NoteBlock
import com.dylan.remotepad.feature.live.ui.LiveBodyText
import com.dylan.remotepad.feature.live.ui.openVideo
import com.dylan.remotepad.feature.live.ui.shareVideo
import com.dylan.remotepad.feature.live.ui.swallowTouches
import java.io.File

/**
 * 直播總結（docs/28 §4.4 最後一點）與失敗說明。置中的卡片，蓋在串流畫面上、點不穿。
 *
 * 不用 Dialog：Dialog 是另一個視窗，會把實體手把的按鍵事件搶走（純淨模式下手把接在手機上）。
 */
@Composable
internal fun LiveSummaryCard(
    summary: LiveSummary,
    trialStreamsLeft: Int?,
    onOpenPaywall: (String) -> Unit,
    onClose: () -> Unit,
) {
    val colors = RemotePadTheme.colors
    val locale = currentLocale()
    SummaryFrame {
        Text(
            text = stringResource(if (summary.recordOnly) R.string.live_summary_title_record else R.string.live_summary_title),
            style = RemotePadTheme.type.title.localized(),
            color = colors.text,
        )
        val (bitrate, mbps) = LiveFormat.bitrate(summary.averageBitrateKbps, locale)
        StatTileRow(
            tiles = listOf(
                StatTileData(stringResource(R.string.live_summary_duration), LiveFormat.duration(summary.durationMs)),
                StatTileData(
                    stringResource(R.string.live_summary_bitrate),
                    bitrate,
                    stringResource(if (mbps) R.string.live_unit_mbps else R.string.live_unit_kbps),
                ),
                StatTileData(
                    stringResource(R.string.live_summary_dropped),
                    LiveFormat.percent(summary.droppedFrameRatio, locale),
                    stringResource(R.string.live_unit_percent),
                ),
            ),
            modifier = Modifier.fillMaxWidth(),
        )
        val second = buildList {
            summary.peakViewers?.let { add(StatTileData(stringResource(R.string.live_summary_peak), it.toString())) }
            add(StatTileData(stringResource(R.string.live_summary_degrade), summary.degradeSteps.toString()))
        }
        StatTileRow(tiles = second, modifier = Modifier.fillMaxWidth())

        summary.endedBy?.let { reason -> NoteBlock(stringResource(reason.textRes())) }
        // 哪個平台、為什麼、怎麼修（docs/33 §4.6）：只說「全部失敗」使用者不知道要改什麼
        FailedOutputsBlock(summary.failedOutputs)

        // 寫進 MediaStore 時路徑可能拿不到、只有 URI（RecordingResult）：任一有值就是有錄到
        if (summary.recordingContentUri != null || summary.recordingPath != null) {
            RecordingRow(summary.recordingPath, summary.recordingContentUri)
        }

        // 試用（docs/28 §9.2）：最後一場要講清楚接下來哪些進階功能會收起來，並給一顆看 Pro 的按鈕。
        // 浮水印不在這裡講：試用場本來就有浮水印，試用完也沒有變。
        // trialStreamsLeft 為 null 代表現在已經擁有 Pro（剛買）或進階功能這次不收費（早期用戶）：什麼都不講
        val left = trialStreamsLeft
        if (summary.usedTrial && left != null) {
            if (left <= 0) {
                NoteBlock(stringResource(R.string.live_summary_trial_last))
                SecondaryButton(
                    text = stringResource(R.string.live_action_see_pro),
                    onClick = { onOpenPaywall(PaywallSource.LIVE_TRIAL_END) },
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                LiveBodyText(pluralStringResource(R.plurals.live_summary_trial_left, left, left), muted = false)
                // 還有額度時也先講清楚用完之後哪些會收起來，最後一場才不會嚇一跳（docs/28 §9.2）
                LiveBodyText(stringResource(R.string.live_summary_trial_after))
            }
        }

        PrimaryButton(
            text = stringResource(R.string.live_action_close),
            onClick = onClose,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** 開不了播或被迫結束。 */
@Composable
internal fun LiveFailedCard(error: LiveError, onClose: () -> Unit) {
    SummaryFrame {
        Text(
            text = stringResource(R.string.live_failed_title),
            style = RemotePadTheme.type.title.localized(),
            color = RemotePadTheme.colors.text,
        )
        NoteBlock(stringResource(error.textRes()))
        PrimaryButton(
            text = stringResource(R.string.live_action_close),
            onClick = onClose,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun SummaryFrame(content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    val colors = RemotePadTheme.colors
    val shapes = RemotePadTheme.shapes
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background.copy(alpha = SCRIM_ALPHA))
            .swallowTouches()
            .avoidCutoutAndGestures()
            .padding(16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = CARD_MAX_WIDTH)
                .fillMaxWidth()
                .background(colors.surfaceElevated, shapes.dialog)
                .clip(shapes.dialog)
                .carbonTexture()
                .border(shapes.hairline, colors.outline, shapes.dialog)
                .verticalScroll(rememberScrollState())
                .padding(RemotePadDimens.cardPadding),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            content = content,
        )
    }
}

/**
 * @param path 檔案路徑，只拿來顯示檔名；寫進 MediaStore 而拿不到實際路徑時為 null（不顯示檔名）
 * @param contentUri MediaStore 的 URI（`LiveSummary.recordingContentUri`），打開與分享直接用它；
 *   寫在 app 目錄（Android 9 以下）時為 null，只能說存在哪
 */
@Composable
private fun RecordingRow(path: String?, contentUri: String?) {
    val context = LocalContext.current
    val uri = remember(contentUri) { contentUri?.let { runCatching { Uri.parse(it) }.getOrNull() } }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = stringResource(R.string.live_summary_recording),
            style = RemotePadTheme.type.label.localized(),
            color = RemotePadTheme.colors.textMuted,
        )
        if (path != null) {
            Text(
                text = File(path).name,
                style = RemotePadTheme.type.mono,
                color = RemotePadTheme.colors.textSecondary,
            )
        }
        val resolved = uri
        if (resolved == null) {
            LiveBodyText(stringResource(R.string.live_summary_recording_missing))
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SecondaryButton(text = stringResource(R.string.live_action_open), onClick = { context.openVideo(resolved) })
                SecondaryButton(text = stringResource(R.string.live_action_share), onClick = { context.shareVideo(resolved) })
            }
        }
    }
}

private fun LiveError.textRes(): Int = when (this) {
    LiveError.PIPELINE_UNAVAILABLE -> R.string.live_ended_pipeline
    LiveError.ALL_OUTPUTS_FAILED -> R.string.live_ended_all_failed
    LiveError.DESTINATION_MISSING -> R.string.live_ended_destination_missing
    LiveError.HOST_GONE -> R.string.live_ended_host_gone
    LiveError.NO_HOST -> R.string.live_ended_no_host
    LiveError.BACKGROUNDED -> R.string.live_ended_backgrounded
    LiveError.STORAGE_FULL -> R.string.live_ended_storage_full
    LiveError.UNKNOWN -> R.string.live_ended_unknown
}

private const val SCRIM_ALPHA = 0.72f
private val CARD_MAX_WIDTH = 440.dp
