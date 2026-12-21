package com.dylan.remotepad.core.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewParameter
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dylan.remotepad.core.ui.preview.PreviewContainer
import com.dylan.remotepad.core.ui.preview.ThemeProvider
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.UiTheme
import com.dylan.remotepad.core.ui.theme.displayCase
import com.dylan.remotepad.core.ui.theme.localized

/**
 * 分段切換的一段。
 *
 * @param badge 標籤下方的小徽章文字（例如 `PRO`）；null 不顯示。徽章放在標籤下面而不是右邊：
 * 三段平分一張卡片的寬度，德文、俄文的標籤本身就快佔滿一段。
 */
data class RpSegment(
    val label: String,
    val badge: String? = null,
)

/**
 * 分段切換（05 §7）：一列等寬的互斥選項，選中的那段用主色容器底加主色描邊。
 *
 * 選中態刻意不用 primary 實心填色：這個元件通常緊接一顆主色主按鈕，兩塊實心主色疊在一起
 * 會分不出哪一個才是「按下去就走」的那個。
 *
 * 每段高度約 [RemotePadDimens.minTouch]；標籤單行，在地化字串過長時自動縮字。
 */
@Composable
fun RpSegmented(
    segments: List<RpSegment>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val colors = RemotePadTheme.colors
    val shapes = RemotePadTheme.shapes
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .border(shapes.hairline, colors.outline, shapes.small)
            .padding(3.dp)
            .selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        segments.forEachIndexed { index, segment ->
            SegmentCell(
                segment = segment,
                selected = index == selectedIndex,
                enabled = enabled,
                onClick = { onSelect(index) },
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
            )
        }
    }
}

@Composable
private fun SegmentCell(
    segment: RpSegment,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = RemotePadTheme.colors
    val shapes = RemotePadTheme.shapes
    val motion = RemotePadTheme.motion
    val interaction = rememberInteractionSource()
    val state = rememberRpInteraction(interaction)

    val fill by animateColorAsState(
        when {
            selected -> colors.primaryContainer
            state.pressed -> colors.surfaceElevated
            else -> colors.surface.copy(alpha = 0f)
        },
        tween(motion.stateMillis, easing = motion.standardEasing),
        label = "segmentFill",
    )
    val content by animateColorAsState(
        if (selected) colors.primaryBright else colors.textSecondary,
        tween(motion.stateMillis, easing = motion.standardEasing),
        label = "segmentContent",
    )
    val borderColor = when {
        state.focused -> if (colors.hasAccent) colors.accent else colors.primaryBright
        selected -> colors.primary
        else -> colors.surface.copy(alpha = 0f)
    }

    Box(
        modifier = modifier
            .defaultMinSize(minHeight = RemotePadDimens.minTouch - 6.dp)
            .background(fill, shapes.small)
            .border(
                width = if (state.focused) shapes.focusWidth else shapes.hairline,
                color = borderColor,
                shape = shapes.small,
            )
            .selectable(
                selected = selected,
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                role = Role.Tab,
                onClick = onClick,
            )
            .padding(horizontal = 6.dp, vertical = 6.dp)
            .alpha(contentAlpha(enabled)),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            // 單行自動縮字：ストリーミング、Трансляция、Transmisión 這類單字在三等分的寬度裡放不下，
            // 允許換行會把一個字從中間斷開，截斷又會少掉意思；逐步降字級最耐得住各語系（同 SmallButton）
            val style = RemotePadTheme.type.button.localized()
            BasicText(
                text = displayCase(segment.label),
                style = style.copy(color = content, textAlign = TextAlign.Center),
                maxLines = 1,
                autoSize = TextAutoSize.StepBased(
                    minFontSize = MIN_LABEL_SP,
                    maxFontSize = style.fontSize,
                    stepSize = LABEL_STEP_SP,
                ),
            )
            segment.badge?.let { badge ->
                Text(
                    text = badge,
                    style = RemotePadTheme.type.label.localized(),
                    color = colors.onAccent,
                    modifier = Modifier
                        .background(colors.accent, shapes.small)
                        .padding(horizontal = 6.dp, vertical = 1.dp),
                )
            }
        }
    }
}

/** 自動縮字的下限：再小就讀不清，寧可讓極端語系貼邊。 */
private val MIN_LABEL_SP = 10.sp

private val LABEL_STEP_SP = 0.5.sp

@Preview(name = "RpSegmented", showBackground = true)
@Composable
private fun RpSegmentedPreview(@PreviewParameter(ThemeProvider::class) theme: UiTheme) {
    PreviewContainer(theme) {
        RpSegmented(
            segments = listOf(RpSegment("Stream"), RpSegment("Remote", badge = "PRO"), RpSegment("Pad")),
            selectedIndex = 0,
            onSelect = {},
        )
        RpSegmented(
            segments = listOf(RpSegment("Stream"), RpSegment("Remote"), RpSegment("Pad")),
            selectedIndex = 2,
            onSelect = {},
            enabled = false,
        )
    }
}
