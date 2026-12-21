package com.dylan.remotepad.feature.live.setup

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.dylan.remotepad.core.live.api.LiveOrientation
import com.dylan.remotepad.core.live.platform.LiveDestination
import com.dylan.remotepad.core.ui.components.TextActionButton
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.feature.live.R
import com.dylan.remotepad.feature.live.ui.LiveBodyText
import com.dylan.remotepad.feature.live.ui.LiveSectionTitle
import com.dylan.remotepad.feature.live.ui.LiveToggleRow

/**
 * 「再加一個平台」與「同時推直式到 <目的地>」（docs/28 §5.3 同播與雙格式，Pro）。
 * 精靈第 3 步與首頁一鍵確認框共用。
 *
 * 用開關列而不是下拉選單：已存的目的地通常只有兩三個，一眼看完、一下就選好。
 * 第二個平台同時只能有一個（開另一個就換掉前一個），直式那一路也是。
 * 沒解鎖時整段收成一列 PRO，點了開付費牆（docs/28 §9.7：付費牆只在使用者主動點 Pro 功能時出現）。
 *
 * @param onSetupNew 「設定另一個平台」：走一次精靈第 1、2 步再回來；確認框沒有這條路時傳 null
 */
@Composable
internal fun ExtraOutputsSection(
    orientation: LiveOrientation,
    secondId: String?,
    dualId: String?,
    secondCandidates: List<LiveDestination>,
    dualCandidates: List<LiveDestination>,
    simulcastUnlocked: Boolean,
    dualUnlocked: Boolean,
    platformName: (LiveDestination) -> String,
    onSecond: (id: String, on: Boolean) -> Unit,
    onDual: (id: String, on: Boolean) -> Unit,
    onLockedSecond: () -> Unit,
    onLockedDual: () -> Unit,
    modifier: Modifier = Modifier,
    onSetupNew: ((ExtraSlot) -> Unit)? = null,
) {
    // 沒有別的目的地、也沒有「設定另一個平台」可走時，這一段什麼都做不了，不畫
    val nothingToOffer = secondCandidates.isEmpty() && dualCandidates.isEmpty() && onSetupNew == null
    if (nothingToOffer && simulcastUnlocked) return
    val vertical = orientation == LiveOrientation.LANDSCAPE
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(RemotePadDimens.labelGap)) {
        LiveSectionTitle(stringResource(R.string.live_extra_section))
        if (!simulcastUnlocked) {
            LiveToggleRow(
                title = stringResource(R.string.live_extra_locked),
                subtitle = stringResource(R.string.live_extra_hint),
                checked = false,
                onCheckedChange = {},
                locked = true,
                onLocked = onLockedSecond,
            )
        } else {
            secondCandidates.forEach { d ->
                LiveToggleRow(
                    title = d.label,
                    subtitle = platformName(d),
                    checked = d.id == secondId,
                    onCheckedChange = { on -> onSecond(d.id, on) },
                )
            }
            if (onSetupNew != null) {
                TextActionButton(text = stringResource(R.string.live_extra_setup_new), onClick = { onSetupNew(ExtraSlot.SECOND) })
            }
        }

        // 雙格式：另一個方向推到另一個平台（Twitch 橫式＋TikTok 直式是最常見的組合）
        if (!dualUnlocked) {
            LiveToggleRow(
                title = stringResource(if (vertical) R.string.live_dual_locked_vertical else R.string.live_dual_locked_landscape),
                subtitle = stringResource(R.string.live_dual_hint),
                checked = false,
                onCheckedChange = {},
                locked = true,
                onLocked = onLockedDual,
            )
        } else if (dualCandidates.isNotEmpty() || onSetupNew != null) {
            dualCandidates.forEach { d ->
                LiveToggleRow(
                    title = stringResource(if (vertical) R.string.live_dual_vertical_to else R.string.live_dual_landscape_to, d.label),
                    subtitle = platformName(d),
                    checked = d.id == dualId,
                    onCheckedChange = { on -> onDual(d.id, on) },
                )
            }
            if (dualId != null) LiveBodyText(stringResource(R.string.live_dual_hint))
            if (onSetupNew != null && dualId == null) {
                TextActionButton(
                    text = stringResource(if (vertical) R.string.live_dual_setup_vertical else R.string.live_dual_setup_landscape),
                    onClick = { onSetupNew(ExtraSlot.DUAL) },
                )
            }
        }
    }
}
