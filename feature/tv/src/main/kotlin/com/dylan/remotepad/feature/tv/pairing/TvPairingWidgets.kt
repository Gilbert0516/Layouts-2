package com.dylan.remotepad.feature.tv.pairing

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.displayCase
import com.dylan.remotepad.core.ui.theme.localized
import com.dylan.remotepad.feature.tv.R
import com.dylan.remotepad.feature.tv.ui.TvFocusSurface
import com.dylan.remotepad.feature.tv.ui.tvFocusColor

/**
 * 等下一幀再要焦點。
 *
 * 剛切換步驟或剛長出來的元件，這一幀還沒掛上 [FocusRequester]，直接要會丟例外；
 * 元件停用時也要不到，這兩種都安靜放棄，不讓整頁崩掉。
 */
internal suspend fun FocusRequester.requestFocusNextFrame() {
    withFrameNanos { }
    runCatching { requestFocus() }
}

/** 進入畫面（或 [key] 改變）時把焦點放到 [requester]。 */
@Composable
internal fun FocusOnEnter(requester: FocusRequester, key: Any? = Unit) {
    LaunchedEffect(requester, key) { requester.requestFocusNextFrame() }
}

/** 標題加一行說明的選項卡（主機類型、帳號選項、已存帳號）。 */
@Composable
internal fun TvChoiceCard(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    description: String? = null,
    selected: Boolean = false,
    enabled: Boolean = true,
) {
    val colors = RemotePadTheme.colors
    TvFocusSurface(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        selected = selected,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .alpha(if (enabled) 1f else colors.disabledAlpha)
                .padding(RemotePadDimens.cardPadding),
            verticalArrangement = Arrangement.spacedBy(RemotePadDimens.base),
        ) {
            Text(
                text = title,
                style = RemotePadTheme.type.titleSmall.localized(),
                color = if (selected) colors.primaryBright else colors.text,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (description != null) {
                Text(
                    text = description,
                    style = RemotePadTheme.type.bodySmall.localized(),
                    color = colors.textSecondary,
                )
            }
        }
    }
}

/** 配對碼／主機密碼的顯示格；[active] 代表數字盤正在輸入這一格。 */
@Composable
internal fun TvCodeSlot(
    label: String,
    value: String,
    active: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val colors = RemotePadTheme.colors
    TvFocusSurface(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        enabled = enabled,
        selected = active,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(RemotePadDimens.cardPadding),
            verticalArrangement = Arrangement.spacedBy(RemotePadDimens.base),
        ) {
            Text(
                text = displayCase(label),
                style = RemotePadTheme.type.label.localized(),
                color = colors.textMuted,
            )
            Text(
                text = value,
                style = RemotePadTheme.type.number,
                color = if (active) colors.primaryBright else colors.textSecondary,
                maxLines = 1,
            )
        }
    }
}

/**
 * D-Pad 可操作的數字盤。
 *
 * TV 遙控器常常沒有數字鍵，系統的數字鍵盤又會蓋住整個畫面、看不到主機給的碼；
 * 自己畫一塊，焦點上下左右就能打完 8 碼。
 */
