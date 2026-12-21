package com.dylan.remotepad.core.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewParameter
import androidx.compose.ui.unit.dp
import com.dylan.remotepad.core.ui.preview.PreviewContainer
import com.dylan.remotepad.core.ui.preview.ThemeProvider
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.UiTheme
import com.dylan.remotepad.core.ui.theme.carbonTexture
import com.dylan.remotepad.core.ui.theme.diagonalHatch
import com.dylan.remotepad.core.ui.theme.displayCase
import com.dylan.remotepad.core.ui.theme.glow
import com.dylan.remotepad.core.ui.theme.localized

/** 大動作按鈕的兩種強度（05 §7）。 */
enum class BigActionStyle { PRIMARY, SECONDARY }

/**
 * 大動作按鈕：圖示 34dp + 標題 + 一行副標，高 92dp（05 §7）。
 * 控制器按鈕為主色，串流為次級並帶 Pro 標籤。
 *
 * @param trailing 右側插槽，串流按鈕在此放 [ProTag]。
 */
@Composable
fun BigActionButton(
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    style: BigActionStyle = BigActionStyle.PRIMARY,
    enabled: Boolean = true,
    icon: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val colors = RemotePadTheme.colors
    val shapes = RemotePadTheme.shapes
    val motion = RemotePadTheme.motion
    val interaction = rememberInteractionSource()
    val state = rememberRpInteraction(interaction)
    val isPrimary = style == BigActionStyle.PRIMARY

    val baseFill = if (isPrimary) colors.primary else colors.surface
    val fill by animateColorAsState(
        pressedFill(baseFill, state.pressed),
        tween(motion.pressMillis, easing = motion.pressEasing),
        label = "bigActionFill",
    )
    val contentColor = if (isPrimary) colors.onPrimary else colors.text
    val subtitleColor = if (isPrimary) colors.onPrimary.copy(alpha = 0.8f) else colors.textMuted
    val focusColor = if (colors.hasAccent) colors.accent else colors.primaryBright

    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = RemotePadDimens.bigActionHeight)
            .glow(
                color = colors.glow,
                shape = shapes.panel,
                radius = if (state.pressed || state.focused) 26.dp else 18.dp,
                enabled = colors.hasGlow && isPrimary && enabled,
            )
            .background(fill, shapes.panel)
            .clip(shapes.panel)
            .then(if (!isPrimary) Modifier.carbonTexture() else Modifier)
            .then(
                if (isPrimary && colors.hasGlow) {
                    Modifier.diagonalHatch(colors.onPrimary.copy(alpha = 0.12f), 1.dp)
                } else {
                    Modifier
                }
            )
            .then(
                when {
                    state.focused -> Modifier.border(shapes.focusWidth, focusColor, shapes.panel)
                    !isPrimary -> Modifier.border(shapes.hairline, colors.outline, shapes.panel)
                    else -> Modifier
                }
            )
            .rpClickable(interaction, enabled = enabled, onClick = onClick)
            .padding(RemotePadDimens.cardPadding)
            .alpha(contentAlpha(enabled)),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(RemotePadDimens.cardPadding),
    ) {
        Box(Modifier.size(RemotePadDimens.iconLarge), contentAlignment = Alignment.Center) {
            if (icon != null) icon() else RpPlaceholderIcon(
                color = contentColor,
                size = RemotePadDimens.iconLarge,
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = displayCase(title),
                style = RemotePadTheme.type.title.localized(),
                color = contentColor,
            )
            Text(
                text = displayCase(subtitle),
                style = RemotePadTheme.type.label.localized(),
                color = subtitleColor,
            )
        }
        if (trailing != null) {
            Spacer(Modifier.size(4.dp))
            trailing()
        }
    }
}

@Preview(name = "BigActionButton", showBackground = true)
@Composable
private fun BigActionButtonPreview(@PreviewParameter(ThemeProvider::class) theme: UiTheme) {
    PreviewContainer(theme) {
        BigActionButton(
            title = "Controller",
            subtitle = "Use this phone as a pad",
            onClick = {},
        )
        BigActionButton(
            title = "Stream",
            subtitle = "Play on this screen",
            onClick = {},
            style = BigActionStyle.SECONDARY,
            trailing = { ProTag() },
        )
    }
}
