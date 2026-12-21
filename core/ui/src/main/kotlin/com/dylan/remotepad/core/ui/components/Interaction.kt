package com.dylan.remotepad.core.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.Role
import com.dylan.remotepad.core.ui.theme.RemotePadTheme

/** 互動狀態（05 §8.1）。 */
internal data class RpInteraction(
    val pressed: Boolean,
    val focused: Boolean,
)

/** 收集按下與焦點狀態。 */
@Composable
internal fun rememberRpInteraction(source: MutableInteractionSource): RpInteraction {
    val pressed by source.collectIsPressedAsState()
    val focused by source.collectIsFocusedAsState()
    return RpInteraction(pressed = pressed, focused = focused)
}

/** 建立元件用的 InteractionSource。 */
@Composable
internal fun rememberInteractionSource(): MutableInteractionSource =
    remember { MutableInteractionSource() }

/** 統一的可點擊修飾：關閉 Material 漣漪，按下效果由各元件依主題自繪。 */
internal fun Modifier.rpClickable(
    interactionSource: MutableInteractionSource,
    enabled: Boolean = true,
    role: Role? = Role.Button,
    onClick: (() -> Unit)?,
): Modifier = if (onClick == null) this else clickable(
    interactionSource = interactionSource,
    indication = null,
    enabled = enabled,
    role = role,
    onClick = onClick,
)

/**
 * 按下的填色（05 §8.1）：Hud 亮 8%（疊 onPrimary），Mecha 暗 8%。
 */
@Composable
internal fun pressedFill(base: Color, pressed: Boolean): Color {
    if (!pressed) return base
    val colors = RemotePadTheme.colors
    return if (colors.hasGlow) {
        lerp(base, colors.onPrimary, 0.08f)
    } else {
        lerp(base, Color.Black, 0.08f)
    }
}

/** 停用時的內容 alpha（05 §8.1）。 */
internal fun contentAlpha(enabled: Boolean): Float = if (enabled) 1f else 0.38f
