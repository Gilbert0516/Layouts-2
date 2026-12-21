package com.dylan.remotepad.feature.live.home

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dylan.remotepad.core.ui.components.PrimaryButton
import com.dylan.remotepad.core.ui.components.RpStatus
import com.dylan.remotepad.core.ui.components.StatusChip
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.carbonTexture
import com.dylan.remotepad.core.ui.theme.displayCase
import com.dylan.remotepad.core.ui.theme.localized
import com.dylan.remotepad.feature.live.R
import com.dylan.remotepad.feature.live.ui.LiveDot

/**
 * 首頁的直播卡（docs/28 §4.1）：常駐在主機清單上面，一台主機都沒有時也在。
 *
 * 跟主機卡同一套外觀與同一顆主色按鈕，直播和遠端遊玩在首頁平起平坐；原本塞在主機卡裡的次級「開播」
 * 不夠顯眼，沒主機時更是整個入口都不見。這張卡只管畫，按下去之後走哪條路（沒主機先提示去設定、
 * 有上次的目的地出確認框、否則進精靈）由首頁決定。
 *
 * @param lastDestinations 上次開播的目的地名稱；空的＝還沒播過，改放功能介紹
 * @param hostName 會從哪一台主機開播；只有一台（或沒有）時傳 null，不必多講
 * @param onAir 直播正在進行：標題旁掛「直播中」
 * @param enabled 直播進行中、正在交接、或首頁正在找主機時停用，免得同時開兩場
 */
@Composable
fun LiveHomeCard(
    lastDestinations: List<String>,
    hostName: String?,
    onAir: Boolean,
    enabled: Boolean,
    onGoLive: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = RemotePadTheme.colors
    val shapes = RemotePadTheme.shapes
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(colors.surface, shapes.panel)
            .clip(shapes.panel)
            .carbonTexture()
            .border(shapes.hairline, colors.outline, shapes.panel)
            .padding(RemotePadDimens.cardPadding),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // 紅點是「直播」的通用記號，整頁只有這裡用到這個顏色，一眼找得到
            LiveDot(color = colors.error, size = 10.dp)
            Text(
                text = displayCase(stringResource(R.string.live_home_card_title)),
                style = RemotePadTheme.type.title.localized(),
                color = colors.text,
                modifier = Modifier.weight(1f),
            )
            if (onAir) {
                StatusChip(text = stringResource(R.string.live_phase_publishing), status = RpStatus.READY)
            }
        }
        Text(
            text = if (lastDestinations.isEmpty()) {
                stringResource(R.string.live_home_card_body)
            } else {
                stringResource(
                    R.string.live_home_card_last,
                    lastDestinations.joinToString(stringResource(R.string.live_list_separator)),
                )
            },
            style = RemotePadTheme.type.bodySmall.localized(),
            color = colors.textSecondary,
            modifier = Modifier.fillMaxWidth(),
        )
        if (hostName != null) {
            Text(
                text = stringResource(R.string.live_home_card_host, hostName),
                style = RemotePadTheme.type.bodySmall.localized(),
                color = colors.textMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        PrimaryButton(
            text = stringResource(R.string.live_action_go_live),
            onClick = onGoLive,
            enabled = enabled,
            leading = { LiveDot(color = colors.onPrimary, size = 8.dp) },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
