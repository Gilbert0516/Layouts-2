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
 * 主色小按鈕（05 §7「小按鈕」，高 34dp）。
 * Hud 常駐發光、按下亮 8%；Mecha 不發光、按下暗 8%。
 */
@Composable
fun PrimaryButton(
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
        pressedFill(colors.primary, state.pressed),
        tween(motion.pressMillis, easing = motion.pressEasing),
        label = "primaryButtonFill",
    )

    Row(
        modifier = modifier
            .defaultMinSize(minHeight = RemotePadDimens.smallButtonHeight)
            .glow(
                color = colors.glow,
                shape = shapes.small,
                radius = if (state.pressed || state.focused) 22.dp else 14.dp,
                enabled = colors.hasGlow && enabled,
            )
            .background(fill, shapes.small)
            .then(
                if (state.focused) {
                    Modifier.border(shapes.focusWidth, colors.primaryBright, shapes.small)
                } else {
                    Modifier
                }
            )
            .rpClickable(interaction, enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .alpha(contentAlpha(enabled)),
        verticalAlignment = Alignment.CenterVertically,
        // 置中：被 fillMaxWidth 撐寬時（首頁主機卡的主按鈕）文字留在正中，寬度貼內容時沒有差別
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
    ) {
        leading?.invoke()
        Text(
            text = displayCase(text),
            style = RemotePadTheme.type.button.localized(),
            color = colors.onPrimary,
            textAlign = TextAlign.Center,
        )
    }
}

@Preview(name = "PrimaryButton", showBackground = true)
@Composable
private fun PrimaryButtonPreview(@PreviewParameter(ThemeProvider::class) theme: UiTheme) {
    PreviewContainer(theme) {
        PrimaryButton(text = "Wake", onClick = {})
        PrimaryButton(text = "Disabled", onClick = {}, enabled = false)
    }
}
