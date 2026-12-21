package com.dylan.remotepad.core.ui.pad

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import com.dylan.remotepad.core.ui.theme.glow
import com.dylan.remotepad.core.ui.theme.localized

/**
 * 肩鍵 L1／L2／R1／R2（05 §6：96 × 34dp，`padShoulder` 形狀）。只管外觀。
 *
 * @param label 按鍵名，不翻譯（04 §5.1）。
 */
@Composable
fun ShoulderButton(
    label: String,
    pressed: Boolean,
    modifier: Modifier = Modifier,
    width: Dp = RemotePadDimens.shoulderWidth,
    height: Dp = RemotePadDimens.shoulderHeight,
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
        label = "shoulderFill",
    )

    Box(
        modifier = modifier
            .size(width, height)
            .glow(
                color = colors.glow,
                shape = shapes.padShoulder,
                radius = 16.dp,
                enabled = colors.hasGlow && pressed,
            )
            .background(fill, shapes.padShoulder)
            .border(shapes.padStrokeWidth, colors.padStroke, shapes.padShoulder)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = RemotePadTheme.type.button.localized(),
            color = if (pressed) colors.onPrimary else colors.text,
        )
    }
}

@Preview(name = "ShoulderButton", showBackground = true)
@Composable
private fun ShoulderButtonPreview(@PreviewParameter(ThemeProvider::class) theme: UiTheme) {
    PreviewContainer(theme) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            ShoulderButton(label = "L1", pressed = false)
            ShoulderButton(label = "R1", pressed = true)
        }
    }
}
