package com.dylan.remotepad.feature.hosts.common

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.dylan.remotepad.core.ui.components.RpCheckIcon
import com.dylan.remotepad.core.ui.components.RpChevronEndIcon
import com.dylan.remotepad.core.ui.components.RpChevronIcon
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.carbonTexture
import com.dylan.remotepad.core.ui.theme.displayCase
import com.dylan.remotepad.core.ui.theme.localized

/**
 * 可點選的選項卡（05 §9「歡迎與精靈」「帳號」列）：標題 + 說明 +（選配）標籤 + 行尾提示圖示。
 * 主機清單、主機類型、韌體區間、帳號路徑共用同一張卡。
 *
 * 描邊與底色只代表「使用者已經選了這一張」。「建議」只掛 [tagText]，不描邊：
 * 以前建議卡也描主色邊，看起來和選中一模一樣，但 Next 還是灰的，使用者以為卡住了（實機回饋）。
 * 純說明、不能點的內容不要用這張卡，會被當成按鈕；歡迎頁那種說明用 `InfoItem`。
 *
 * 行尾圖示讓「這張可以點」一眼看得出來：選中打勾、可展開收合的畫上下箭頭、其餘畫行尾箭頭。
 *
 * 卡片本身不可點、動作放在卡內按鈕時（選主機步的「配對碼／免配對碼」），[onClick] 給 null、
 * 按鈕放進 [actions]：沒有行尾箭頭，整張卡就不會被誤認成按鈕。
 *
 * @param selected 使用者已選中；描主色邊、底色抬高、行尾打勾。
 * @param expanded 非 null 表示這是一張展開收合的群組卡，行尾畫上下箭頭；它不算選中。
 * @param actions 說明下方的按鈕列；null 時不畫。
 */
@Composable
fun ChoiceCard(
    title: String,
    description: String,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    expanded: Boolean? = null,
    tagText: String? = null,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    actions: (@Composable () -> Unit)? = null,
) {
    val colors = RemotePadTheme.colors
    val shapes = RemotePadTheme.shapes
    val interaction = remember { MutableInteractionSource() }
    val borderColor = if (selected) colors.primary else colors.outline
    val borderWidth = if (selected) shapes.border else shapes.hairline
    val alpha = if (enabled) 1f else colors.disabledAlpha

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(if (selected) colors.surfaceElevated else colors.surface, shapes.panel)
            .clip(shapes.panel)
            .carbonTexture()
            .border(borderWidth, borderColor, shapes.panel)
            .then(
                if (onClick != null) {
                    Modifier.clickable(
                        interactionSource = interaction,
                        indication = null,
                        enabled = enabled,
                        role = Role.Button,
                        onClick = onClick,
                    )
                } else {
                    Modifier
                },
            )
            .padding(RemotePadDimens.cardPadding),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(RemotePadDimens.labelGap),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title,
                style = RemotePadTheme.type.titleSmall.localized(),
                color = colors.text.copy(alpha = alpha),
                modifier = Modifier.weight(1f),
            )
            if (tagText != null) {
                Text(
                    text = displayCase(tagText),
                    style = RemotePadTheme.type.label.localized(),
                    color = colors.primaryBright.copy(alpha = alpha),
                )
            }
            if (onClick != null) {
                val muted = colors.textMuted.copy(alpha = alpha)
                when {
                    selected -> RpCheckIcon(color = colors.primaryBright)
                    expanded != null -> RpChevronIcon(pointingDown = !expanded, color = muted)
                    else -> RpChevronEndIcon(color = muted)
                }
            }
        }
        Text(
            text = description,
            style = RemotePadTheme.type.bodySmall.localized(),
            color = colors.textSecondary.copy(alpha = alpha),
        )
        if (actions != null) {
            Spacer(modifier = Modifier.height(RemotePadDimens.labelGap))
            actions()
        }
    }
}
