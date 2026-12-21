package com.dylan.remotepad.core.ui.pad

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewParameter
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.dylan.remotepad.core.ui.preview.PreviewContainer
import com.dylan.remotepad.core.ui.preview.ThemeProvider
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.UiTheme

/** 方向鍵的四個方向。 */
enum class PadDirection { UP, DOWN, LEFT, RIGHT }

/**
 * 方向鍵（D-Pad）。只管外觀，按下狀態由外部傳入。
 *
 * @param pressedDirections 目前按下的方向，可同時兩個（斜向）。
 */
@Composable
fun DPad(
    pressedDirections: Set<PadDirection>,
    modifier: Modifier = Modifier,
    size: Dp = RemotePadDimens.dpad,
) {
    val colors = RemotePadTheme.colors
    val shapes = RemotePadTheme.shapes

    Canvas(modifier = modifier.size(size)) {
        val stroke = shapes.padStrokeWidth.toPx()
        val arm = this.size.minDimension / 3f
        val cx = this.size.width / 2f
        val cy = this.size.height / 2f

        PadDirection.entries.forEach { direction ->
            val rect = armRect(direction, cx, cy, arm)
            val pressed = direction in pressedDirections
            drawArm(
                rect = rect,
                fill = if (pressed) colors.padPressed else colors.padFill,
                strokeColor = colors.padStroke,
                strokeWidth = stroke,
            )
            drawArrow(
                direction = direction,
                rect = rect,
                color = if (pressed) colors.onPrimary else colors.text,
                strokeWidth = shapes.iconStroke.toPx(),
                cap = shapes.iconCap,
            )
        }
        // 中央方塊
        drawRect(
            color = colors.padFill,
            topLeft = Offset(cx - arm / 2f, cy - arm / 2f),
            size = androidx.compose.ui.geometry.Size(arm, arm),
        )
    }
}

private fun armRect(direction: PadDirection, cx: Float, cy: Float, arm: Float): Rect {
    val half = arm / 2f
    return when (direction) {
        PadDirection.UP -> Rect(cx - half, cy - half - arm, cx + half, cy + half)
        PadDirection.DOWN -> Rect(cx - half, cy - half, cx + half, cy + half + arm)
        PadDirection.LEFT -> Rect(cx - half - arm, cy - half, cx + half, cy + half)
        PadDirection.RIGHT -> Rect(cx - half, cy - half, cx + half + arm, cy + half)
    }
}

private fun DrawScope.drawArm(
    rect: Rect,
    fill: Color,
    strokeColor: Color,
    strokeWidth: Float,
) {
    drawRect(fill, topLeft = rect.topLeft, size = rect.size)
    drawRect(strokeColor, topLeft = rect.topLeft, size = rect.size, style = Stroke(strokeWidth))
}

private fun DrawScope.drawArrow(
    direction: PadDirection,
    rect: Rect,
    color: Color,
    strokeWidth: Float,
    cap: androidx.compose.ui.graphics.StrokeCap,
) {
    val tipInset = rect.minDimension * 0.22f
    val wing = rect.minDimension * 0.16f
    val path = Path()
    when (direction) {
        PadDirection.UP -> {
            val y = rect.top + tipInset
            val cx = rect.center.x
            path.moveTo(cx - wing, y + wing)
            path.lineTo(cx, y)
            path.lineTo(cx + wing, y + wing)
        }

        PadDirection.DOWN -> {
            val y = rect.bottom - tipInset
            val cx = rect.center.x
            path.moveTo(cx - wing, y - wing)
            path.lineTo(cx, y)
            path.lineTo(cx + wing, y - wing)
        }

        PadDirection.LEFT -> {
            val x = rect.left + tipInset
            val cy = rect.center.y
            path.moveTo(x + wing, cy - wing)
            path.lineTo(x, cy)
            path.lineTo(x + wing, cy + wing)
        }

        PadDirection.RIGHT -> {
            val x = rect.right - tipInset
            val cy = rect.center.y
            path.moveTo(x - wing, cy - wing)
            path.lineTo(x, cy)
            path.lineTo(x - wing, cy + wing)
        }
    }
    drawPath(path, color, style = Stroke(width = strokeWidth, cap = cap))
}

@Preview(name = "DPad", showBackground = true)
@Composable
private fun DPadPreview(@PreviewParameter(ThemeProvider::class) theme: UiTheme) {
    PreviewContainer(theme) {
        androidx.compose.foundation.layout.Row(
            horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(16.dp),
        ) {
            DPad(pressedDirections = emptySet())
            DPad(pressedDirections = setOf(PadDirection.UP, PadDirection.RIGHT))
        }
    }
}
