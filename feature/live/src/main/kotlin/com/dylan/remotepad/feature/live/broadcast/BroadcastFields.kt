package com.dylan.remotepad.feature.live.broadcast

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dylan.remotepad.core.ui.components.RpTextField
import com.dylan.remotepad.core.ui.components.SecondaryButton
import com.dylan.remotepad.core.ui.components.TextActionButton
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.localized
import com.dylan.remotepad.feature.live.R
import com.dylan.remotepad.feature.live.ui.LiveBodyText
import com.dylan.remotepad.feature.live.ui.LiveSectionTitle

/**
 * 標題與分類欄位（docs/28 §5.4「一鍵平台直接在 app 裡改」）。
 *
 * 分類是「打字搜尋、點一筆選定」：遊戲名稱幾萬個，列一個下拉選單沒有意義。選定的那一筆顯示在搜尋欄上面，
 * 搜尋結果最多幾筆、直接排在欄位下面（面板是一條窄欄，不另開彈窗）。
 *
 * @param onSend 直播中的「更新」；null 時不顯示（開播前的欄位跟著「開播」一起送）
 */
@Composable
internal fun BroadcastFields(
    ui: BroadcastEditorUi,
    onTitle: (String) -> Unit,
    onQuery: (String) -> Unit,
    onPick: (com.dylan.remotepad.core.live.platform.BroadcastCategory) -> Unit,
    onRevertCategory: () -> Unit,
    modifier: Modifier = Modifier,
    showSectionTitle: Boolean = true,
    onSend: (() -> Unit)? = null,
) {
    if (!ui.visible) return
    val colors = RemotePadTheme.colors
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(RemotePadDimens.labelGap)) {
        if (showSectionTitle) LiveSectionTitle(stringResource(R.string.live_broadcast_section))
        RpTextField(
            value = ui.title,
            onValueChange = onTitle,
            label = stringResource(R.string.live_home_title_label),
            placeholder = stringResource(if (ui.loading) R.string.live_broadcast_loading else R.string.live_home_title_hint),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        )
        if (ui.showCategory) {
            ui.category?.let { current ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = stringResource(R.string.live_category_current, current.name),
                        style = RemotePadTheme.type.body.localized(),
                        color = colors.text,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (ui.categoryChanged && ui.query.isEmpty()) {
                        TextActionButton(text = stringResource(R.string.live_category_undo), onClick = onRevertCategory)
                    }
                }
            }
            RpTextField(
                value = ui.query,
                onValueChange = onQuery,
                label = stringResource(R.string.live_category_label),
                placeholder = stringResource(R.string.live_category_hint),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            )
            when {
                ui.searching -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CircularProgressIndicator(color = colors.primary, modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    LiveBodyText(stringResource(R.string.live_category_searching))
                }
                ui.noResults -> LiveBodyText(stringResource(R.string.live_category_none))
                else -> ui.results.forEach { category ->
                    Text(
                        text = category.name,
                        style = RemotePadTheme.type.body.localized(),
                        color = colors.text,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = RemotePadDimens.minTouch)
                            .background(colors.surface, RemotePadTheme.shapes.row)
                            .clickable(role = Role.Button) { onPick(category) }
                            .padding(horizontal = 12.dp, vertical = 12.dp),
                    )
                }
            }
        }
        if (onSend != null) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                SecondaryButton(
                    text = stringResource(R.string.live_broadcast_update),
                    onClick = onSend,
                    enabled = ui.changed && !ui.sending,
                )
                when {
                    ui.sending -> CircularProgressIndicator(color = colors.primary, modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    ui.sent == true -> LiveBodyText(stringResource(R.string.live_broadcast_updated), muted = false)
                    ui.sent == false -> Text(
                        text = stringResource(R.string.live_broadcast_update_failed),
                        style = RemotePadTheme.type.bodySmall.localized(),
                        color = colors.error,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}
