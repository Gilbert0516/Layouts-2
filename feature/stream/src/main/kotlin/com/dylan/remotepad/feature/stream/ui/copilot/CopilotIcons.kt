package com.dylan.remotepad.feature.stream.ui.copilot

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.core.ui.theme.RemotePadTheme

/*
 * AI 副駕駛的 HUD 與攻略面板圖示（docs/23/06 §3.2、docs/23/08 §2.3）。core-ui 的 Rp*Icon 裡沒有對話框與書本，
 * 這裡照同一套語彙自繪（線寬與線端取主題，05 §6 不用 Material 填色圖示）。
 * 刻意和畫面手柄的 MIC 鍵（RpMicIcon，主機麥克風）長得不一樣：AI 的是對話框裡疊一支麥克風。
 */

/** 對話框疊麥克風：按住問 AI。 */
@Composable
internal fun CopilotVoiceIcon(
    color: Color = RemotePadTheme.colors.textMuted,
    size: Dp = RemotePadDimens.iconRow,
    modifier: Modifier = Modifier,
) {
    val shapes = RemotePadTheme.shapes
    Canvas(modifier.size(size)) {
        val stroke = shapes.iconStroke.toPx()
        val w = this.size.width
        val h = this.size.height
        // 對話框：圓角矩形 + 左下一個小尾巴
        val bubble = Path().apply {
            val l = w * 0.08f
            val t = h * 0.10f
            val r = w * 0.92f
            val b = h * 0.72f
            val rad = w * 0.14f
            moveTo(l + rad, t)
            lineTo(r - rad, t)
            quadraticTo(r, t, r, t + rad)
            lineTo(r, b - rad)
            quadraticTo(r, b, r - rad, b)
            lineTo(w * 0.40f, b)
            lineTo(w * 0.22f, h * 0.90f)
            lineTo(w * 0.26f, b)
            lineTo(l + rad, b)
            quadraticTo(l, b, l, b - rad)
            lineTo(l, t + rad)
            quadraticTo(l, t, l + rad, t)
            close()
        }
        drawPath(bubble, color, style = Stroke(width = stroke, cap = shapes.iconCap))
        // 框裡的麥克風：膠囊收音頭 + 底下一小段立柱
        val capW = w * 0.18f
        val capTop = h * 0.22f
        val capBottom = h * 0.50f
        drawRoundRect(
            color = color,
            topLeft = Offset(w * 0.5f - capW / 2f, capTop),
            size = Size(capW, capBottom - capTop),
            cornerRadius = CornerRadius(capW / 2f, capW / 2f),
            style = Stroke(width = stroke, cap = shapes.iconCap),
        )
        drawLine(color, Offset(w * 0.5f, capBottom), Offset(w * 0.5f, h * 0.62f), stroke, shapes.iconCap)
    }
}

/** 翻開的書：攻略面板（docs/23/08 §2.3）。 */
@Composable
internal fun CopilotGuideIcon(
    color: Color = RemotePadTheme.colors.textMuted,
    size: Dp = RemotePadDimens.iconRow,
    modifier: Modifier = Modifier,
) {
    val shapes = RemotePadTheme.shapes
    Canvas(modifier.size(size)) {
        val stroke = shapes.iconStroke.toPx()
        val w = this.size.width
        val h = this.size.height
        val style = Stroke(width = stroke, cap = shapes.iconCap, join = StrokeJoin.Round)
        // 兩頁：外緣上緣微微上翹，在書脊處交會
        val spineTop = h * 0.26f
        val spineBottom = h * 0.84f
        val left = Path().apply {
            moveTo(w * 0.5f, spineTop)
            quadraticTo(w * 0.32f, h * 0.16f, w * 0.08f, h * 0.20f)
            lineTo(w * 0.08f, h * 0.76f)
            quadraticTo(w * 0.32f, h * 0.72f, w * 0.5f, spineBottom)
        }
        val right = Path().apply {
            moveTo(w * 0.5f, spineTop)
            quadraticTo(w * 0.68f, h * 0.16f, w * 0.92f, h * 0.20f)
            lineTo(w * 0.92f, h * 0.76f)
            quadraticTo(w * 0.68f, h * 0.72f, w * 0.5f, spineBottom)
        }
        drawPath(left, color, style = style)
        drawPath(right, color, style = style)
        drawLine(color, Offset(w * 0.5f, spineTop), Offset(w * 0.5f, spineBottom), stroke, shapes.iconCap)
        // 右頁兩行字
        drawLine(color, Offset(w * 0.62f, h * 0.40f), Offset(w * 0.80f, h * 0.38f), stroke * 0.8f, shapes.iconCap)
        drawLine(color, Offset(w * 0.62f, h * 0.54f), Offset(w * 0.80f, h * 0.52f), stroke * 0.8f, shapes.iconCap)
    }
}

/** 螢幕加一個小三角播放記號：「附上目前畫面」切換（攻略追問列）。 */
@Composable
internal fun CopilotScreenIcon(
    color: Color = RemotePadTheme.colors.textMuted,
    size: Dp = RemotePadDimens.iconRow,
    modifier: Modifier = Modifier,
) {
    val shapes = RemotePadTheme.shapes
    Canvas(modifier.size(size)) {
        val stroke = shapes.iconStroke.toPx()
        val w = this.size.width
        val h = this.size.height
        drawRoundRect(
            color = color,
            topLeft = Offset(w * 0.08f, h * 0.18f),
            size = Size(w * 0.84f, h * 0.52f),
            cornerRadius = CornerRadius(w * 0.06f, w * 0.06f),
            style = Stroke(width = stroke, cap = shapes.iconCap),
        )
        // 底座
        drawLine(color, Offset(w * 0.5f, h * 0.70f), Offset(w * 0.5f, h * 0.82f), stroke, shapes.iconCap)
        drawLine(color, Offset(w * 0.32f, h * 0.84f), Offset(w * 0.68f, h * 0.84f), stroke, shapes.iconCap)
        // 畫面中的三角
        val play = Path().apply {
            moveTo(w * 0.43f, h * 0.32f)
            lineTo(w * 0.60f, h * 0.44f)
            lineTo(w * 0.43f, h * 0.56f)
            close()
        }
        drawPath(play, color, style = Stroke(width = stroke * 0.8f, cap = shapes.iconCap, join = StrokeJoin.Round))
    }
}
