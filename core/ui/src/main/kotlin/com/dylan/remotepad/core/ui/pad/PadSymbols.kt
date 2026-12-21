package com.dylan.remotepad.core.ui.pad

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 四顆面鍵的符號。全部以幾何線條自繪，不使用任何第三方圖形資產（05 §6、TRADEMARK.md）。
 *
 * 造型規則只有一條：**每個形狀都在自己的轉折點斷開**。三角斷三個頂點、方框斷四個角、
 * 交叉斷中心交點；圓沒有轉折點，所以留一道缺口，呼應 app icon 的開口圓環。
 * 斷口大小走 `padSymbolGap` token，單位是線寬的倍數——綁線寬而不是綁符號尺寸，
 * 斷口的視覺節奏才能在 48dp 到 96dp 之間保持一致（綁尺寸會小的過碎、大的過誇張）。
 * 另外補上線端半徑，讓 Round 與 Square cap 的視覺斷口一致。
 */
enum class PadSymbol {
    /** 交叉線 */
    CROSS,

    /** 圓 */
    MOON,

    /** 方框 */
    BOX,

    /** 三角 */
    PYRAMID,
}

/**
 * 在圓鍵中央畫符號。
 *
 * @param fraction 符號佔按鍵直徑的比例。
 * @param gap 轉折點斷口，單位是線寬的倍數。視覺斷口寬度為 `2 * strokeWidth * gap`。
 */
internal fun DrawScope.drawPadSymbol(
    symbol: PadSymbol,
    color: Color,
    strokeWidth: Float,
    cap: StrokeCap,
    fraction: Float = 0.42f,
    gap: Float = 1.2f,
) {
    val cx = size.width / 2f
    val cy = size.height / 2f
    val r = minOf(size.width, size.height) / 2f * fraction

    // 沿邊要收掉的長度：斷口本身的一半，加上線端外擴的半徑。
    // 補上 strokeWidth / 2 之後，Round 與 Square cap 畫出來的斷口一樣寬。
    val trim = strokeWidth * gap + strokeWidth / 2f

    when (symbol) {
        PadSymbol.CROSS -> {
            // 四條短斜筆，中心交點留空。
            val unit = 1f / sqrt(2f)
            for (sx in intArrayOf(-1, 1)) {
                for (sy in intArrayOf(-1, 1)) {
                    val dx = sx * unit
                    val dy = sy * unit
                    drawOpenEdge(
                        from = Offset(cx + dx * trim, cy + dy * trim),
                        to = Offset(cx + sx * r, cy + sy * r),
                        color = color,
                        strokeWidth = strokeWidth,
                        cap = cap,
                        trimStart = 0f,
                        trimEnd = 0f,
                    )
                }
            }
        }

        PadSymbol.MOON -> {
            // 單一缺口的開口環，缺口置於右下 45°。
            val gapDegrees = Math.toDegrees((2f * trim / r).toDouble()).toFloat()
            drawArc(
                color = color,
                startAngle = GAP_CENTER_DEGREES + gapDegrees / 2f,
                sweepAngle = 360f - gapDegrees,
                useCenter = false,
                topLeft = Offset(cx - r, cy - r),
                size = Size(r * 2f, r * 2f),
                style = Stroke(width = strokeWidth, cap = cap),
            )
        }

        PadSymbol.BOX -> {
            // 四段邊，四個角斷開。
            val tl = Offset(cx - r, cy - r)
            val tr = Offset(cx + r, cy - r)
            val br = Offset(cx + r, cy + r)
            val bl = Offset(cx - r, cy + r)
            for ((from, to) in listOf(tl to tr, tr to br, br to bl, bl to tl)) {
                drawOpenEdge(from, to, color, strokeWidth, cap, trim, trim)
            }
        }

        PadSymbol.PYRAMID -> {
            // 三段邊，三個頂點斷開。比例沿用舊版，換成 D-pad 箭頭不會混淆的閉合輪廓。
            val apex = Offset(cx, cy - r * 1.1f)
            val right = Offset(cx + r, cy + r * 0.75f)
            val left = Offset(cx - r, cy + r * 0.75f)
            for ((from, to) in listOf(apex to right, right to left, left to apex)) {
                drawOpenEdge(from, to, color, strokeWidth, cap, trim, trim)
            }
        }
    }
}

/** 圓形缺口的中心角度：0° 是三點鐘方向，順時針為正。 */
private const val GAP_CENTER_DEGREES = 45f

/**
 * 畫一段兩端各收掉一截的直線。收完之後若長度不足就整段不畫，
 * 避免小尺寸下線端外擴反而把斷口填成一個點。
 */
private fun DrawScope.drawOpenEdge(
    from: Offset,
    to: Offset,
    color: Color,
    strokeWidth: Float,
    cap: StrokeCap,
    trimStart: Float,
    trimEnd: Float,
) {
    val length = hypot(to.x - from.x, to.y - from.y)
    if (length <= trimStart + trimEnd + strokeWidth) return
    val angle = atan2((to.y - from.y).toDouble(), (to.x - from.x).toDouble())
    val dx = cos(angle).toFloat()
    val dy = sin(angle).toFloat()
    drawLine(
        color = color,
        start = Offset(from.x + dx * trimStart, from.y + dy * trimStart),
        end = Offset(to.x - dx * trimEnd, to.y - dy * trimEnd),
        strokeWidth = strokeWidth,
        cap = cap,
    )
}
