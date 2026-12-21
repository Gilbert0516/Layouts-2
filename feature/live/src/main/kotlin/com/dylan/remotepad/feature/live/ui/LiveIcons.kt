package com.dylan.remotepad.feature.live.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.core.ui.theme.RemotePadTheme

/**
 * 直播畫面用的線條圖示（05 §6：自繪、線條風格、不用 Material 填色圖示）。
 * 線寬與線端跟主題走，和 core-ui 的 Rp* 圖示同一套語彙；顏色一律由呼叫端傳主題 token。
 */

/** 直播中的紅點（實心，是唯一的填色圖示：這顆點本身就是「正在直播」的通用符號）。 */
@Composable
internal fun LiveDot(color: Color, size: Dp, modifier: Modifier = Modifier) {
    Canvas(modifier.size(size)) { drawCircle(color) }
}

@Composable
private fun LineIcon(
    color: Color,
    size: Dp,
    modifier: Modifier,
    draw: DrawScope.(stroke: Float, cap: androidx.compose.ui.graphics.StrokeCap) -> Unit,
) {
    val shapes = RemotePadTheme.shapes
    Canvas(modifier.size(size)) { draw(shapes.iconStroke.toPx(), shapes.iconCap) }
}

/** 鏡頭；[off] 時加一道斜線。 */
@Composable
internal fun CameraIcon(color: Color, size: Dp = RemotePadDimens.iconCard, off: Boolean = false, modifier: Modifier = Modifier) {
    LineIcon(color, size, modifier) { stroke, cap ->
        val w = this.size.width
        val h = this.size.height
        drawRoundRect(
            color = color,
            topLeft = Offset(w * 0.10f, h * 0.30f),
            size = Size(w * 0.56f, h * 0.42f),
            cornerRadius = CornerRadius(w * 0.06f),
            style = Stroke(stroke, cap = cap),
        )
        val lens = Path().apply {
            moveTo(w * 0.66f, h * 0.44f)
            lineTo(w * 0.90f, h * 0.32f)
            lineTo(w * 0.90f, h * 0.68f)
            lineTo(w * 0.66f, h * 0.56f)
        }
        drawPath(lens, color, style = Stroke(stroke, cap = cap))
        if (off) drawLine(color, Offset(w * 0.12f, h * 0.14f), Offset(w * 0.88f, h * 0.86f), stroke, cap)
    }
}

/** 眼睛；[off] 時加一道斜線（金鑰顯示／遮住）。 */
@Composable
internal fun EyeIcon(color: Color, size: Dp = RemotePadDimens.iconRow, off: Boolean = false, modifier: Modifier = Modifier) {
    LineIcon(color, size, modifier) { stroke, cap ->
        val w = this.size.width
        val h = this.size.height
        val eye = Path().apply {
            moveTo(w * 0.08f, h * 0.5f)
            quadraticTo(w * 0.5f, h * 0.05f, w * 0.92f, h * 0.5f)
            quadraticTo(w * 0.5f, h * 0.95f, w * 0.08f, h * 0.5f)
        }
        drawPath(eye, color, style = Stroke(stroke, cap = cap))
        drawCircle(color, radius = w * 0.13f, center = Offset(w * 0.5f, h * 0.5f), style = Stroke(stroke))
        if (off) drawLine(color, Offset(w * 0.16f, h * 0.14f), Offset(w * 0.84f, h * 0.86f), stroke, cap)
    }
}

/** 盾牌（隱私遮罩）。 */
@Composable
internal fun ShieldIcon(color: Color, size: Dp = RemotePadDimens.iconCard, modifier: Modifier = Modifier) {
    LineIcon(color, size, modifier) { stroke, cap ->
        val w = this.size.width
        val h = this.size.height
        val shield = Path().apply {
            moveTo(w * 0.5f, h * 0.10f)
            lineTo(w * 0.84f, h * 0.24f)
            lineTo(w * 0.80f, h * 0.56f)
            quadraticTo(w * 0.72f, h * 0.80f, w * 0.5f, h * 0.90f)
            quadraticTo(w * 0.28f, h * 0.80f, w * 0.20f, h * 0.56f)
            lineTo(w * 0.16f, h * 0.24f)
            close()
        }
        drawPath(shield, color, style = Stroke(stroke, cap = cap))
    }
}

