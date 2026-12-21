package com.dylan.remotepad.core.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import com.dylan.remotepad.core.ui.theme.displayCase
import com.dylan.remotepad.core.ui.theme.localized

/**
 * 主機卡片（05 §7）：名稱、位址、狀態 chip、動作按鈕。
 *
 * @param unitLabel Mecha 左上角的編號標籤（如 `UNIT 01`）；傳 null 則不顯示。
 * @param actions 底部動作插槽，通常放喚醒／休眠兩顆次級按鈕。
 */
@Composable
fun HostCard(
    name: String,
    address: String,
    statusText: String,
    status: RpStatus,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    unitLabel: String? = null,
    onClick: (() -> Unit)? = null,
    actions: (@Composable () -> Unit)? = null,
) {
    val colors = RemotePadTheme.colors
    val shapes = RemotePadTheme.shapes
    val interaction = rememberInteractionSource()
    val state = rememberRpInteraction(interaction)

    val borderColor = when {
        state.focused -> if (colors.hasAccent) colors.accent else colors.primaryBright
        selected -> colors.primary
        else -> colors.outline
    }
    val borderWidth = when {
        state.focused -> shapes.focusWidth
        selected -> shapes.border
        else -> shapes.hairline
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(if (selected) colors.surfaceElevated else colors.surface, shapes.panel)
            .clip(shapes.panel)
            .carbonTexture()
            .border(borderWidth, borderColor, shapes.panel)
            .rpClickable(interaction, onClick = onClick)
            .padding(RemotePadDimens.cardPadding),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (unitLabel != null) {
            Text(
                text = displayCase(unitLabel),
                style = RemotePadTheme.type.label.localized(),
                color = colors.textMuted,
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = displayCase(name),
                    style = RemotePadTheme.type.title.localized(),
                    color = colors.text,
                )
                Text(
                    text = address,
                    style = RemotePadTheme.type.mono,
                    color = colors.textMuted,
                )
            }
            StatusChip(text = statusText, status = status)
        }
        if (actions != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                actions()
            }
        }
    }
}

@Preview(name = "HostCard", showBackground = true)
@Composable
private fun HostCardPreview(@PreviewParameter(ThemeProvider::class) theme: UiTheme) {
    PreviewContainer(theme) {
        HostCard(
            name = "Living room",
            address = "192.168.1.24",
            statusText = "Ready",
            status = RpStatus.READY,
            selected = true,
            unitLabel = "Unit 01",
            onClick = {},
            actions = {
                SecondaryButton(text = "Wake", onClick = {})
                SecondaryButton(text = "Sleep", onClick = {})
            },
        )
        HostCard(
            name = "Bedroom",
            address = "192.168.1.31",
            statusText = "Standby",
            status = RpStatus.IDLE,
        )
    }
}
