package com.dylan.remotepad.core.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewParameter
import androidx.compose.ui.unit.dp
import com.dylan.remotepad.core.ui.R
import com.dylan.remotepad.core.ui.preview.PreviewContainer
import com.dylan.remotepad.core.ui.preview.ThemeProvider
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.UiTheme
import com.dylan.remotepad.core.ui.theme.carbonTexture
import com.dylan.remotepad.core.ui.theme.localized

/** 連線醫生單項的結果。 */
enum class RpCheckState { PASS, FAIL, PENDING }

/**
 * 連線醫生列（05 §7）：兩位數編號 + 勾／叉 + 標題與說明 + 右側值或按鈕，可展開修法。
 *
 * @param index 從 1 起算，顯示為兩位數。
 * @param trailing 右側插槽：只放短的東西（例如首頁的「Run」）。
 * @param footer 說明下方的插槽：量測值、「怎麼修」按鈕放這裡。塞在右側會把標題與說明
 *   擠成一欄一兩個字，窄螢幕和長語言根本讀不了。
 * @param expandedContent 展開後的修法內容；為 null 時不可展開。
 */
@Composable
fun DoctorRow(
    index: Int,
    title: String,
    description: String,
    state: RpCheckState,
    modifier: Modifier = Modifier,
    expanded: Boolean = false,
    onExpandedChange: ((Boolean) -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    footer: (@Composable () -> Unit)? = null,
    expandedContent: (@Composable () -> Unit)? = null,
) {
    val colors = RemotePadTheme.colors
    val motion = RemotePadTheme.motion
    val interaction = rememberInteractionSource()
    val expandable = expandedContent != null && onExpandedChange != null

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(colors.surface, RemotePadTheme.shapes.row)
            .carbonTexture()
            .rpClickable(
                interaction,
                enabled = expandable,
                onClick = if (expandable) {
                    { onExpandedChange!!(!expanded) }
                } else {
                    null
                },
            ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = RemotePadDimens.rowHeightTwoLine)
                .padding(horizontal = RemotePadDimens.cardPadding, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = index.toString().padStart(2, '0'),
                style = RemotePadTheme.type.label.localized(),
                color = colors.textMuted,
            )
            Box(
                modifier = Modifier
                    .size(RemotePadDimens.iconRow)
                    .clearAndSetSemantics {},
                contentAlignment = Alignment.Center,
            ) {
                when (state) {
                    RpCheckState.PASS -> RpCheckIcon(
                        color = if (colors.hasGlow) colors.ready else colors.primary,
                    )

                    RpCheckState.FAIL -> RpCrossIcon(color = colors.error)
                    RpCheckState.PENDING -> RpPendingIcon(color = colors.textMuted)
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = title,
                    style = RemotePadTheme.type.titleSmall.localized(),
                    color = colors.text,
                )
                Text(
                    text = description,
                    style = RemotePadTheme.type.bodySmall.localized(),
                    color = colors.textSecondary,
                )
                footer?.let {
                    Box(Modifier.padding(top = 6.dp)) { it() }
                }
            }
            trailing?.invoke()
            if (expandable) {
                RpChevronIcon(
                    pointingDown = !expanded,
                    color = colors.textMuted,
                )
            }
        }
        AnimatedVisibility(
            visible = expanded && expandedContent != null,
            enter = fadeIn(tween(motion.stateMillis, easing = motion.standardEasing)) +
                expandVertically(tween(motion.stateMillis, easing = motion.standardEasing)),
            exit = fadeOut(tween(motion.overlayOutMillis)) +
                shrinkVertically(tween(motion.overlayOutMillis)),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        start = RemotePadDimens.cardPadding,
                        end = RemotePadDimens.cardPadding,
                        bottom = RemotePadDimens.cardPadding,
                    ),
            ) {
                expandedContent?.invoke()
            }
        }
        HorizontalDivider(thickness = RemotePadTheme.shapes.hairline, color = colors.outline)
    }
}

/** 連線醫生列表用的分隔線，與列同色系。 */
@Composable
fun RpDivider(modifier: Modifier = Modifier) {
    HorizontalDivider(
        modifier = modifier,
        thickness = RemotePadTheme.shapes.hairline,
        color = RemotePadTheme.colors.outline,
    )
}

/** 供無障礙用的檢測結果描述。 */
@Composable
fun rpCheckStateLabel(state: RpCheckState): String = when (state) {
    RpCheckState.PASS -> stringResource(R.string.rp_check_passed)
    RpCheckState.FAIL -> stringResource(R.string.rp_check_failed)
    RpCheckState.PENDING -> ""
}

@Preview(name = "DoctorRow", showBackground = true)
@Composable
private fun DoctorRowPreview(@PreviewParameter(ThemeProvider::class) theme: UiTheme) {
    PreviewContainer(theme) {
        DoctorRow(
            index = 1,
            title = "Same network",
            description = "Phone and console are on the same subnet",
            state = RpCheckState.PASS,
            trailing = {
                Text(
                    text = "5 ms",
                    style = RemotePadTheme.type.numberUnit,
                    color = RemotePadTheme.colors.textMuted,
                )
            },
        )
        DoctorRow(
            index = 2,
            title = "Port reachable",
            description = "UDP 9295 is blocked by the router",
            state = RpCheckState.FAIL,
            expanded = true,
            onExpandedChange = {},
            footer = { SecondaryButton(text = "How to fix", onClick = {}) },
            expandedContent = {
                Text(
                    text = "Open UDP 9295 or enable UPnP on the router.",
                    style = RemotePadTheme.type.body,
                    color = RemotePadTheme.colors.textSecondary,
                )
            },
        )
    }
}
