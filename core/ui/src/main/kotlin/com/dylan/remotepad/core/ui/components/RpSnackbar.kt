package com.dylan.remotepad.core.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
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
 * 提示條（05 §7）：單行內文 + 一顆文字按鈕。
 * Hud 左側 2dp `primaryBright` 條，Mecha 左側 4dp `accent` 條。
 */
@Composable
fun RpSnackbar(
    text: String,
    modifier: Modifier = Modifier,
    actionText: String? = null,
    onAction: (() -> Unit)? = null,
) {
    val colors = RemotePadTheme.colors
    val barWidth = if (colors.hasAccent) 4.dp else 2.dp
    val barColor = if (colors.hasAccent) colors.accent else colors.primaryBright

    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .defaultMinSize(minHeight = RemotePadDimens.rowHeight)
            .background(colors.surfaceElevated, RemotePadTheme.shapes.row),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .width(barWidth)
                .fillMaxHeight()
                .background(barColor)
        )
        Row(
            modifier = Modifier
                .weight(1f)
                .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = text,
                style = RemotePadTheme.type.body.localized(),
                color = colors.text,
                modifier = Modifier.weight(1f),
            )
            if (actionText != null && onAction != null) {
                TextActionButton(text = actionText, onClick = onAction)
            }
        }
    }
}

@Preview(name = "RpSnackbar", showBackground = true)
@Composable
private fun RpSnackbarPreview(@PreviewParameter(ThemeProvider::class) theme: UiTheme) {
    PreviewContainer(theme) {
        RpSnackbar(
            text = "Console is waking up",
            actionText = "Retry",
            onAction = {},
        )
    }
}
