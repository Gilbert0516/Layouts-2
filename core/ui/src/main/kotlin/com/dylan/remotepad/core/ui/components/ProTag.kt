package com.dylan.remotepad.core.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewParameter
import androidx.compose.ui.unit.dp
import com.dylan.remotepad.core.ui.R
import com.dylan.remotepad.core.ui.preview.PreviewContainer
import com.dylan.remotepad.core.ui.preview.ThemeProvider
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.UiTheme
import com.dylan.remotepad.core.ui.theme.localized

/**
 * Pro 標籤（05 §7）：文字 `PRO`，高 24dp，內距 10dp。
 * `PRO` 屬不翻譯詞表（04 §5.1）。
 */
@Composable
fun ProTag(modifier: Modifier = Modifier) {
    val colors = RemotePadTheme.colors
    TagLabel(
        text = stringResource(R.string.rp_tag_pro),
        background = colors.accent,
        content = colors.onAccent,
        modifier = modifier,
    )
}

/** 免費層標籤，用於付費牆對照表。`FREE` 不翻譯。 */
@Composable
fun FreeTag(modifier: Modifier = Modifier) {
    val colors = RemotePadTheme.colors
    TagLabel(
        text = stringResource(R.string.rp_tag_free),
        background = colors.surfaceElevated,
        content = colors.textMuted,
        modifier = modifier,
    )
}

@Composable
private fun TagLabel(
    text: String,
    background: androidx.compose.ui.graphics.Color,
    content: androidx.compose.ui.graphics.Color,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .defaultMinSize(minHeight = RemotePadDimens.tagHeight)
            .background(background, RemotePadTheme.shapes.small)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = RemotePadTheme.type.label.localized(),
            color = content,
        )
    }
}

@Preview(name = "ProTag", showBackground = true)
@Composable
private fun ProTagPreview(@PreviewParameter(ThemeProvider::class) theme: UiTheme) {
    PreviewContainer(theme) {
        ProTag()
        FreeTag()
    }
}
