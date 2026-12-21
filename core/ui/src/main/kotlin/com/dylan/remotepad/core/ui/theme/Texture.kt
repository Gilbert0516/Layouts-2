package com.dylan.remotepad.core.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection

/**
 * 背景格線（Hud）。只畫在頁面底，面板上不畫（05 §5.4）。
 * 主題沒有格線時是 no-op。
 */
fun Modifier.gridTexture(): Modifier = composed {
    val texture = RemotePadTheme.texture
    if (!texture.gridEnabled) this else gridTexture(
        cell = texture.gridCell,
        lineWidth = texture.gridLineWidth,
        color = texture.gridColor,
    )
}

/** 指定參數的格線，供預覽與自訂用。 */
fun Modifier.gridTexture(cell: Dp, lineWidth: Dp, color: Color): Modifier = drawBehind {
    val step = cell.toPx()
    if (step <= 0f) return@drawBehind
    val stroke = lineWidth.toPx()
    var x = 0f
    while (x <= size.width) {
        drawLine(color, Offset(x, 0f), Offset(x, size.height), strokeWidth = stroke)
        x += step
    }
    var y = 0f
    while (y <= size.height) {
        drawLine(color, Offset(0f, y), Offset(size.width, y), strokeWidth = stroke)
        y += step
    }
}

/**
 * 碳纖維紋理（Mecha）。只畫在面板上（05 §5.4）：8dp 棋盤，兩層 45° 對角線。
 * 主題沒有碳纖時是 no-op。
 */
fun Modifier.carbonTexture(): Modifier = composed {
    val texture = RemotePadTheme.texture
    if (!texture.carbonEnabled) this else carbonTexture(
        cell = texture.carbonCell,
        color = texture.carbonColor,
    )
}

/** 指定參數的碳纖紋理，供預覽與自訂用。 */
fun Modifier.carbonTexture(cell: Dp, color: Color): Modifier = drawBehind {
    val step = cell.toPx()
    if (step <= 0f) return@drawBehind
    val stroke = step / 8f
    val span = size.width + size.height
    // 兩層 45° 對角線交錯成棋盤感
    clipRect {
        var d = -size.height
        while (d <= span) {
            drawLine(color, Offset(d, 0f), Offset(d + size.height, size.height), strokeWidth = stroke)
            d += step
        }
        d = -size.height
        while (d <= span) {
            drawLine(color, Offset(d, size.height), Offset(d + size.height, 0f), strokeWidth = stroke)
            d += step
        }
    }
}

/**
 * 黑黃警示條（Mecha）。裝飾用，每頁最多一處（05 §5.4）：45° 斜線交錯。
 * RTL 時斜線方向鏡射。
 */
fun Modifier.hazardStripe(): Modifier = composed {
    val texture = RemotePadTheme.texture
    if (!texture.hazardEnabled) this else hazardStripe(
        band = texture.hazardBand,
        color = texture.hazardColor,
        background = texture.hazardBackground,
    )
}

/** 指定參數的警示條，供預覽與自訂用。 */
fun Modifier.hazardStripe(band: Dp, color: Color, background: Color): Modifier = drawBehind {
    drawRect(background)
    val step = band.toPx() * 2f
    if (step <= 0f) return@drawBehind
    val stroke = band.toPx()
    val mirrored = layoutDirection == LayoutDirection.Rtl
    clipRect {
        var d = -size.height
        while (d <= size.width + size.height) {
            val start = if (mirrored) Offset(d + size.height, 0f) else Offset(d, 0f)
            val end = if (mirrored) Offset(d, size.height) else Offset(d + size.height, size.height)
            drawLine(color, start, end, strokeWidth = stroke)
            d += step
        }
    }
}

/**
 * 頁面頂部的天空漸層帶（Sunset）。畫在背景之上、內容之下，往下化進背景色。
 * 主題沒有天空時是 no-op。
 */
fun Modifier.skyGradient(): Modifier = composed {
    val texture = RemotePadTheme.texture
    if (!texture.skyEnabled) this else skyGradient(
        height = texture.skyHeight,
        top = texture.skyTop,
        mid = texture.skyMid,
        bottom = texture.skyBottom,
    )
}

/** 指定參數的天空漸層帶，供預覽與自訂用。 */
fun Modifier.skyGradient(height: Dp, top: Color, mid: Color, bottom: Color): Modifier = drawBehind {
    val bandHeight = minOf(height.toPx(), size.height)
    if (bandHeight <= 0f) return@drawBehind
    drawRect(
        brush = Brush.verticalGradient(
            colorStops = arrayOf(0f to top, 0.55f to mid, 1f to bottom),
            startY = 0f,
            endY = bandHeight,
        ),
        size = Size(size.width, bandHeight),
    )
}

/** 大按鈕右側的 45° 細條紋（Hud 主色按鈕，05 §7）。 */
@Composable
fun Modifier.diagonalHatch(color: Color, band: Dp, widthFraction: Float = 0.28f): Modifier =
    drawBehind {
        val step = band.toPx() * 3f
        if (step <= 0f) return@drawBehind
        val stroke = band.toPx()
        val startX = size.width * (1f - widthFraction)
        clipRect {
            var d = startX
            while (d <= size.width + size.height) {
                drawLine(
                    color,
                    Offset(d, size.height),
                    Offset(d + size.height, 0f),
                    strokeWidth = stroke,
                )
                d += step
            }
        }
    }
