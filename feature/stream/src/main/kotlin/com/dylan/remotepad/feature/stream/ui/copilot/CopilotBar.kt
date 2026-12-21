package com.dylan.remotepad.feature.stream.ui.copilot

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.dylan.remotepad.core.copilot.client.CopilotError
import com.dylan.remotepad.core.input.layout.PadLayout
import com.dylan.remotepad.core.input.layout.boxIn
import com.dylan.remotepad.core.ui.components.TextActionButton
import com.dylan.remotepad.core.ui.insets.avoidCutoutAndGestures
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.localized
import com.dylan.remotepad.feature.stream.R
import com.dylan.remotepad.feature.stream.session.CopilotUiState
import kotlinx.coroutines.delay

/** 答完多久自動淡出（docs/23/01 §3.1）。 */
private const val AUTO_DISMISS_MILLIS = 8_000L

/** 展開卡片最多佔畫面多高（docs/23/06 §3.9）。 */
private const val EXPANDED_MAX_HEIGHT_FRACTION = 0.5f

/**
 * 底部字幕條（docs/23/06 §3.9）。
 *
 * - 收合：一到兩行回答、「推測」標籤、關閉；點一下或往上滑展開。答完 [AUTO_DISMISS_MILLIS] 淡出，
 *   答題中與展開時不計時。
 * - 展開：可捲動的完整回答（最高半個畫面）；往下滑收合。追問框已移除（追問改在攻略面板，docs/23/08 §2.3）。
 * - 錯誤：每種 [CopilotError] 一條文案；沒 key 與 key 被拒時附「去設定」（[onOpenSettings]）。
 * - TalkBack：整條是一個 Polite live region，描述是回答全文；答題中只報「想一下」，
 *   不然每一段串流進來都會被唸一次。
 *
 * 底 `surface` @ 0.85、文字 `body`、標籤 `label`；淡入淡出用主題的疊層時長（160／120ms）。
 * 邊襯避開挖孔、手勢區與導覽列；[bottomClearance] 讓它停在畫面手柄底排之上。
 */
@Composable
internal fun CopilotBar(
    state: CopilotUiState,
    visible: Boolean,
    width: Dp,
    bottomClearance: Dp,
    onDismiss: () -> Unit,
    onExpand: () -> Unit,
    onCollapse: () -> Unit,
    /** 「去設定」：導到 AI 副駕駛設定頁，由呼叫端決定怎麼導。 */
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val motion = RemotePadTheme.motion
    val dismiss by rememberUpdatedState(onDismiss)
    LaunchedEffect(visible, state.answerSerial, state.answering, state.expanded) {
        if (!visible || state.answering || state.expanded) return@LaunchedEffect
        delay(AUTO_DISMISS_MILLIS)
        dismiss()
    }
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(motion.overlayInMillis)),
        exit = fadeOut(tween(motion.overlayOutMillis)),
        modifier = modifier,
    ) {
        Box(
            modifier = Modifier
                .avoidCutoutAndGestures()
                .windowInsetsPadding(WindowInsets.navigationBars)
                .windowInsetsPadding(WindowInsets(bottom = bottomClearance))
                .padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            if (state.expanded) {
                ExpandedCard(
                    state = state,
                    width = width,
                    onCollapse = onCollapse,
                    onDismiss = onDismiss,
                    onOpenSettings = onOpenSettings,
                )
            } else {
                CollapsedBar(
                    state = state,
                    width = width,
                    onExpand = onExpand,
                    onDismiss = onDismiss,
                    onOpenSettings = onOpenSettings,
                )
            }
        }
    }
}

