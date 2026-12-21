package com.dylan.remotepad.feature.tv.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Surface
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.glow

/**
 * 焦點描邊色（05 §8.1）：Hud 用 `primaryBright`，有第二強調色的主題用 `accent`。
 * 與 core-ui 的 HostCard 焦點規則一致，手機接實體手柄時看到的焦點和 TV 上是同一個顏色。
 */
@Composable
@ReadOnlyComposable
fun tvFocusColor(): Color {
    val colors = RemotePadTheme.colors
    return if (colors.hasAccent) colors.accent else colors.primaryBright
}

/**
 * TV 上可聚焦的面板（卡片、清單列的共同底層）。
 *
 * 包 tv-material 的可點擊 Surface：它處理 D-Pad 確認鍵、長按與焦點，
 * 我們只把外觀換成主題 token——焦點時 2dp 描邊、**不縮放**（05 §8.1：切角形狀縮放時邊緣會閃爍），
 * Hud 另外加一圈 glow。glow 用 core-ui 的 [glow] 畫在 Surface 外面，
 * 不用 tv-material 的 Glow：後者是陰影式的 elevation 光暈，和手機上的樣子對不起來。
 *
 * @param selected 目前選中的項目（例如設定裡正在用的主題），平常就用主色描邊標出。
 */
@Composable
fun TvFocusSurface(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    selected: Boolean = false,
    shape: Shape = RemotePadTheme.shapes.panel,
    interactionSource: MutableInteractionSource? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val colors = RemotePadTheme.colors
    val shapes = RemotePadTheme.shapes
    val source = interactionSource ?: remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()

    val restBorder = Border(
        border = BorderStroke(
            width = if (selected) shapes.border else shapes.hairline,
            color = if (selected) colors.primary else colors.outline,
        ),
        shape = shape,
    )
    val focusBorder = Border(
        border = BorderStroke(width = shapes.focusWidth, color = tvFocusColor()),
        shape = shape,
    )
    val restContainer = if (selected) colors.surfaceElevated else colors.surface

    Surface(
        onClick = onClick,
        modifier = modifier.glow(
            color = colors.glow,
            shape = shape,
            enabled = colors.hasGlow && focused && enabled,
        ),
        enabled = enabled,
        shape = ClickableSurfaceDefaults.shape(shape = shape),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = restContainer,
            contentColor = colors.text,
            focusedContainerColor = colors.surfaceElevated,
            focusedContentColor = colors.text,
            pressedContainerColor = colors.surfaceElevated,
            pressedContentColor = colors.text,
            disabledContainerColor = colors.surface,
            disabledContentColor = colors.textMuted,
        ),
        scale = ClickableSurfaceDefaults.scale(scale = 1f, focusedScale = 1f, pressedScale = 1f),
        border = ClickableSurfaceDefaults.border(
            border = restBorder,
            focusedBorder = focusBorder,
            pressedBorder = focusBorder,
            disabledBorder = restBorder,
            focusedDisabledBorder = focusBorder,
        ),
        interactionSource = source,
        content = content,
    )
}
