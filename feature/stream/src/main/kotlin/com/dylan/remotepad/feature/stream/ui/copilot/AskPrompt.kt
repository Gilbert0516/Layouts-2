package com.dylan.remotepad.feature.stream.ui.copilot

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.dylan.remotepad.core.ui.components.RpCloseIcon
import com.dylan.remotepad.core.ui.insets.avoidCutoutAndGestures
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.localized
import com.dylan.remotepad.feature.stream.R

/**
 * 底部語音提問列（docs/23/06 §3.2；docs/23/08 §2.3 起只剩語音回饋）：麥克風（按住）、辨識狀態、關閉。
 * 打字提問與「唸給我聽」已移除：打字改到攻略面板，口述畫面留在快捷面板與語音指令。
 *
 * 麥克風按住說話（[onMicDown]／[onMicUp]）；[listening] 時框裡顯示辨識到一半的 [partialText]
 * （還沒有字就是「正在聽…」）。[voiceEnabled] 為 false（沒有辨識服務或拒絕了權限）時不畫麥克風。
 * 底 `surface` @ 0.85（05 §9 串流疊層）；邊襯避開挖孔、手勢區與導覽列，
 * [bottomClearance] 讓它停在畫面手柄底排控件之上。
 */
@Composable
internal fun AskPrompt(
    listening: Boolean,
    /** 辨識到一半的文字；[listening] 時顯示。 */
    partialText: String,
    /** 要不要畫麥克風。 */
    voiceEnabled: Boolean,
    /** 上一段語音沒聽到：提示換成「沒聽到」。 */
    noSpeech: Boolean,
    /** 拒絕了麥克風權限：提示換成「麥克風沒開」。 */
    micDenied: Boolean,
    width: Dp,
    bottomClearance: Dp,
    onMicDown: () -> Unit,
    onMicUp: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = RemotePadTheme.colors
    val shapes = RemotePadTheme.shapes

    Box(
        modifier = modifier
            .avoidCutoutAndGestures()
            .windowInsetsPadding(WindowInsets.navigationBars)
            .windowInsetsPadding(WindowInsets(bottom = bottomClearance))
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Row(
            modifier = Modifier
                .width(width)
                .swallowTouches()
                .background(colors.surface.copy(alpha = SURFACE_ALPHA), shapes.panel)
                .padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (voiceEnabled) HoldMicButton(listening = listening, onDown = onMicDown, onUp = onMicUp)
            Box(
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 40.dp)
                    .background(colors.surfaceElevated, shapes.field)
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                val heard = listening && partialText.isNotBlank()
                Text(
                    text = when {
                        heard -> partialText
                        listening -> stringResource(R.string.copilot_prompt_listening)
                        micDenied -> stringResource(R.string.copilot_prompt_mic_denied)
                        noSpeech -> stringResource(R.string.copilot_prompt_no_speech)
                        else -> stringResource(R.string.copilot_prompt_mic)
                    },
                    style = RemotePadTheme.type.body.localized(),
                    color = when {
                        heard -> colors.text
                        listening -> colors.primaryBright
                        else -> colors.textMuted
                    },
                    maxLines = 1,
                    // 一邊說一邊長：留最新的那一段
                    overflow = if (heard) TextOverflow.StartEllipsis else TextOverflow.Ellipsis,
                )
            }
            CloseButton(onClick = onClose)
        }
    }
}

/** 按住說話的麥克風鍵：按下即回報，放開或手勢被取消都回報放開。攻略面板也用它。 */
@Composable
internal fun HoldMicButton(listening: Boolean, onDown: () -> Unit, onUp: () -> Unit) {
    val colors = RemotePadTheme.colors
    val shapes = RemotePadTheme.shapes
    val down by rememberUpdatedState(onDown)
    val up by rememberUpdatedState(onUp)
    val label = stringResource(R.string.copilot_prompt_mic)
    Box(
        modifier = Modifier
            .size(TOUCH)
            .semantics {
                contentDescription = label
                role = Role.Button
                // TalkBack 沒有「按住」：雙擊當成按一下放開，至少打得開提問列
                onClick {
                    down()
                    up()
                    true
                }
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown().consume()
                    down()
                    try {
                        waitForUpOrCancellation()?.consume()
                    } finally {
                        up()
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(CONTROL)
                .background(
                    if (listening) colors.primary.copy(alpha = LISTENING_FILL_ALPHA) else colors.surfaceElevated,
                    shapes.small,
                )
                .border(
                    shapes.border,
                    if (listening) colors.primaryBright else colors.outline,
                    shapes.small,
                ),
            contentAlignment = Alignment.Center,
        ) {
            CopilotVoiceIcon(color = if (listening) colors.primaryBright else colors.textSecondary)
        }
    }
}

@Composable
internal fun CloseButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val label = stringResource(R.string.copilot_close)
    Box(
        modifier = modifier
            .size(TOUCH)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        RpCloseIcon(color = RemotePadTheme.colors.textSecondary)
    }
}

/**
 * 吃掉落在疊層空白處的觸控：不吃的話手指會穿過去按到底下的畫面手柄，
 * 或被根節點當成長按再開一次提問列。排在其他手勢之外層，子元件照常先收到事件。
 *
 * 只吃 down 就夠：有這個 pointerInput，命中判定停在疊層，底下的手柄收不到；
 * 根節點的 detectTapGestures 只認沒被吃掉的 down，整個手勢都不會啟動。
 * move 不能吃：子元件的捲動在過 touch slop 前會在 Final 階段檢查事件被吃了沒，
 * 吃掉就放棄拖動（實機：攻略面板慢慢拖捲不動，只有快甩偶爾能捲）。
 */
internal fun Modifier.swallowTouches(): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false).consume()
    }
}

/** 05 §10：點擊區 48dp 下限，裡面的方框 34dp（與 HUD 鍵同尺寸）。 */
private val TOUCH = 48.dp
private val CONTROL = 34.dp
internal const val SURFACE_ALPHA = 0.85f
private const val LISTENING_FILL_ALPHA = 0.3f
