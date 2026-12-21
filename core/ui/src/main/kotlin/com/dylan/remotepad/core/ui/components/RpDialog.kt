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
import androidx.compose.ui.window.Dialog
import com.dylan.remotepad.core.ui.preview.PreviewContainer
import com.dylan.remotepad.core.ui.preview.ThemeProvider
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.UiTheme
import com.dylan.remotepad.core.ui.theme.carbonTexture
import com.dylan.remotepad.core.ui.theme.localized

/**
 * 對話框（05 §7）：標題 `titleSmall`、內文 `body`、右對齊兩顆按鈕。
 * 不用 elevation，層次靠 `surfaceElevated` 與 1dp 描邊。
 */
@Composable
fun RpDialog(
    title: String,
    text: String,
    confirmText: String,
    onConfirm: () -> Unit,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    dismissText: String? = null,
    onDismiss: (() -> Unit)? = null,
    content: (@Composable () -> Unit)? = null,
) {
    Dialog(onDismissRequest = onDismissRequest) {
        RpDialogSurface(modifier) {
            Text(
                text = title,
                style = RemotePadTheme.type.titleSmall.localized(),
                color = RemotePadTheme.colors.text,
            )
            Text(
                text = text,
                style = RemotePadTheme.type.body.localized(),
                color = RemotePadTheme.colors.textSecondary,
            )
            content?.invoke()
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
            ) {
                if (dismissText != null) {
                    TextActionButton(
                        text = dismissText,
                        onClick = { (onDismiss ?: onDismissRequest)() },
                    )
                }
                PrimaryButton(text = confirmText, onClick = onConfirm)
            }
        }
    }
}

/** 對話框與底部面板共用的容器外觀。 */
@Composable
fun RpDialogSurface(
    modifier: Modifier = Modifier,
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit,
) {
    val colors = RemotePadTheme.colors
    val shapes = RemotePadTheme.shapes
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(colors.surfaceElevated, shapes.dialog)
            .clip(shapes.dialog)
            .carbonTexture()
            .border(shapes.hairline, colors.outline, shapes.dialog)
            .padding(RemotePadDimens.cardPadding),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        content = content,
    )
}

@Preview(name = "RpDialog", showBackground = true)
@Composable
private fun RpDialogPreview(@PreviewParameter(ThemeProvider::class) theme: UiTheme) {
    // 預覽直接畫容器，避免 Dialog 在預覽環境開視窗
    PreviewContainer(theme) {
        RpDialogSurface {
            Text(
                text = "Forget this console?",
                style = RemotePadTheme.type.titleSmall.localized(),
                color = RemotePadTheme.colors.text,
            )
            Text(
                text = "You will need to pair again before the next session.",
                style = RemotePadTheme.type.body.localized(),
                color = RemotePadTheme.colors.textSecondary,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
            ) {
                TextActionButton(text = "Cancel", onClick = {})
                PrimaryButton(text = "Forget", onClick = {})
            }
        }
    }
}
