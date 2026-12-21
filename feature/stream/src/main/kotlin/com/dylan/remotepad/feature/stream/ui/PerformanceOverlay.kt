package com.dylan.remotepad.feature.stream.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dylan.remotepad.core.data.prefs.PerformanceOverlayStyle
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.localized
import com.dylan.remotepad.feature.stream.R
import com.dylan.remotepad.feature.stream.session.LatencyGrade
import com.dylan.remotepad.feature.stream.session.StreamLatency
import com.dylan.remotepad.feature.stream.session.StreamStats
import com.dylan.remotepad.feature.stream.session.StreamStatsFormat

/**
 * 效能疊層（01 §4.3、02 §4），Pro 功能。
 *
 * 兩組數字分開放：**這台裝置**（fps、解碼、渲染）與**網路**（位元率、RTT、丟包）。
 * 使用者說「很卡」時，兩組的組合就能指出方向：位元率遠低於設定值 → 網路；位元率正常
 * 但解碼耗時高 → 這台裝置解不動。混在一起講只會讓人兩邊都懷疑。
 *
 * 刻意用半透明黑底＋單色字：串流畫面本身的顏色與亮度變化很大，疊層要能在任何畫面上讀得到，
 * 所以不跟主題色，只跟主題的字型與圓角。
 *
 * 兩種樣式（實機回饋「太大且不能調整」）：以前是八行、數值用 22sp 的大數字字級，
 * 手機橫屏左側被佔掉快一半的高度。
 * - [PerformanceOverlayStyle.COMPACT]：一行，只留判斷「能不能玩」要的四個數；
 * - [PerformanceOverlayStyle.DETAILED]：完整數值，兩欄排開、改用小字級。
 *
 * 公開給 feature-tv：TV 的效能疊層是同一份數字與排版（docs/11 批次 9）。TV 隔著客廳看，
 * 小字級讀不到，所以 [tenFoot] 為 true 時數值維持大數字字級。
 */
@Composable
fun PerformanceOverlay(
    stats: StreamStats,
    modifier: Modifier = Modifier,
    style: PerformanceOverlayStyle = PerformanceOverlayStyle.DETAILED,
    tenFoot: Boolean = false,
) {
    when (style) {
        PerformanceOverlayStyle.COMPACT -> CompactOverlay(stats, modifier)
        PerformanceOverlayStyle.DETAILED -> DetailedOverlay(stats, tenFoot, modifier)
    }
}

/**
 * 精簡樣式：`60 fps · 25.0 Mbps · 延遲 ≈38 ms · 丟包 0%`。
 *
 * fps 與位元率靠單位就認得出來，不再掛標籤；延遲與丟包光看數字分不出是哪一個，留短標籤。
 */
@Composable
private fun CompactOverlay(stats: StreamStats, modifier: Modifier) {
    val valueStyle = RemotePadTheme.type.numberUnit.localized()
    // label 字級的字距在一行裡太鬆，收掉；行高對齊數值
    val labelStyle = RemotePadTheme.type.label.localized()
        .copy(fontSize = 10.sp, lineHeight = valueStyle.lineHeight, letterSpacing = 0.5.sp)
    Row(
        modifier = modifier.overlayBackground(horizontal = 8.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = if (stats.fps > 0) "${stats.fps} fps" else "— fps",
            style = valueStyle,
            color = Color.White,
            maxLines = 1,
        )
        Text(
            text = StreamStatsFormat.bitrate(stats.bitrateKbps),
            style = valueStyle,
            color = Color.White,
            maxLines = 1,
        )
        InlineStat(
            label = stringResource(R.string.stream_stats_latency_short),
            value = totalLatencyText(stats),
            valueColor = totalLatencyColor(stats),
            labelStyle = labelStyle,
            valueStyle = valueStyle,
        )
        InlineStat(
            label = stringResource(R.string.stream_stats_loss_short),
            value = StreamStatsFormat.loss(stats.packetLossPercent),
            valueColor = null,
            labelStyle = labelStyle,
            valueStyle = valueStyle,
        )
    }
}

/**
 * 詳細樣式：畫面格式一行、中間兩欄（左欄這台裝置、右欄網路）、底下總延遲一行。
 *
 * 兩欄用「標籤欄＋數值欄」四個直欄排，而不是一列一個 Row：每一格寬度由該欄最長的字決定，
 * 數值會上下對齊，換語言時也不必猜欄寬。標籤與數值用同一個行高，兩邊的列才對得齊。
 */
