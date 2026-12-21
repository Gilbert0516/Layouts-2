package com.dylan.remotepad.core.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewParameter
import androidx.compose.ui.unit.dp
import com.dylan.remotepad.core.ui.preview.PreviewContainer
import com.dylan.remotepad.core.ui.preview.ThemeProvider
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.UiTheme
import com.dylan.remotepad.core.ui.theme.localized

/**
 * 空狀態（05 §7）：圖示 48dp + 標題 + 說明 + 一顆主按鈕。
 * 不放插畫式空狀態、不用 emoji（05 §9）。
 */
@Composable
fun EmptyState(
    title: String,
    description: String,
    modifier: Modifier = Modifier,
    actionText: String? = null,
    onAction: (() -> Unit)? = null,
    icon: (@Composable () -> Unit)? = null,
) {
    val colors = RemotePadTheme.colors
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 32.dp, horizontal = RemotePadDimens.cardPadding),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (icon != null) {
            icon()
        } else {
            RpPlaceholderIcon(color = colors.textMuted, size = RemotePadDimens.iconEmpty)
        }
        Text(
            text = title,
            style = RemotePadTheme.type.titleSmall.localized(),
            color = colors.text,
            textAlign = TextAlign.Center,
        )
        Text(
            text = description,
            style = RemotePadTheme.type.bodySmall.localized(),
            color = colors.textMuted,
            textAlign = TextAlign.Center,
        )
        if (actionText != null && onAction != null) {
            PrimaryButton(text = actionText, onClick = onAction)
        }
    }
}

@Preview(name = "EmptyState", showBackground = true)
@Composable
private fun EmptyStatePreview(@PreviewParameter(ThemeProvider::class) theme: UiTheme) {
    PreviewContainer(theme) {
        EmptyState(
            title = "No console found",
            description = "Make sure the console is on the same network and rest mode is enabled.",
            actionText = "Search again",
            onAction = {},
        )
    }
}
