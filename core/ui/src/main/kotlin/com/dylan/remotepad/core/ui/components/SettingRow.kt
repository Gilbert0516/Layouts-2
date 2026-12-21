package com.dylan.remotepad.core.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewParameter
import androidx.compose.ui.unit.dp
import com.dylan.remotepad.core.ui.preview.PreviewContainer
import com.dylan.remotepad.core.ui.preview.ThemeProvider
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.UiTheme
import com.dylan.remotepad.core.ui.theme.displayCase
import com.dylan.remotepad.core.ui.theme.localized

/**
 * 設定列（05 §7）：圖示 20dp + 標題 + 右側值或開關；單行 54dp、雙行 64dp。
 *
 * @param trailing 右側插槽：值文字、開關或箭頭。
 * @param dense 緊湊版（沉浸頁的側邊抽屜用）：單行 44dp、雙行 52dp、標題降一級。
 *   橫屏只有約 400dp 高，標準列高一屏只放得下四五列，實際內容被擠掉（實機回饋）。
 */
@Composable
fun SettingRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    value: String? = null,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    icon: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    dense: Boolean = false,
) {
    val colors = RemotePadTheme.colors
    val interaction = rememberInteractionSource()
    val state = rememberRpInteraction(interaction)
    val background = when {
        state.pressed || state.focused -> colors.surfaceElevated
        else -> colors.surface
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(
                minHeight = when {
                    dense && subtitle == null -> DENSE_ROW_HEIGHT
                    dense -> DENSE_ROW_HEIGHT_TWO_LINE
                    subtitle == null -> RemotePadDimens.rowHeight
                    else -> RemotePadDimens.rowHeightTwoLine
                },
            )
            .background(background, RemotePadTheme.shapes.row)
            .rpClickable(interaction, enabled = enabled, onClick = onClick)
            .padding(
                horizontal = if (dense) 12.dp else RemotePadDimens.cardPadding,
                vertical = if (dense) 6.dp else 8.dp,
            )
            .alpha(contentAlpha(enabled)),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (icon != null) {
            Box(Modifier.size(RemotePadDimens.iconRow), contentAlignment = Alignment.Center) {
                icon()
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                style = if (dense) RemotePadTheme.type.body.localized() else RemotePadTheme.type.titleSmall.localized(),
                color = colors.text,
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = RemotePadTheme.type.bodySmall.localized(),
                    color = colors.textMuted,
                )
            }
        }
        if (value != null) {
            Text(
                text = displayCase(value, uppercase = false),
                style = RemotePadTheme.type.body.localized(),
                color = colors.textSecondary,
            )
        }
        trailing?.invoke()
    }
}

private val DENSE_ROW_HEIGHT = 44.dp
private val DENSE_ROW_HEIGHT_TWO_LINE = 52.dp

/** 分區標籤（05 §9）：`label` 樣式的小標，與內容間距 10dp。 */
@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text = displayCase(text),
        style = RemotePadTheme.type.label.localized(),
        color = RemotePadTheme.colors.textMuted,
        modifier = modifier.padding(bottom = RemotePadDimens.labelGap),
    )
}

@Preview(name = "SettingRow", showBackground = true)
@Composable
private fun SettingRowPreview(@PreviewParameter(ThemeProvider::class) theme: UiTheme) {
    PreviewContainer(theme) {
        SectionLabel("Video")
        SettingRow(
            title = "Resolution",
            value = "1080p",
            onClick = {},
            icon = { RpPlaceholderIcon(size = RemotePadDimens.iconRow) },
        )
        SettingRow(
            title = "Haptics",
            subtitle = "Vibrate on button press",
            onClick = {},
            trailing = { RpChevronEndIcon() },
        )
    }
}