@Composable
private fun CollapsedBar(
    state: CopilotUiState,
    width: Dp,
    onExpand: () -> Unit,
    onDismiss: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val colors = RemotePadTheme.colors
    val shapes = RemotePadTheme.shapes
    val expand by rememberUpdatedState(onExpand)
    val error = state.error
    val canExpand = error == null && state.answer.isNotEmpty()
    val expandLabel = stringResource(R.string.copilot_bar_expand)
    Row(
        modifier = Modifier
            .width(width)
            .swallowTouches()
            .background(colors.surface.copy(alpha = SURFACE_ALPHA), shapes.panel)
            .then(
                if (canExpand) {
                    Modifier
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClickLabel = expandLabel,
                            role = Role.Button,
                            onClick = onExpand,
                        )
                        .pointerInput(Unit) {
                            // 往上滑展開：累積到一定距離才算，避免點擊時的手抖
                            var travelled = 0f
                            detectVerticalDragGestures(
                                onDragStart = { travelled = 0f },
                                onVerticalDrag = { change, dy ->
                                    travelled += dy
                                    if (travelled < -SWIPE_THRESHOLD_PX) {
                                        change.consume()
                                        travelled = 0f
                                        expand()
                                    }
                                },
                            )
                        }
                } else {
                    Modifier
                },
            )
            .padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (state.guess && error == null) GuessTag()
        Box(modifier = Modifier.weight(1f).copilotSemantics(state)) {
            when {
                error != null -> Text(
                    text = stringResource(errorTextRes(error)),
                    style = RemotePadTheme.type.body.localized(),
                    color = colors.text,
                )

                state.answer.isEmpty() -> Thinking()

                else -> Text(
                    text = state.answer,
                    style = RemotePadTheme.type.body.localized(),
                    color = colors.text,
                    maxLines = COLLAPSED_LINES,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (error != null && error.needsSettings()) {
            TextActionButton(text = stringResource(R.string.copilot_open_settings), onClick = onOpenSettings)
        }
        CloseButton(onClick = onDismiss)
    }
}

@Composable
private fun ExpandedCard(
    state: CopilotUiState,
    width: Dp,
    onCollapse: () -> Unit,
    onDismiss: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val colors = RemotePadTheme.colors
    val shapes = RemotePadTheme.shapes
    val collapse by rememberUpdatedState(onCollapse)
    val maxHeight = (LocalConfiguration.current.screenHeightDp * EXPANDED_MAX_HEIGHT_FRACTION).dp
    val error = state.error
    Column(
        modifier = Modifier
            .width(width)
            .heightIn(max = maxHeight)
            .swallowTouches()
            .background(colors.surface.copy(alpha = SURFACE_ALPHA), shapes.panel)
            .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        // 表頭：標籤、收起、關閉；在這一條往下滑也是收起
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .pointerInput(Unit) {
                    var travelled = 0f
                    detectVerticalDragGestures(
                        onDragStart = { travelled = 0f },
                        onVerticalDrag = { change, dy ->
                            travelled += dy
                            if (travelled > SWIPE_THRESHOLD_PX) {
                                change.consume()
                                travelled = 0f
                                collapse()
                            }
                        },
                    )
                },
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (state.guess && error == null) GuessTag()
            Box(modifier = Modifier.weight(1f))
            TextActionButton(text = stringResource(R.string.copilot_bar_collapse), onClick = onCollapse)
            CloseButton(onClick = onDismiss)
        }
        Box(
            modifier = Modifier
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState())
                .padding(end = 8.dp),
        ) {
            Box(modifier = Modifier.copilotSemantics(state)) {
                when {
                    error != null -> Text(
                        text = stringResource(errorTextRes(error)),
                        style = RemotePadTheme.type.body.localized(),
                        color = colors.text,
                    )

                    state.answer.isEmpty() -> Thinking()

                    else -> Text(
                        text = state.answer,
                        style = RemotePadTheme.type.body.localized(),
                        color = colors.text,
                    )
                }
            }
        }
        if (error != null && error.needsSettings()) {
            TextActionButton(text = stringResource(R.string.copilot_open_settings), onClick = onOpenSettings)
        }
    }
}

