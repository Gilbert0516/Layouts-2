package com.dylan.remotepad.feature.tv.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.tv.material3.Border
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.Text
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.displayCase
import com.dylan.remotepad.core.ui.theme.glow
import com.dylan.remotepad.core.ui.theme.localized

/**
 * TV 按鈕（05 §7 按鈕、§8.1 焦點）。包 tv-material 的 [Button]，外觀全部取主題 token。
 *
 * - [primary]：主色填底，一屏只放一顆（例如空狀態的「新增主機」）。
 * - 其他：浮起面板底加一般描邊，等同手機的次級按鈕。
 *
 * 焦點一律 2dp 描邊、不縮放；Hud 另外加 glow。停用時整顆 38% 透明度（05 §8.1）。
 */
@Composable
fun TvButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    primary: Boolean = false,
) {
    val colors = RemotePadTheme.colors
    val shapes = RemotePadTheme.shapes
    val shape = shapes.small
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()

    val container = if (primary) colors.primary else colors.surfaceElevated
    val content = if (primary) colors.onPrimary else colors.text
    val restBorder = if (primary) {
        Border.None
    } else {
        Border(border = BorderStroke(shapes.border, colors.outline), shape = shape)
    }
    val focusBorder = Border(
        border = BorderStroke(shapes.focusWidth, tvFocusColor()),
        shape = shape,
    )

    Button(
        onClick = onClick,
        modifier = modifier.glow(
            color = colors.glow,
            shape = shape,
            enabled = colors.hasGlow && enabled && (focused || primary),
        ),
        enabled = enabled,
        scale = ButtonDefaults.scale(scale = 1f, focusedScale = 1f, pressedScale = 1f),
        shape = ButtonDefaults.shape(shape = shape),
        colors = ButtonDefaults.colors(
            containerColor = container,
            contentColor = content,
            focusedContainerColor = container,
            focusedContentColor = content,
            pressedContainerColor = container,
            pressedContentColor = content,
            disabledContainerColor = container.copy(alpha = DISABLED_ALPHA),
            disabledContentColor = content.copy(alpha = DISABLED_ALPHA),
        ),
        border = ButtonDefaults.border(
            border = restBorder,
            focusedBorder = focusBorder,
            pressedBorder = focusBorder,
            disabledBorder = restBorder,
            focusedDisabledBorder = focusBorder,
        ),
        interactionSource = source,
    ) {
        // 顏色不傳：tv-material 的 Button 會依狀態提供 LocalContentColor，tv 的 Text 直接讀它
        Text(
            text = displayCase(text),
            style = RemotePadTheme.type.button.localized(),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private const val DISABLED_ALPHA = 0.38f