@Composable
private fun DetailedOverlay(stats: StreamStats, tenFoot: Boolean, modifier: Modifier) {
    val valueStyle = if (tenFoot) {
        RemotePadTheme.type.number.localized()
    } else {
        RemotePadTheme.type.numberUnit.localized()
    }
    val labelStyle = RemotePadTheme.type.label.localized().copy(lineHeight = valueStyle.lineHeight)
    Column(
        modifier = modifier.overlayBackground(horizontal = 10.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        StatsLine(
            label = stringResource(R.string.stream_stats_video),
            value = stats.format,
            labelStyle = labelStyle,
            valueStyle = valueStyle,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            // 左欄：這台裝置
            StatsColumn(
                labels = buildList {
                    add(stringResource(R.string.stream_stats_fps))
                    add(stringResource(R.string.stream_stats_decode))
                    // 沒有量到渲染耗時時整格不顯示：顯示成「0.0 ms」會讓人以為渲染是免費的
                    if (stats.hasRenderTime) add(stringResource(R.string.stream_stats_render))
                },
                values = buildList {
                    add(StreamStatsFormat.fps(stats.fps))
                    add(StreamStatsFormat.millis(stats.decodeMs))
                    if (stats.hasRenderTime) add(StreamStatsFormat.millis(stats.renderMs))
                },
                labelStyle = labelStyle,
                valueStyle = valueStyle,
            )
            Spacer(modifier = Modifier.width(6.dp))
            // 右欄：網路
            StatsColumn(
                labels = listOf(
                    stringResource(R.string.stream_stats_bitrate),
                    stringResource(R.string.stream_stats_rtt),
                    stringResource(R.string.stream_stats_loss),
                ),
                values = listOf(
                    StreamStatsFormat.bitrate(stats.bitrateKbps),
                    StreamStatsFormat.rtt(stats.rttMs),
                    StreamStatsFormat.loss(stats.packetLossPercent),
                ),
                labelStyle = labelStyle,
                valueStyle = valueStyle,
            )
        }
        /*
         * 總延遲（15 §2.5 第 4 點）：上面三個數字加起來才是使用者真正在意的東西，
         * 逐項相加本來是他自己在心裡做。數值帶顏色分級，因為「86ms 算好還是不好」
         * 光看數字答不出來——綠黃紅是這一行唯一的資訊量。
         */
        StatsLine(
            label = stringResource(R.string.stream_stats_total),
            value = totalLatencyText(stats),
            valueColor = totalLatencyColor(stats),
            labelStyle = labelStyle,
            valueStyle = valueStyle,
        )
    }
}

private fun Modifier.overlayBackground(horizontal: Dp, vertical: Dp): Modifier = composed {
    val shapes = RemotePadTheme.shapes
    background(Color.Black.copy(alpha = 0.55f), shapes.panel)
        .border(1.dp, Color.White.copy(alpha = 0.15f), shapes.panel)
        .padding(horizontal = horizontal, vertical = vertical)
}

private fun totalLatencyText(stats: StreamStats): String =
    if (StreamLatency.hasValue(stats)) StreamStatsFormat.rtt(StreamLatency.totalLatencyMs(stats)) else "—"

@Composable
private fun totalLatencyColor(stats: StreamStats): Color? =
    if (StreamLatency.hasValue(stats)) latencyColor(StreamLatency.grade(StreamLatency.totalLatencyMs(stats))) else null

/**
 * 分級顏色用主題語意色（05 §3.1）：`ready` 是「通過、就緒」、`accent` 是警示、`error` 是失敗。
 *
 * 主題沒有獨立強調色時（Hud 的 `accent` 等於 `primary`）黃燈會和綠燈太接近，
 * 那種情況退到 `primaryBright`，至少和 `ready` 分得開。疊層其餘部分維持白字不跟主題，
 * 只有這一格例外——它要傳達的就是「好／普通／糟」，沒有顏色等於沒有這一行。
 */
@Composable
private fun latencyColor(grade: LatencyGrade): Color {
    val colors = RemotePadTheme.colors
    return when (grade) {
        LatencyGrade.GOOD -> colors.ready
        LatencyGrade.FAIR -> if (colors.hasAccent) colors.accent else colors.primaryBright
        LatencyGrade.POOR -> colors.error
    }
}

@Composable
private fun StatsLine(
    label: String,
    value: String,
    labelStyle: TextStyle,
    valueStyle: TextStyle,
    valueColor: Color? = null,
) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(text = label, style = labelStyle, color = Color.White.copy(alpha = 0.7f))
        Text(text = value, style = valueStyle, color = valueColor ?: Color.White)
    }
}

@Composable
private fun StatsColumn(
    labels: List<String>,
    values: List<String>,
    labelStyle: TextStyle,
    valueStyle: TextStyle,
) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            labels.forEach { Text(text = it, style = labelStyle, color = Color.White.copy(alpha = 0.7f), maxLines = 1) }
        }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            values.forEach { Text(text = it, style = valueStyle, color = Color.White, maxLines = 1) }
        }
    }
}

@Composable
private fun InlineStat(
    label: String,
    value: String,
    valueColor: Color?,
    labelStyle: TextStyle,
    valueStyle: TextStyle,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = label, style = labelStyle, color = Color.White.copy(alpha = 0.7f), maxLines = 1)
        Text(text = value, style = valueStyle, color = valueColor ?: Color.White, maxLines = 1)
    }
}
