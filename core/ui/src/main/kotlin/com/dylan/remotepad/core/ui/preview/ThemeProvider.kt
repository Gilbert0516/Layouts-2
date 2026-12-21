package com.dylan.remotepad.core.ui.preview

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.PreviewParameterProvider
import androidx.compose.ui.unit.dp
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.UiTheme
import com.dylan.remotepad.core.ui.theme.gridTexture
import com.dylan.remotepad.core.ui.theme.skyGradient

/** 讓每個 @Preview 同時出兩套主題（05 §11.3）。 */
class ThemeProvider : PreviewParameterProvider<UiTheme> {
    override val values: Sequence<UiTheme> = UiTheme.entries.asSequence()
}

/**
 * 預覽容器：套上主題、頁面底色與 Hud 格線，方便一眼看出兩套差異。
 * 預覽固定開啟動畫，避免受開發機系統設定影響。
 */
@Composable
fun PreviewContainer(
    theme: UiTheme,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    RemotePadTheme(theme = theme, animationsEnabled = true) {
        Column(
            modifier = modifier
                .fillMaxWidth()
                .background(RemotePadTheme.colors.background)
                .skyGradient()
                .gridTexture()
                .padding(
                    horizontal = RemotePadDimens.pageHorizontal,
                    vertical = 16.dp,
                ),
            verticalArrangement = Arrangement.spacedBy(RemotePadDimens.sectionGap),
            content = content,
        )
    }
}