@Composable
internal fun TvDigitPad(
    onKey: (TvPadKey) -> Unit,
    firstKeyFocus: FocusRequester,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val colors = RemotePadTheme.colors
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(RemotePadDimens.labelGap),
    ) {
        TvPairingRules.padRows.forEachIndexed { rowIndex, row ->
            Row(horizontalArrangement = Arrangement.spacedBy(RemotePadDimens.labelGap)) {
                row.forEachIndexed { columnIndex, key ->
                    val keyModifier = Modifier
                        .size(width = PAD_KEY_WIDTH, height = PAD_KEY_HEIGHT)
                        .let { if (rowIndex == 0 && columnIndex == 0) it.focusRequester(firstKeyFocus) else it }
                    TvFocusSurface(
                        onClick = { onKey(key) },
                        modifier = keyModifier,
                        enabled = enabled,
                    ) {
                        Text(
                            text = padKeyLabel(key),
                            style = if (key is TvPadKey.Digit) {
                                RemotePadTheme.type.title
                            } else {
                                RemotePadTheme.type.label.localized()
                            },
                            color = if (enabled) colors.text else colors.textMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.align(Alignment.Center),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun padKeyLabel(key: TvPadKey): String = when (key) {
    is TvPadKey.Digit -> key.value.toString()
    TvPadKey.Delete -> stringResource(R.string.tv_pairing_pad_delete)
    TvPadKey.Clear -> stringResource(R.string.tv_pairing_pad_clear)
}

/**
 * TV 的單行輸入框。
 *
 * - 焦點經過時不自動叫出鍵盤：TV 的輸入法多半是全螢幕，D-Pad 只是路過就被蓋住整頁。
 *   按確認鍵（DPAD_CENTER）才叫出，這是 BasicTextField 在 D-Pad 裝置上的內建行為。
 * - 有些遙控器的確認鍵送的是 Enter；實體按鍵的 Enter 這裡補一次叫出鍵盤，
 *   輸入法自己送回來的 Enter（虛擬裝置）則當成「完成」。
 * - 輸入法的「完成」鍵收起鍵盤並呼叫 [onDone]，由呼叫端決定要不要前進。
 * - 上下左右離開輸入框也是 BasicTextField 內建，不必另外攔。
 */
@Composable
internal fun TvTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    isError: Boolean = false,
    errorText: String? = null,
    keyboardType: KeyboardType = KeyboardType.Text,
) {
    val colors = RemotePadTheme.colors
    val shapes = RemotePadTheme.shapes
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val keyboard = LocalSoftwareKeyboardController.current
    val lineColor = when {
        isError -> colors.error
        focused -> tvFocusColor()
        else -> colors.outline
    }
    val lineWidth = if (focused) shapes.focusWidth else shapes.hairline

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(RemotePadDimens.base),
    ) {
        Text(
            text = displayCase(label),
            style = RemotePadTheme.type.label.localized(),
            color = if (isError) colors.error else colors.textMuted,
        )
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier
                .fillMaxWidth()
                .onPreviewKeyEvent { event ->
                    val isEnter = event.key == Key.Enter || event.key == Key.NumPadEnter
                    if (isEnter && event.type == KeyEventType.KeyUp) {
                        val fromInputMethod = event.nativeKeyEvent.device?.isVirtual ?: true
                        if (fromInputMethod) {
                            keyboard?.hide()
                            onDone()
                        } else {
                            keyboard?.show()
                        }
                    }
                    isEnter
                },
            singleLine = true,
            textStyle = RemotePadTheme.type.body.localized().copy(color = colors.text),
            cursorBrush = SolidColor(colors.primaryBright),
            interactionSource = interaction,
            keyboardOptions = KeyboardOptions(
                keyboardType = keyboardType,
                imeAction = ImeAction.Done,
                showKeyboardOnFocus = false,
            ),
            keyboardActions = KeyboardActions(
                onDone = {
                    keyboard?.hide()
                    onDone()
                },
            ),
            decorationBox = { innerTextField ->
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = RemotePadDimens.minTouch)
                        .background(colors.surfaceElevated, shapes.field)
                        .border(lineWidth, lineColor, shapes.field)
                        .padding(horizontal = FIELD_PADDING_H, vertical = RemotePadDimens.labelGap),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (value.isEmpty() && placeholder != null) {
                        Text(
                            text = placeholder,
                            style = RemotePadTheme.type.body.localized(),
                            color = colors.textMuted,
                        )
                    }
                    innerTextField()
                }
            },
        )
        if (isError && !errorText.isNullOrEmpty()) {
            Text(
                text = errorText,
                style = RemotePadTheme.type.bodySmall.localized(),
                color = colors.error,
            )
        }
    }
}

/** 數字盤鍵的尺寸：遙控器上要一眼看出焦點在哪一顆，比手機的最小點擊區大一截。 */
private val PAD_KEY_WIDTH = 88.dp
private val PAD_KEY_HEIGHT = 52.dp

/** 輸入框左右內距（與 core-ui 的 RpTextField 相同）。 */
private val FIELD_PADDING_H = 12.dp
