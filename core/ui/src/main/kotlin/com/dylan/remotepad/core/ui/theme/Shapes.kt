package com.dylan.remotepad.core.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection

/**
 * 對角切角（左上、右下）。RTL 時鏡射成右上、左下（05 §5.1）。
 *
 * 一律以 [Path] 產生 [Outline.Generic]，不使用 RoundedCornerShape。
 * 註：`GenericShape` 的 builder 拿不到 [Density]，切角是 dp，因此直接實作 [Shape]。
 */
@Immutable
data class ChamferShape(val cut: Dp) : Shape {
    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Outline {
        val c = with(density) { cut.toPx() }
            .coerceAtMost(minOf(size.width, size.height) / 2f)
            .coerceAtLeast(0f)
        val w = size.width
        val h = size.height
        val path = Path().apply {
            if (layoutDirection == LayoutDirection.Ltr) {
                moveTo(c, 0f)
                lineTo(w, 0f)
                lineTo(w, h - c)
                lineTo(w - c, h)
                lineTo(0f, h)
                lineTo(0f, c)
            } else {
                moveTo(0f, 0f)
                lineTo(w - c, 0f)
                lineTo(w, c)
                lineTo(w, h)
                lineTo(c, h)
                lineTo(0f, h - c)
            }
            close()
        }
        return Outline.Generic(path)
    }
}

/**
 * 單邊切角，切在「行尾方向的上角」：LTR 為右上，RTL 為左上（05 §5.1）。
 */
@Immutable
data class CornerCutShape(val topEnd: Dp) : Shape {
    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Outline {
        val c = with(density) { topEnd.toPx() }
            .coerceAtMost(minOf(size.width, size.height))
            .coerceAtLeast(0f)
        val w = size.width
        val h = size.height
        val path = Path().apply {
            if (layoutDirection == LayoutDirection.Ltr) {
                moveTo(0f, 0f)
                lineTo(w - c, 0f)
                lineTo(w, c)
                lineTo(w, h)
                lineTo(0f, h)
            } else {
                moveTo(c, 0f)
                lineTo(w, 0f)
                lineTo(w, h)
                lineTo(0f, h)
                lineTo(0f, c)
            }
            close()
        }
        return Outline.Generic(path)
    }
}

/** 直角矩形。命名上與其他切角形狀對齊。 */
val SquareShape: Shape = RectangleShape
