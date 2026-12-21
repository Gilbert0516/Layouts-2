package com.dylan.remotepad.core.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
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

/** 狀態 chip 的三態（05 §7）。狀態不能只靠顏色，因此一定帶文字。 */
enum class RpStatus { READY, IDLE, FAILED }

/**
 * 狀態 chip：8dp 圓點／方點 + 文字，高 28dp（05 §7）。
 *
 * @param text 已在地化的狀態文字，由呼叫端提供。
 */
@Composable
fun StatusChip(
    text: String,
    status: RpStatus,
    modifier: Modifier = Modifier,
) {
    val colors = RemotePadTheme.colors
    val shapes = RemotePadTheme.shapes
    val motion = RemotePadTheme.motion

    val targetBackground = when (status) {
        RpStatus.READY -> colors.readyContainer
        RpStatus.IDLE -> colors.surfaceElevated
        RpStatus.FAILED -> colors.errorContainer
    }
    val targetContent = when (status) {
        RpStatus.READY -> colors.primaryBright
        RpStatus.IDLE -> colors.textMuted
        RpStatus.FAILED -> colors.error
    }
    val targetDot = when (status) {
        RpStatus.READY -> colors.ready
        RpStatus.IDLE -> colors.textMuted
        RpStatus.FAILED -> colors.error
    }

    val background by animateColorAsState(
        targetBackground,
        tween(motion.stateMillis, easing = motion.standardEasing),
        label = "chipBackground",
    )
    val content by animateColorAsState(
        targetContent,
        tween(motion.stateMillis, easing = motion.standardEasing),
        label = "chipContent",
    )
    val dot by animateColorAsState(
        targetDot,
        tween(motion.stateMillis, easing = motion.standardEasing),
        label = "chipDot",
    )

    Row(
        modifier = modifier
            .defaultMinSize(minHeight = RemotePadDimens.chipHeight)
            .background(background, shapes.small)
            .padding(horizontal = 12.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val glowColor = if (status == RpStatus.READY) colors.glow else Color.Unspecified
        Box(
            modifier = Modifier
                .size(8.dp)
                .glow(
                    color = glowColor,
                    shape = shapes.dot,
                    radius = 8.dp,
                    enabled = colors.hasGlow && status == RpStatus.READY,
                )
                .background(dot, shapes.dot),
        )
        Text(
            text = displayCase(text),
            style = RemotePadTheme.type.label.localized(),
            color = content,
        )
    }
}

@Preview(name = "StatusChip", showBackground = true)
@Composable
private fun StatusChipPreview(@PreviewParameter(ThemeProvider::class) theme: UiTheme) {
    PreviewContainer(theme) {
        StatusChip(text = "Ready", status = RpStatus.READY)
        StatusChip(text = "Standby", status = RpStatus.IDLE)
        StatusChip(text = "Not found", status = RpStatus.FAILED)
    }
}