/** 暫停（馬上回來）。 */
@Composable
internal fun PauseIcon(color: Color, size: Dp = RemotePadDimens.iconCard, modifier: Modifier = Modifier) {
    LineIcon(color, size, modifier) { stroke, cap ->
        val w = this.size.width
        val h = this.size.height
        drawLine(color, Offset(w * 0.36f, h * 0.22f), Offset(w * 0.36f, h * 0.78f), stroke * 1.4f, cap)
        drawLine(color, Offset(w * 0.64f, h * 0.22f), Offset(w * 0.64f, h * 0.78f), stroke * 1.4f, cap)
    }
}

/** 停止（結束直播）。 */
@Composable
internal fun StopIcon(color: Color, size: Dp = RemotePadDimens.iconCard, modifier: Modifier = Modifier) {
    LineIcon(color, size, modifier) { stroke, cap ->
        val w = this.size.width
        val h = this.size.height
        drawRect(color, Offset(w * 0.24f, h * 0.24f), Size(w * 0.52f, h * 0.52f), style = Stroke(stroke, cap = cap))
    }
}

/** 片段（精彩回放）：方框裡一個播放三角。 */
@Composable
internal fun ClipIcon(color: Color, size: Dp = RemotePadDimens.iconCard, modifier: Modifier = Modifier) {
    LineIcon(color, size, modifier) { stroke, cap ->
        val w = this.size.width
        val h = this.size.height
        drawRoundRect(
            color = color,
            topLeft = Offset(w * 0.16f, h * 0.26f),
            size = Size(w * 0.68f, h * 0.52f),
            cornerRadius = CornerRadius(w * 0.06f),
            style = Stroke(stroke, cap = cap),
        )
        val play = Path().apply {
            moveTo(w * 0.43f, h * 0.38f)
            lineTo(w * 0.62f, h * 0.52f)
            lineTo(w * 0.43f, h * 0.66f)
            close()
        }
        drawPath(play, color, style = Stroke(stroke, cap = cap))
    }
}

/** 麥克風加斜線（靜音）。開著的時候直接用 core-ui 的 RpMicIcon。 */
@Composable
internal fun MicOffSlash(color: Color, size: Dp = RemotePadDimens.iconCard, modifier: Modifier = Modifier) {
    LineIcon(color, size, modifier) { stroke, cap ->
        val w = this.size.width
        val h = this.size.height
        drawLine(color, Offset(w * 0.16f, h * 0.12f), Offset(w * 0.84f, h * 0.88f), stroke, cap)
    }
}

/** 往「起始側」的箭頭（返回上一步）；RTL 自動鏡射。 */
@Composable
internal fun ChevronStartIcon(color: Color, size: Dp = RemotePadDimens.iconRow, modifier: Modifier = Modifier) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    LineIcon(color, size, modifier) { stroke, cap ->
        val w = this.size.width
        val h = this.size.height
        val tip = if (rtl) w * 0.62f else w * 0.38f
        val tail = if (rtl) w * 0.38f else w * 0.62f
        drawLine(color, Offset(tail, h * 0.22f), Offset(tip, h * 0.5f), stroke, cap)
        drawLine(color, Offset(tip, h * 0.5f), Offset(tail, h * 0.78f), stroke, cap)
    }
}

/** 往外開的連結（開平台頁面）。 */
@Composable
internal fun ExternalIcon(color: Color, size: Dp = RemotePadDimens.iconRow, modifier: Modifier = Modifier) {
    LineIcon(color, size, modifier) { stroke, cap ->
        val w = this.size.width
        val h = this.size.height
        val box = Path().apply {
            moveTo(w * 0.46f, h * 0.20f)
            lineTo(w * 0.18f, h * 0.20f)
            lineTo(w * 0.18f, h * 0.82f)
            lineTo(w * 0.80f, h * 0.82f)
            lineTo(w * 0.80f, h * 0.54f)
        }
        drawPath(box, color, style = Stroke(stroke, cap = cap))
        drawLine(color, Offset(w * 0.46f, h * 0.54f), Offset(w * 0.84f, h * 0.16f), stroke, cap)
        drawLine(color, Offset(w * 0.60f, h * 0.16f), Offset(w * 0.84f, h * 0.16f), stroke, cap)
        drawLine(color, Offset(w * 0.84f, h * 0.16f), Offset(w * 0.84f, h * 0.40f), stroke, cap)
    }
}

