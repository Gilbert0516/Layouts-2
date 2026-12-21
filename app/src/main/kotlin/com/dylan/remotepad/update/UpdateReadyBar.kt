package com.dylan.remotepad.update

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewParameter
import androidx.compose.ui.unit.dp
import com.dylan.remotepad.R
import com.dylan.remotepad.navigation.Routes
import com.dylan.remotepad.core.ui.components.RpSnackbar
import com.dylan.remotepad.core.ui.insets.standardPageInsets
import com.dylan.remotepad.core.ui.preview.PreviewContainer
import com.dylan.remotepad.core.ui.preview.ThemeProvider
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.core.ui.theme.UiTheme

/**
 * 「更新已下載，重新啟動」底部橫條（docs/38 A2）。疊在 NavHost 上方、由呼叫端底部對齊。
 *
 * 用既有的提示條 [RpSnackbar]（單行內文＋文字按鈕），三套主題的樣式跟著走。
 * 邊襯區用 [standardPageInsets]（safeDrawing）：底部避開導覽列／手勢列，橫向避開挖孔，
 * 橫屏時不會被挖孔或三鍵導覽列蓋住。橫條本身不吃點擊以外的手勢，底下的頁面照常可捲。
 */
@Composable
fun UpdateReadyBar(
    visible: Boolean,
    onRestart: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = slideInVertically { it } + fadeIn(),
        exit = slideOutVertically { it } + fadeOut(),
    ) {
        RpSnackbar(
            text = stringResource(R.string.update_ready_title),
            actionText = stringResource(R.string.update_ready_action),
            onAction = onRestart,
            modifier = Modifier
                .standardPageInsets()
                .padding(horizontal = RemotePadDimens.pageHorizontal, vertical = 12.dp)
                // 平板與橫屏不拉滿整條：跟頁面內容的閱讀寬度差不多就好
                .widthIn(max = 560.dp)
                .fillMaxWidth(),
        )
    }
}

/**
 * 哪些頁面可以出「重新啟動」橫條。只認殼層的一般頁（首頁、設定、關於、FAQ）：
 * 串流、控制器、直播是全螢幕操作中，蓋一條會擋到畫面；付費牆底部本來就有購買鈕。
 * 路由字串對照 [com.dylan.remotepad.navigation.Routes]。
 */
internal fun showsUpdateBar(route: String?): Boolean {
    if (route == null) return false
    return route == Routes.HOME ||
        route.startsWith(Routes.SETTINGS) ||
        route.startsWith(Routes.ABOUT) ||
        route.startsWith(FAQ_ROUTE_PREFIX)
}

private val FAQ_ROUTE_PREFIX = Routes.FAQ.substringBefore('?')

@Preview(showBackground = true)
@Composable
private fun UpdateReadyBarPreview(@PreviewParameter(ThemeProvider::class) theme: UiTheme) {
    PreviewContainer(theme) {
        UpdateReadyBar(visible = true, onRestart = {})
    }
}
