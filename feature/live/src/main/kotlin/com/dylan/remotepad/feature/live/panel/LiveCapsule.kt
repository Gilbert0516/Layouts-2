package com.dylan.remotepad.feature.live.panel

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.unit.dp
import com.dylan.remotepad.core.live.api.LiveState
import com.dylan.remotepad.core.live.api.LiveStats
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.currentLocale
import com.dylan.remotepad.core.ui.theme.displayCase
import com.dylan.remotepad.core.ui.theme.localized
import com.dylan.remotepad.feature.live.R
import com.dylan.remotepad.feature.live.model.LiveFormat
import com.dylan.remotepad.feature.live.model.LiveHealth
import com.dylan.remotepad.feature.live.model.LiveHealthRules
import com.dylan.remotepad.feature.live.ui.InlineStat
import com.dylan.remotepad.feature.live.ui.LiveDot
import com.dylan.remotepad.feature.live.ui.ViewerIcon
import com.dylan.remotepad.feature.live.ui.rememberElapsedMs

/**
 * 直播膠囊（docs/28 §4.4）：紅點、時長、碼率、觀看人數。只畫在手機上，不進直播（合成器只畫遊戲層）。
 *
 * 顏色規則：「變黃」（降級、重連中）用 `warning`／`warningContainer`，「變紅」用 `error`／`errorContainer`；
 * 兩種狀態都另外帶一個字（Weak／Down），不只靠顏色（05 §3.1 規則 3）。
 *
 * @param compact 子母畫面裡只留紅點與時長
 */
@Composable
internal fun LiveCapsule(
    state: LiveState,
    stats: LiveStats,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    val colors = RemotePadTheme.colors
    val shapes = RemotePadTheme.shapes
    val health = LiveHealthRules.health(state, stats)
    val active = state as? LiveState.Active
    val (container, border, dot) = when (health) {
        LiveHealth.STARTING -> Triple(colors.surfaceElevated, colors.outline, colors.textMuted)
        LiveHealth.GOOD -> Triple(colors.surfaceElevated, colors.outline, colors.error)
        LiveHealth.DEGRADED -> Triple(colors.warningContainer, colors.warning, colors.warning)
        LiveHealth.FAILED -> Triple(colors.errorContainer, colors.error, colors.error)
    }
    val elapsed = active?.let { rememberElapsedMs(it.startedAtElapsedMs) }
    // TalkBack 念一整句：時長＋觀看人數（膠囊裡的數字與圖示被這句蓋過，不逐個念）
    val viewersText = stats.viewers?.let { pluralStringResource(R.plurals.live_viewers_cd, it, it) }
    val description = if (elapsed != null) {
        val base = stringResource(R.string.live_capsule_cd, LiveFormat.duration(elapsed))
        if (viewersText != null) "$base $viewersText" else base
    } else {
        stringResource(R.string.live_capsule_starting_cd)
    }
    Row(
        modifier = modifier
            .defaultMinSize(minHeight = RemotePadDimens.minTouch)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .clearAndSetSemantics {
                contentDescription = description
                role = Role.Button
                onClick { onClick(); true }
            }
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .background(container.copy(alpha = CAPSULE_ALPHA), shapes.small)
                .border(shapes.hairline, border, shapes.small)
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            LiveDot(color = dot, size = 8.dp)
            if (active == null || elapsed == null) {
                Text(
                    text = stringResource(R.string.live_capsule_starting),
                    style = RemotePadTheme.type.button.localized(),
                    color = colors.text,
                )
                return@Row
            }
            Text(text = LiveFormat.duration(elapsed), style = RemotePadTheme.type.button, color = colors.text)
            if (compact) return@Row
            val (number, mbps) = LiveFormat.bitrate(stats.bitrateKbps, currentLocale())
            if (active.outputs.isNotEmpty()) {
                InlineStat(number, stringResource(if (mbps) R.string.live_unit_mbps else R.string.live_unit_kbps))
            }
            stats.viewers?.let { viewers ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    ViewerIcon(color = colors.textSecondary, size = 14.dp)
                    Text(text = viewers.toString(), style = RemotePadTheme.type.button, color = colors.text)
                }
            }
            when (health) {
                LiveHealth.DEGRADED -> StatusWord(stringResource(R.string.live_capsule_weak))
                LiveHealth.FAILED -> StatusWord(stringResource(R.string.live_capsule_down))
                else -> Unit
            }
        }
    }
}

@Composable
private fun StatusWord(text: String) {
    Text(
        text = displayCase(text),
        style = RemotePadTheme.type.label.localized(),
        color = RemotePadTheme.colors.text,
    )
}

/** 膠囊壓在遊戲畫面上，留一點透明度看得到底下的畫面（同串流頁資料條 surface @ 0.85）。 */
private const val CAPSULE_ALPHA = 0.85f