/** 觀看人數（一個人形）。 */
@Composable
internal fun ViewerIcon(color: Color, size: Dp = RemotePadDimens.iconRow, modifier: Modifier = Modifier) {
    LineIcon(color, size, modifier) { stroke, cap ->
        val w = this.size.width
        val h = this.size.height
        drawCircle(color, radius = w * 0.17f, center = Offset(w * 0.5f, h * 0.32f), style = Stroke(stroke))
        drawArc(
            color = color,
            startAngle = 180f,
            sweepAngle = 180f,
            useCenter = false,
            topLeft = Offset(w * 0.18f, h * 0.58f),
            size = Size(w * 0.64f, h * 0.56f),
            style = Stroke(stroke, cap = cap),
        )
    }
}

/** 月亮（省電黑屏）。 */
@Composable
internal fun MoonIcon(color: Color, size: Dp = RemotePadDimens.iconRow, modifier: Modifier = Modifier) {
    LineIcon(color, size, modifier) { stroke, cap ->
        val w = this.size.width
        val h = this.size.height
        drawArc(
            color = color,
            startAngle = 60f,
            sweepAngle = 250f,
            useCenter = false,
            topLeft = Offset(w * 0.16f, h * 0.16f),
            size = Size(w * 0.68f, h * 0.68f),
            style = Stroke(stroke, cap = cap),
        )
        drawArc(
            color = color,
            startAngle = 80f,
            sweepAngle = 210f,
            useCenter = false,
            topLeft = Offset(w * 0.40f, h * 0.18f),
            size = Size(w * 0.44f, h * 0.50f),
            style = Stroke(stroke, cap = cap),
        )
    }
}

/** 手把輪廓（接手把引導卡）。不畫四顆面鍵符號，避免像 Sony 的標誌（05 §6）。 */
@Composable
internal fun GamepadIcon(color: Color, size: Dp = RemotePadDimens.iconCard, modifier: Modifier = Modifier) {
    LineIcon(color, size, modifier) { stroke, cap ->
        drawGamepad(color, stroke, cap, Offset.Zero, this.size.width)
    }
}

/** 手把輪廓的繪製，示意圖也會用到。[origin] 是左上角，[width] 是整體寬。 */
internal fun DrawScope.drawGamepad(
    color: Color,
    stroke: Float,
    cap: androidx.compose.ui.graphics.StrokeCap,
    origin: Offset,
    width: Float,
) {
    val w = width
    val h = width * 0.62f
    val x = origin.x
    val y = origin.y
    val body = Path().apply {
        moveTo(x + w * 0.22f, y + h * 0.12f)
        lineTo(x + w * 0.78f, y + h * 0.12f)
        quadraticTo(x + w * 0.98f, y + h * 0.14f, x + w * 0.96f, y + h * 0.70f)
        quadraticTo(x + w * 0.94f, y + h * 0.98f, x + w * 0.76f, y + h * 0.86f)
        lineTo(x + w * 0.64f, y + h * 0.70f)
        lineTo(x + w * 0.36f, y + h * 0.70f)
        lineTo(x + w * 0.24f, y + h * 0.86f)
        quadraticTo(x + w * 0.06f, y + h * 0.98f, x + w * 0.04f, y + h * 0.70f)
        quadraticTo(x + w * 0.02f, y + h * 0.14f, x + w * 0.22f, y + h * 0.12f)
        close()
    }
    drawPath(body, color, style = Stroke(stroke, cap = cap))
    // 左邊十字鍵、右邊一顆圓：只是「這是手把」的暗示
    drawLine(color, Offset(x + w * 0.22f, y + h * 0.40f), Offset(x + w * 0.34f, y + h * 0.40f), stroke, cap)
    drawLine(color, Offset(x + w * 0.28f, y + h * 0.30f), Offset(x + w * 0.28f, y + h * 0.50f), stroke, cap)
    drawCircle(color, radius = w * 0.05f, center = Offset(x + w * 0.72f, y + h * 0.40f), style = Stroke(stroke))
}
