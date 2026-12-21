package com.dylan.remotepad.feature.tv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.displayCase
import com.dylan.remotepad.core.ui.theme.gridTexture
import com.dylan.remotepad.core.ui.theme.localized
import com.dylan.remotepad.core.ui.theme.skyGradient

/**
 * TV 的 overscan 安全區（04 §5.2：全頁 5%，不用手機的 insets 工具）。
 *
 * 取目前視窗 dp 寬高的 5%，而不是寫死 48dp／27dp：後者只在 960×540dp（1080p 以 xhdpi 輸出）
 * 成立，有些 TV 盒以 mdpi 輸出 1280×720dp，寫死的值在那裡只剩 3.75%，
 * 邊緣文字就可能被老電視的 overscan 吃掉。比例本身用 core-ui 的 token，不另立一個數字。
 */
@Composable
fun rememberTvOverscan(): PaddingValues {
    val configuration = LocalConfiguration.current
    val width = configuration.screenWidthDp
    val height = configuration.screenHeightDp
    return remember(width, height) {
        PaddingValues(
            horizontal = (width * RemotePadDimens.tvOverscanFraction).dp,
            vertical = (height * RemotePadDimens.tvOverscanFraction).dp,
        )
    }
}

/**
 * TV 頁面骨架：主題底色與紋理鋪滿整個畫面，內容（含標題）收在 5% overscan 之內。
 *
 * 底色刻意畫在 overscan 外面：安全區只保證「重要內容看得到」，背景被裁掉無所謂，
 * 若連背景也內縮，沒有 overscan 的新電視上會看到一圈黑框。
 *
 * @param actions 標題列右側的動作（例如首頁的 Pro 狀態與設定入口），D-Pad 往上可達。
 * @param content 內容區，填滿標題列以下的剩餘高度；需要捲動時由頁面自己加。
 */
@Composable
fun TvPage(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    actions: (@Composable RowScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = RemotePadTheme.colors
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(colors.background)
            .skyGradient()
            .gridTexture(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(rememberTvOverscan()),
            verticalArrangement = Arrangement.spacedBy(TITLE_GAP),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(RemotePadDimens.sectionGap),
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = displayCase(title),
                        style = RemotePadTheme.type.display.localized(),
                        color = colors.text,
                        maxLines = 1,
                    )
                    if (subtitle != null) {
                        Text(
                            text = subtitle,
                            style = RemotePadTheme.type.body.localized(),
                            color = colors.textSecondary,
                            maxLines = 1,
                        )
                    }
                }
                if (actions != null) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        content = actions,
                    )
                }
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                content = content,
            )
        }
    }
}

/**
 * 沿用手機頁面（付費牆、隱私、開源授權）時的 TV 外框：外面鋪底色，裡面套 5% overscan。
 *
 * 那些頁面自己會畫底色與 `standardPageInsets`；在 TV 上系統列不存在，insets 為 0，
 * 所以只要在外面補 overscan 就不會重複內縮。
 */
@Composable
fun TvOverscanFrame(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(RemotePadTheme.colors.background),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(rememberTvOverscan()),
        ) {
            content()
        }
    }
}

private val TITLE_GAP = 24.dp
