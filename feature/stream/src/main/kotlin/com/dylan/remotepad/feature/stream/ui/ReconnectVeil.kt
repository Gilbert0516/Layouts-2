package com.dylan.remotepad.feature.stream.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.dylan.remotepad.core.ui.components.TextActionButton
import com.dylan.remotepad.core.ui.insets.avoidCutoutAndGestures
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.localized
import com.dylan.remotepad.feature.stream.R

/**
 * 重連遮罩（01 §5.5）：畫面凍結在最後一幀，上面蓋半透明 `surface`，
 * 中央進度圈 + 「Reconnecting (1/3)」+ 一行原因，另給一顆結束會話。
 */
@Composable
internal fun ReconnectVeil(
    attempt: Int,
    max: Int,
    reasonText: String,
    onEnd: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = RemotePadTheme.colors
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(colors.surface.copy(alpha = VEIL_ALPHA)),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .avoidCutoutAndGestures()
                .padding(RemotePadDimens.cardPadding),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(RemotePadDimens.labelGap),
        ) {
            CircularProgressIndicator(
                modifier = Modifier.width(RemotePadDimens.iconLarge),
                color = colors.primary,
            )
            Text(
                text = stringResource(R.string.stream_reconnecting, attempt, max),
                style = RemotePadTheme.type.titleSmall.localized(),
                color = colors.text,
                textAlign = TextAlign.Center,
            )
            Text(
                text = reasonText,
                style = RemotePadTheme.type.bodySmall.localized(),
                color = colors.textSecondary,
                textAlign = TextAlign.Center,
                modifier = Modifier.width(VEIL_TEXT_WIDTH),
            )
            TextActionButton(text = stringResource(R.string.stream_end_session), onClick = onEnd)
        }
    }
}

private const val VEIL_ALPHA = 0.85f
private val VEIL_TEXT_WIDTH = 280.dp