/** 「推測」標籤：遊戲名不明、模型自己從畫面猜的時候（docs/23/06 §3.5）。 */
@Composable
private fun GuessTag() {
    val colors = RemotePadTheme.colors
    val shapes = RemotePadTheme.shapes
    Text(
        text = stringResource(R.string.copilot_bar_guess),
        style = RemotePadTheme.type.label.localized(),
        color = colors.primaryBright,
        maxLines = 1,
        modifier = Modifier
            .border(shapes.hairline, colors.primaryBright, shapes.small)
            .padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

@Composable
private fun Thinking() {
    val colors = RemotePadTheme.colors
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CircularProgressIndicator(
            modifier = Modifier.size(RemotePadDimens.iconRow),
            color = colors.primary,
            strokeWidth = 2.dp,
        )
        Text(
            text = stringResource(R.string.copilot_bar_thinking),
            style = RemotePadTheme.type.body.localized(),
            color = colors.textSecondary,
        )
    }
}

/**
 * TalkBack（§3.9）：答完才把全文交給 live region，答題中固定報「想一下」，
 * 不然串流的每一段都會觸發一次朗讀。
 */
@Composable
private fun Modifier.copilotSemantics(state: CopilotUiState): Modifier {
    val description = when {
        state.error != null -> stringResource(errorTextRes(state.error))
        state.answering || state.answer.isEmpty() -> stringResource(R.string.copilot_bar_thinking)
        state.guess -> stringResource(R.string.copilot_bar_guess) + ": " + state.answer
        else -> state.answer
    }
    // clearAndSet：把底下 Text 自己的語意換掉，不然 TalkBack 會把回答唸兩次
    return clearAndSetSemantics {
        liveRegion = LiveRegionMode.Polite
        contentDescription = description
    }
}

/** 每種錯誤一條字幕條文案（§3.3）。 */
internal fun errorTextRes(error: CopilotError): Int = when (error) {
    CopilotError.NoKey -> R.string.copilot_bar_error_no_key
    CopilotError.Unauthorized -> R.string.copilot_bar_error_unauthorized
    CopilotError.RateLimited -> R.string.copilot_bar_error_rate_limited
    CopilotError.Timeout -> R.string.copilot_bar_error_timeout
    CopilotError.Network -> R.string.copilot_bar_error_network
    CopilotError.Refused -> R.string.copilot_bar_error_refused
    is CopilotError.Server -> R.string.copilot_bar_error_server
    is CopilotError.Malformed -> R.string.copilot_bar_error_malformed
    is CopilotError.Unknown -> R.string.copilot_bar_error_unknown
    CopilotError.SearchDisabled -> R.string.copilot_bar_error_search_disabled
}

/** 沒 key 與 key 被拒：附「去設定」。 */
internal fun CopilotError.needsSettings(): Boolean = this == CopilotError.NoKey || this == CopilotError.Unauthorized

/**
 * 字幕條底邊要離畫面底多遠，才不會壓到畫面手柄的底排控件（像素）。
 *
 * [PadLayout] 的座標是比例：`centerX` 對畫布寬、`centerY` 對畫布高、`size` 對短邊，畫布就是串流頁的
 * 整個根節點（PadCanvas 是 fillMaxSize）。所以這裡用根節點尺寸換算成盒子，找出「落在畫面下方 1/4、
 * 而且和字幕條水平範圍重疊」的控件裡最高的上緣，字幕條停在它上面 [gapPx]。
 * 兩側的搖桿與面鍵不和字幕條重疊就不算，不然字幕條會被推到畫面中間。
 *
 * @return 0 代表沒有要避的控件（手柄沒畫、精簡模式、底下是空的）；最多推到畫面高的 35%。
 */
internal fun copilotPadClearance(
    layout: PadLayout?,
    canvasWidth: Float,
    canvasHeight: Float,
    barWidth: Float,
    gapPx: Float,
): Float {
    if (layout == null || canvasWidth <= 0f || canvasHeight <= 0f) return 0f
    val left = (canvasWidth - barWidth) / 2f
    val right = left + barWidth
    var top = canvasHeight
    for (control in layout.activeControls) {
        if (control.centerY < BOTTOM_ROW_MIN_CENTER_Y) continue
        val box = control.boxIn(canvasWidth, canvasHeight)
        if (box.right < left || box.left > right) continue
        if (box.top < top) top = box.top
    }
    if (top >= canvasHeight) return 0f
    return (canvasHeight - top + gapPx).coerceAtMost(canvasHeight * MAX_CLEARANCE_FRACTION)
}

/** 中心落在畫面下方 1/4 的控件才算「底排」。 */
private const val BOTTOM_ROW_MIN_CENTER_Y = 0.75f
private const val MAX_CLEARANCE_FRACTION = 0.35f
private const val COLLAPSED_LINES = 2
private const val SWIPE_THRESHOLD_PX = 24f
