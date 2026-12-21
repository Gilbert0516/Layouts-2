package com.dylan.remotepad.core.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.IntrinsicSize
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
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.UiTheme
import com.dylan.remotepad.core.ui.theme.displayCase
import com.dylan.remotepad.core.ui.theme.hazardStripe
import com.dylan.remotepad.core.ui.theme.localized

/**
 * 頂欄（05 §7）：左為標題與一行副標，右為動作插槽。無背景色、無陰影。
 * Mecha 在標題左側加 6dp 警示條，Hud 副標用 `primaryBright`。
 */
@Composable
fun TopBar(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    actions: (@Composable () -> Unit)? = null,
) {
    val colors = RemotePadTheme.colors
    val texture = RemotePadTheme.texture

    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (texture.hazardEnabled) {
            Box(
                Modifier
                    .width(6.dp)
                    .fillMaxHeight()
                    .hazardStripe()
            )
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = displayCase(title),
                style = RemotePadTheme.type.display.localized(),
                color = colors.text,
            )
            if (subtitle != null) {
                Text(
                    text = displayCase(subtitle),
                    style = RemotePadTheme.type.label.localized(),
                    color = colors.primaryBright,
                )
            }
        }
        actions?.invoke()
    }
}

@Preview(name = "TopBar", showBackground = true)
@Composable
private fun TopBarPreview(@PreviewParameter(ThemeProvider::class) theme: UiTheme) {
    PreviewContainer(theme) {
        TopBar(
            title = "Remote pad",
            subtitle = "// Lobby",
            actions = { RpPlaceholderIcon() },
        )
    }
}
