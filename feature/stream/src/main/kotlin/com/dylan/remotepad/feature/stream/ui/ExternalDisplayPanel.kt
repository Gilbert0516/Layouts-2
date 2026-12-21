package com.dylan.remotepad.feature.stream.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.dylan.remotepad.core.ui.components.TextActionButton
import com.dylan.remotepad.core.ui.insets.avoidCutoutAndGestures
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.localized
import com.dylan.remotepad.feature.stream.R

/**
 * 外接螢幕接管期間蓋住手機畫面的那一層（13 §6 批次 2）。
 *
 * 串流頁的 `StreamSurface` **刻意留在組合裡**，只是被這一層整個蓋住：拔線時解碼器才有一個
 * 現成的 Surface 可以立刻切回去，不必等 Compose 重組（見 `StreamSessionViewModel.phoneSurface`）。
 * 這一層畫在影片之上、虛擬手柄之下，所以手柄照常操作。
 *
 * 文字放在正中央：手柄的按鍵都在左右兩側，中間本來就是空的。
 */
@Composable
internal fun ExternalDisplayStage(modifier: Modifier = Modifier) {
    val colors = RemotePadTheme.colors
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(colors.immersiveBackground),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .avoidCutoutAndGestures()
                .widthIn(max = STAGE_MAX_WIDTH)
                .padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = stringResource(R.string.stream_external_stage_title),
                style = RemotePadTheme.type.bodySmall.localized(),
                color = colors.textSecondary,
                textAlign = TextAlign.Center,
            )
            Text(
                text = stringResource(R.string.stream_external_stage_body),
                style = RemotePadTheme.type.label.localized(),
                color = colors.textMuted,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/**
 * 偵測到外接螢幕但還沒購買（13 §4.4）。
 *
 * 文案刻意不寫成「功能被鎖住」：這一刻系統鏡像照常工作，使用者在電視上**看得到畫面**，
 * 只是虛擬手柄也一起鏡像過去了。Pro 買到的是「只有遊戲畫面過去、手柄留在手機上」的分離。
 */
@Composable
internal fun ExternalDisplayLockedBar(
    onUnlock: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = RemotePadTheme.colors
    Row(
        modifier = modifier
            .fillMaxWidth()
            .avoidCutoutAndGestures()
            .padding(horizontal = 14.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(R.string.stream_external_locked),
            style = RemotePadTheme.type.bodySmall.localized(),
            color = colors.textSecondary,
            modifier = Modifier.weight(1f, fill = false),
        )
        TextActionButton(
            text = stringResource(R.string.stream_external_locked_action),
            onClick = onUnlock,
        )
    }
}

/**
 * 第一次把畫面送上外接螢幕時的提示卡（13 §5.1）。
 *
 * 第一行只講一件事：**把電視切到遊戲模式**。電視自己的影像處理在普通模式下是 60 到 120ms，
 * 遊戲模式 10 到 30ms——這一項比我們能做的所有優化加起來影響都大，而且使用者一鍵就能解決。
 * 有線與無線的差別排在第二行，因為那是選擇題，不是一鍵能改的事。
 */
@Composable
internal fun ExternalDisplayHintCard(
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = RemotePadTheme.colors
    Column(
        modifier = modifier
            .avoidCutoutAndGestures()
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .widthIn(max = HINT_MAX_WIDTH)
            .clip(RoundedCornerShape(12.dp))
            .background(colors.surfaceElevated)
            .border(1.dp, colors.outline, RoundedCornerShape(12.dp))
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = stringResource(R.string.stream_external_hint_title),
            style = RemotePadTheme.type.bodySmall.localized(),
            color = colors.text,
        )
        Text(
            text = stringResource(R.string.stream_external_hint_body),
            style = RemotePadTheme.type.label.localized(),
            color = colors.textSecondary,
        )
        TextActionButton(
            text = stringResource(R.string.stream_external_hint_dismiss),
            onClick = onDismiss,
            modifier = Modifier.align(Alignment.End),
        )
    }
}

private val STAGE_MAX_WIDTH = 360.dp
private val HINT_MAX_WIDTH = 420.dp
