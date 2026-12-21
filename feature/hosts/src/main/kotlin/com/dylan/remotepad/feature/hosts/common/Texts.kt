package com.dylan.remotepad.feature.hosts.common

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.localized
import com.dylan.remotepad.feature.hosts.R

/** 頁面標題（05 §9 精靈：標題 display）。 */
@Composable
fun PageTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = RemotePadTheme.type.display.localized(),
        color = RemotePadTheme.colors.text,
        modifier = modifier,
    )
}

/** 說明文（body）。 */
@Composable
fun BodyText(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = RemotePadTheme.type.body.localized(),
        color = RemotePadTheme.colors.textSecondary,
        modifier = modifier,
    )
}

/** 次要說明（bodySmall）。 */
@Composable
fun HintText(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = RemotePadTheme.type.bodySmall.localized(),
        color = RemotePadTheme.colors.textMuted,
        modifier = modifier,
    )
}

/** 錯誤說明（05 §8.1 錯誤態）。 */
@Composable
fun ErrorText(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = RemotePadTheme.type.bodySmall.localized(),
        color = RemotePadTheme.colors.error,
        modifier = modifier,
    )
}

/** 主機端設定路徑用的 mono 區塊（05 §9 精靈列）。 */
@Composable
fun MonoBlock(text: String, modifier: Modifier = Modifier) {
    val colors = RemotePadTheme.colors
    Text(
        text = text,
        style = RemotePadTheme.type.mono,
        color = colors.primaryBright,
        modifier = modifier
            .fillMaxWidth()
            .background(colors.surfaceElevated, RemotePadTheme.shapes.panel)
            .padding(RemotePadDimens.cardPadding),
    )
}

/** Account ID 遮罩：只留前 4 碼（01 §4.6、04 §5.4）。 */
@Composable
fun maskedAccountId(accountId: String): String {
    val prefix = accountId.take(MASK_PREFIX)
    return stringResource(R.string.hosts_account_masked, prefix)
}

private const val MASK_PREFIX = 4
