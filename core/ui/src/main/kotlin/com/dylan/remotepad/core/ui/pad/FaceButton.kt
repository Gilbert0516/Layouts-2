package com.dylan.remotepad.core.ui.pad

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewParameter
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.dylan.remotepad.core.ui.preview.PreviewContainer
import com.dylan.remotepad.core.ui.preview.ThemeProvider
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.UiTheme
import com.dylan.remotepad.core.ui.theme.circleGlow

/**
 * 手柄面鍵（05 §6、§3.1 `pad*` token）。只管外觀：不處理觸控輸入。
 *
 * @param pressed 由 core-input 的狀態機驅動。
 * @param contentDescription TalkBack 用的按鍵名，不翻譯（04 §5.1）。
 */
@Composable
fun FaceButton(
    symbol: PadSymbol,
    pressed: Boolean,
    modifier: Modifier = Modifier,
    size: Dp = RemotePadDimens.faceButton,
    contentDescription: String? = null,
) {
    val colors = RemotePadTheme.colors
    val shapes = RemotePadTheme.shapes
    val motion = RemotePadTheme.motion

    val fill by animateColorAsState(
        targetValue = if (pressed) colors.padPressed else colors.padFill,
        animationSpec = tween(
            durationMillis = if (pressed) motion.padPressInMillis else motion.padPressOutMillis,
            easing = motion.pressEasing,
        ),
        label = "faceButtonFill",
    )
    val symbolColor = if (pressed) colors.onPrimary else colors.text

    Canvas(
        modifier = modifier
            .size(size)
            .circleGlow(
                color = colors.glow,
                radius = 18.dp,
                enabled = colors.hasGlow && pressed,
            )
            .semantics {
                if (contentDescription != null) this.contentDescription = contentDescription
            },
    ) {
        val stroke = shapes.padStrokeWidth.toPx()
        val radius = (this.size.minDimension - stroke) / 2f
        val center = Offset(this.size.width / 2f, this.size.height / 2f)
        drawCircle(fill, radius = radius, center = center)
        drawCircle(colors.padStroke, radius = radius, center = center, style = Stroke(stroke))
        drawPadSymbol(
            symbol = symbol,
            color = symbolColor,
            strokeWidth = shapes.iconStroke.toPx(),
            cap = shapes.iconCap,
            gap = shapes.padSymbolGap,
        )
    }
}

@Preview(name = "FaceButton", showBackground = true)
@Composable
private fun FaceButtonPreview(@PreviewParameter(ThemeProvider::class) theme: UiTheme) {
    PreviewContainer(theme) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            FaceButton(PadSymbol.PYRAMID, pressed = false, contentDescription = "Triangle")
            FaceButton(PadSymbol.MOON, pressed = false, contentDescription = "Circle")
            FaceButton(PadSymbol.CROSS, pressed = true, contentDescription = "Cross")
            FaceButton(PadSymbol.BOX, pressed = false, contentDescription = "Square")
        }
    }
}
