package com.dylan.remotepad.core.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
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
 * 攔在動作前面的警示條（05 §7）：一句話說明問題，附一顆「直接去處理」的按鈕。
 *
 * 用在「再往下走多半會失敗」的地方（掃描不到主機前先講 VPN、行動網路），
 * 失敗後才解釋等於白走一趟。
 */
@Composable
fun WarningBanner(
    text: String,
    modifier: Modifier = Modifier,
    actionText: String? = null,
    onAction: (() -> Unit)? = null,
) {
    val colors = RemotePadTheme.colors
    val shapes = RemotePadTheme.shapes
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(colors.errorContainer, shapes.panel)
            .border(shapes.padStrokeWidth, colors.error, shapes.panel)
            .padding(RemotePadDimens.cardPadding),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = text,
            style = RemotePadTheme.type.body.localized(),
            color = colors.text,
        )
        if (actionText != null && onAction != null) {
            SecondaryButton(text = actionText, onClick = onAction)
        }
    }
}

@Preview
@Composable
private fun WarningBannerPreview(@PreviewParameter(ThemeProvider::class) theme: UiTheme) {
    PreviewContainer(theme) {
        WarningBanner(
            text = "A VPN is on. The console will not be found while it is running.",
            actionText = "Open VPN settings",
            onAction = {},
        )
    }
}
