package com.dylan.remotepad.core.ui.pad

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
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
import kotlin.math.hypot

/**
 * 搖桿（05 §3.1 `padStick*` token）：外環 + 搖桿頭。只管外觀，不處理觸控。
 *
 * @param offset 搖桿位移，x／y 皆為 -1f..1f；由 core-input 提供。
 * @param pressed L3／R3 按下。
 */
@Composable
fun Stick(
    offset: Offset,
    pressed: Boolean,
    modifier: Modifier = Modifier,
    size: Dp = RemotePadDimens.stickRing,
    knobSize: Dp = RemotePadDimens.stickKnob,
    contentDescription: String? = null,
) {
    val colors = RemotePadTheme.colors
    val shapes = RemotePadTheme.shapes
    val motion = RemotePadTheme.motion

    val knobFill by animateColorAsState(
        targetValue = if (pressed) colors.padPressed else colors.padStickKnobFill,
        animationSpec = tween(
            durationMillis = if (pressed) motion.padPressInMillis else motion.padPressOutMillis,
            easing = motion.pressEasing,
        ),
        label = "stickKnobFill",
    )

    Canvas(
        modifier = modifier
            .size(size)
            .circleGlow(
                color = colors.glow,
                radius = 20.dp,
                enabled = colors.hasGlow && pressed,
            )
            .semantics {
                if (contentDescription != null) this.contentDescription = contentDescription
            },
    ) {
        val ringStroke = shapes.padStrokeWidth.toPx()
        val outerRadius = (this.size.minDimension - ringStroke) / 2f
        val center = Offset(this.size.width / 2f, this.size.height / 2f)
        val knobRadius = knobSize.toPx() / 2f
        val travel = (outerRadius - knobRadius).coerceAtLeast(0f)

        // 底：外環
        drawCircle(colors.padFill, radius = outerRadius, center = center)
        drawCircle(
            colors.padStickRing,
            radius = outerRadius,
            center = center,
            style = Stroke(ringStroke),
        )

        // 位移夾在單位圓內，避免對角線超出外環
        val magnitude = hypot(offset.x, offset.y)
        val scale = if (magnitude > 1f) 1f / magnitude else 1f
        val knobCenter = Offset(
            center.x + offset.x * scale * travel,
            center.y + offset.y * scale * travel,
        )
        drawCircle(knobFill, radius = knobRadius, center = knobCenter)
        drawCircle(
            colors.padStickKnobStroke,
            radius = knobRadius,
            center = knobCenter,
            style = Stroke(ringStroke),
        )
    }
}

@Preview(name = "Stick", showBackground = true)
@Composable
private fun StickPreview(@PreviewParameter(ThemeProvider::class) theme: UiTheme) {
    PreviewContainer(theme) {
        androidx.compose.foundation.layout.Row(
            horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(16.dp),
        ) {
            Stick(offset = Offset.Zero, pressed = false, contentDescription = "L3")
            Stick(offset = Offset(0.7f, -0.5f), pressed = true, contentDescription = "R3")
        }
    }
}
