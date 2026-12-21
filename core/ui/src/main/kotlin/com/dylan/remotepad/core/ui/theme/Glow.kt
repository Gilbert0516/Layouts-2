package com.dylan.remotepad.core.ui.theme

import android.graphics.BlurMaskFilter
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 在元素背後畫一圈模糊光暈（05 §5.3）。
 *
 * 不使用 elevation／shadow：以 [BlurMaskFilter] 畫同形狀的模糊底。
 * 只有 Hud 主題會用到；Mecha 的 glow 為透明，傳進來時直接跳過。
 * 註：硬體加速畫布上的 mask filter 需要 API 28 以上；更低版本會退化成無模糊的實心底，
 * 因此低版本以 alpha 折半避免看起來像色塊。
 */
fun Modifier.glow(
    color: Color,
    shape: Shape,
    radius: Dp = 18.dp,
    enabled: Boolean = true,
): Modifier {
    if (!enabled || color == Color.Unspecified || color.alpha <= 0.001f) return this
    return drawBehind {
        val outline = shape.createOutline(size, layoutDirection, this)
        val paint = Paint()
        val frameworkPaint = paint.asFrameworkPaint()
        val hardwareBlurSupported = android.os.Build.VERSION.SDK_INT >= 28
        frameworkPaint.color =
            (if (hardwareBlurSupported) color else color.copy(alpha = color.alpha * 0.5f)).toArgb()
        frameworkPaint.maskFilter = BlurMaskFilter(radius.toPx(), BlurMaskFilter.Blur.NORMAL)
        drawIntoCanvas { canvas ->
            when (outline) {
                is Outline.Generic -> canvas.nativeCanvas.drawPath(
                    outline.path.asAndroidPath(),
                    frameworkPaint,
                )

                is Outline.Rectangle -> canvas.nativeCanvas.drawRect(
                    outline.rect.left,
                    outline.rect.top,
                    outline.rect.right,
                    outline.rect.bottom,
                    frameworkPaint,
                )

                is Outline.Rounded -> {
                    val path = Path().apply { addRoundRect(outline.roundRect) }
                    canvas.nativeCanvas.drawPath(path.asAndroidPath(), frameworkPaint)
                }
            }
        }
    }
}

/** 圓形光暈，給手柄圓鍵與搖桿用。 */
fun Modifier.circleGlow(color: Color, radius: Dp = 18.dp, enabled: Boolean = true): Modifier {
    if (!enabled || color.alpha <= 0.001f) return this
    return drawBehind {
        val paint = Paint()
        val frameworkPaint = paint.asFrameworkPaint()
        val hardwareBlurSupported = android.os.Build.VERSION.SDK_INT >= 28
        frameworkPaint.color =
            (if (hardwareBlurSupported) color else color.copy(alpha = color.alpha * 0.5f)).toArgb()
        frameworkPaint.maskFilter = BlurMaskFilter(radius.toPx(), BlurMaskFilter.Blur.NORMAL)
        drawIntoCanvas { canvas ->
            canvas.nativeCanvas.drawCircle(
                size.width / 2f,
                size.height / 2f,
                minOf(size.width, size.height) / 2f,
                frameworkPaint,
            )
        }
    }
}
