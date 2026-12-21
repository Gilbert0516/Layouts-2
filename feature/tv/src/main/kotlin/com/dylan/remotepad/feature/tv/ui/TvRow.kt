package com.dylan.remotepad.feature.tv.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.unit.dp
import com.dylan.remotepad.core.ui.components.RpCheckIcon
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.localized

/**
 * TV 清單列（05 §7 設定列的 TV 版）：標題、副標、右側值或尾端元件，整列可聚焦。
 *
 * 手機的 SettingRow 是 54dp 高、18sp 以下的字，在 3 公尺外讀起來太擠，
 * 所以 TV 另做一列：列高至少 64dp、左右內距加大，焦點規則交給 [TvFocusSurface]。
 *
 * @param trailing 右側元件；沒給且 [selected] 為 true 時畫一個主色勾。
 */
@Composable
fun TvRow(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    value: String? = null,
    selected: Boolean = false,
    enabled: Boolean = true,
    trailing: (@Composable () -> Unit)? = null,
) {
    val colors = RemotePadTheme.colors
    TvFocusSurface(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        enabled = enabled,
        selected = selected,
        shape = RemotePadTheme.shapes.row,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = ROW_MIN_HEIGHT)
                .padding(horizontal = 20.dp, vertical = 12.dp)
                .alpha(if (enabled) 1f else DISABLED_ALPHA),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = title,
                    style = RemotePadTheme.type.body.localized(),
                    color = colors.text,
                )
                if (subtitle != null) {
                    Text(
                        text = subtitle,
                        style = RemotePadTheme.type.bodySmall.localized(),
                        color = colors.textMuted,
                    )
                }
            }
            if (value != null) {
                Text(
                    text = value,
                    style = RemotePadTheme.type.body.localized(),
                    color = colors.textSecondary,
                )
            }
            when {
                trailing != null -> trailing()
                selected -> RpCheckIcon(color = colors.primary)
            }
        }
    }
}

private val ROW_MIN_HEIGHT = 64.dp
private const val DISABLED_ALPHA = 0.38f
