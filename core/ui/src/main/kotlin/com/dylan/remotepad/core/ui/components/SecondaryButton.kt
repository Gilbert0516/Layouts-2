package com.dylan.remotepad.core.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewParameter
import androidx.compose.ui.unit.dp
import com.dylan.remotepad.core.ui.preview.PreviewContainer
import com.dylan.remotepad.core.ui.preview.ThemeProvider
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.UiTheme
import com.dylan.remotepad.core.ui.theme.displayCase
import com.dylan.remotepad.core.ui.theme.glow
import com.dylan.remotepad.core.ui.theme.localized

/**
 * 次級按鈕（05 §5.2）：無填色，Hud 1dp、Mecha 2dp `outline` 描邊。
 */
@Composable
fun SecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    leading: (@Composable () -> Unit)? = null,
) {
    val colors = RemotePadTheme.colors
    val shapes = RemotePadTheme.shapes
    val motion = RemotePadTheme.motion
    val interaction = rememberInteractionSource()
    val state = rememberRpInteraction(interaction)

    val fill by animateColorAsState(
        if (state.pressed) colors.surfaceElevated else colors.surface,
        tween(motion.pressMillis, easing = motion.pressEasing),
        label = "secondaryButtonFill",
    )
    val borderColor = when {
        state.focused -> if (colors.hasAccent) colors.accent else colors.primaryBright
        else -> colors.outline
    }

    Row(
        modifier = modifier
            .defaultMinSize(minHeight = RemotePadDimens.smallButtonHeight)
            .background(fill, shapes.small)
            .border(
                width = if (state.focused) shapes.focusWidth else shapes.border,
                color = borderColor,
                shape = shapes.small,
            )
            .rpClickable(interaction, enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .alpha(contentAlpha(enabled)),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        leading?.invoke()
        Text(
            text = displayCase(text),
            style = RemotePadTheme.type.button.localized(),
            color = colors.text,
            textAlign = TextAlign.Center,
        )
    }
}

/** 純文字按鈕（提示條、「還原購買」等）。 */
@Composable
fun TextActionButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val colors = RemotePadTheme.colors
    val interaction = rememberInteractionSource()
    val state = rememberRpInteraction(interaction)
    Text(
        text = displayCase(text),
        style = RemotePadTheme.type.button.localized(),
        color = if (state.pressed) colors.text else colors.primaryBright,
        modifier = modifier
            .rpClickable(interaction, enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp)
            .alpha(contentAlpha(enabled)),
    )
}

@Preview(name = "SecondaryButton", showBackground = true)
@Composable
private fun SecondaryButtonPreview(@PreviewParameter(ThemeProvider::class) theme: UiTheme) {
    PreviewContainer(theme) {
        SecondaryButton(text = "How to fix", onClick = {})
        SecondaryButton(text = "Disabled", onClick = {}, enabled = false)
        TextActionButton(text = "Restore purchase", onClick = {})
    }
}
