package com.dylan.remotepad.feature.live.setup

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.feature.live.ui.drawGamepad

/**
 * 第 0 步兩張示意圖（docs/28 §4.1：「配兩張示意圖」）。用 Canvas 畫線稿，不用點陣圖：
 * 三套主題換色時跟著變，也沒有授權問題。圖只是輔助，旁邊的文字已經把事情講完，
 * 所以不給 contentDescription（TalkBack 念文字就夠）。
 */

/** 手機橫拿著玩、右上角一顆直播紅點與訊號弧。 */
@Composable
internal fun PhonePlayIllustration(modifier: Modifier = Modifier) {
    val colors = RemotePadTheme.colors
    val shapes = RemotePadTheme.shapes
    Canvas(modifier.fillMaxWidth().aspectRatio(ASPECT)) {
        val stroke = shapes.iconStroke.toPx()
        val w = size.width
        val h = size.height
        // 手機（橫放）
        val phoneW = w * 0.56f
        val phoneH = phoneW * 0.48f
        val phoneLeft = (w - phoneW) / 2f
        val phoneTop = h * 0.30f
        drawRoundRect(
            color = colors.textSecondary,
            topLeft = Offset(phoneLeft, phoneTop),
            size = Size(phoneW, phoneH),
            cornerRadius = CornerRadius(phoneH * 0.16f),
            style = Stroke(stroke),
        )
        // 畫面裡的遊戲：一條地平線＋一個角色點，只是暗示
        val screenInset = phoneH * 0.14f
        drawLine(
            colors.primaryBright,
            Offset(phoneLeft + screenInset * 2, phoneTop + phoneH * 0.66f),
            Offset(phoneLeft + phoneW - screenInset * 2, phoneTop + phoneH * 0.66f),
            stroke,
            shapes.iconCap,
        )
        drawCircle(colors.primaryBright, radius = phoneH * 0.09f, center = Offset(phoneLeft + phoneW * 0.42f, phoneTop + phoneH * 0.48f), style = Stroke(stroke))
        // 兩側的拇指位置
        drawCircle(colors.textMuted, radius = phoneH * 0.12f, center = Offset(phoneLeft + phoneH * 0.32f, phoneTop + phoneH * 0.62f), style = Stroke(stroke))
        drawCircle(colors.textMuted, radius = phoneH * 0.12f, center = Offset(phoneLeft + phoneW - phoneH * 0.32f, phoneTop + phoneH * 0.62f), style = Stroke(stroke))
        drawLiveSignal(Offset(phoneLeft + phoneW, phoneTop), phoneH * 0.5f, stroke, colors.error, colors.primaryBright)
    }
}

/** 電視＋立在旁邊的手機＋人手上的手把。 */
@Composable
internal fun TvPlayIllustration(modifier: Modifier = Modifier) {
    val colors = RemotePadTheme.colors
    val shapes = RemotePadTheme.shapes
    Canvas(modifier.fillMaxWidth().aspectRatio(ASPECT)) {
        val stroke = shapes.iconStroke.toPx()
        val w = size.width
        val h = size.height
        // 電視
        val tvW = w * 0.52f
        val tvH = tvW * 0.58f
        val tvLeft = w * 0.10f
        val tvTop = h * 0.12f
        drawRoundRect(
            color = colors.textSecondary,
            topLeft = Offset(tvLeft, tvTop),
            size = Size(tvW, tvH),
            cornerRadius = CornerRadius(stroke * 2),
            style = Stroke(stroke),
        )
        drawLine(colors.textSecondary, Offset(tvLeft + tvW * 0.40f, tvTop + tvH), Offset(tvLeft + tvW * 0.36f, tvTop + tvH + h * 0.08f), stroke, shapes.iconCap)
        drawLine(colors.textSecondary, Offset(tvLeft + tvW * 0.60f, tvTop + tvH), Offset(tvLeft + tvW * 0.64f, tvTop + tvH + h * 0.08f), stroke, shapes.iconCap)
        drawLine(
            colors.primaryBright,
            Offset(tvLeft + tvW * 0.12f, tvTop + tvH * 0.70f),
            Offset(tvLeft + tvW * 0.88f, tvTop + tvH * 0.70f),
            stroke,
            shapes.iconCap,
        )
        drawCircle(colors.primaryBright, radius = tvH * 0.08f, center = Offset(tvLeft + tvW * 0.40f, tvTop + tvH * 0.52f), style = Stroke(stroke))
        // 立著的手機（直放）
        val phoneW = w * 0.11f
        val phoneH = phoneW * 2.0f
        val phoneLeft = tvLeft + tvW + w * 0.08f
        val phoneTop = tvTop + tvH + h * 0.08f - phoneH
        drawRoundRect(
            color = colors.textSecondary,
            topLeft = Offset(phoneLeft, phoneTop),
            size = Size(phoneW, phoneH),
            cornerRadius = CornerRadius(phoneW * 0.2f),
            style = Stroke(stroke),
        )
        // 手機螢幕上半是小預覽
        drawRect(
            color = colors.primaryBright,
            topLeft = Offset(phoneLeft + phoneW * 0.18f, phoneTop + phoneH * 0.14f),
            size = Size(phoneW * 0.64f, phoneW * 0.40f),
            style = Stroke(stroke * 0.8f),
        )
        drawLiveSignal(Offset(phoneLeft + phoneW, phoneTop), phoneW * 0.9f, stroke, colors.error, colors.primaryBright)
        // 手把
        val padW = w * 0.20f
        drawGamepad(colors.textMuted, stroke, shapes.iconCap, Offset(tvLeft + tvW * 0.30f, h * 0.76f), padW)
    }
}

/** 紅點＋兩道訊號弧：「這台在直播」。 */
private fun DrawScope.drawLiveSignal(anchor: Offset, radius: Float, stroke: Float, dot: Color, arc: Color) {
    drawCircle(dot, radius = radius * 0.16f, center = anchor)
    drawArc(
        color = arc,
        startAngle = -70f,
        sweepAngle = 50f,
        useCenter = false,
        topLeft = Offset(anchor.x - radius * 0.5f, anchor.y - radius * 0.5f),
        size = Size(radius, radius),
        style = Stroke(stroke),
    )
    drawArc(
        color = arc,
        startAngle = -70f,
        sweepAngle = 50f,
        useCenter = false,
        topLeft = Offset(anchor.x - radius * 0.85f, anchor.y - radius * 0.85f),
        size = Size(radius * 1.7f, radius * 1.7f),
        style = Stroke(stroke),
    )
}

/** 示意圖的寬高比。兩張卡片並排或上下排都用同一個比例，切換時版面不跳。 */
private const val ASPECT = 2.2f
