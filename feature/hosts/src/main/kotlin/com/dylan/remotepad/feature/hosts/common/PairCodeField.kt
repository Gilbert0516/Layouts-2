package com.dylan.remotepad.feature.hosts.common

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
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.dylan.remotepad.core.ui.components.SecondaryButton
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.displayCase
import com.dylan.remotepad.core.ui.theme.localized
import com.dylan.remotepad.feature.hosts.R

/**
 * 配對碼欄位（實機回饋 二-9，§4-1 已定案不做相機掃描）。
 *
 * 和一般 [com.dylan.remotepad.core.ui.components.RpTextField] 的差別只有兩點，都是為了
 * 「照著主機畫面抄 8 位數字」這件事：
 * - 大字等寬並分成 4+4 顯示，眼睛在主機畫面與手機之間來回時不會抄錯位；
 *   分組只是顯示，[value] 一路都是純數字，送出時不必再去空格。
 * - 旁邊一顆貼上鍵，給「用另一台裝置把碼傳過來」的人；只認連續 8 位數字。
 *
 * 欄位與貼上鍵都撐到 48dp 以上（05 §10 點擊區）。
 */
@Composable
fun PairCodeField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    placeholder: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val context = LocalContext.current
    val colors = RemotePadTheme.colors
    val shapes = RemotePadTheme.shapes
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val lineColor = if (focused) colors.primaryBright else colors.outline

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = displayCase(label),
            style = RemotePadTheme.type.label.localized(),
            color = colors.textMuted,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(RemotePadDimens.labelGap),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = RemotePadDimens.minTouch)
                    .background(colors.surfaceElevated, shapes.field)
                    .then(
                        if (shapes.fieldFullBorder) {
                            Modifier.border(shapes.hairline, lineColor, shapes.field)
                        } else {
                            Modifier.drawBehind {
                                val y = size.height - shapes.hairline.toPx() / 2f
                                drawLine(
                                    lineColor,
                                    Offset(0f, y),
                                    Offset(size.width, y),
                                    strokeWidth = shapes.hairline.toPx(),
                                )
                            }
                        },
                    )
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (value.isEmpty()) {
                    Text(
                        text = placeholder,
                        style = RemotePadTheme.type.number.localized(),
                        color = colors.textMuted,
                    )
                }
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    modifier = Modifier.fillMaxWidth(),
                    enabled = enabled,
                    singleLine = true,
                    textStyle = RemotePadTheme.type.number.localized().copy(color = colors.text),
                    cursorBrush = SolidColor(colors.primaryBright),
                    interactionSource = interaction,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    visualTransformation = PairCodeTransformation,
                )
            }
            SecondaryButton(
                text = stringResource(R.string.hosts_wizard_pair_paste),
                onClick = { readClipboard(context)?.let(::pairCodeFrom)?.let(onValueChange) },
                modifier = Modifier.defaultMinSize(minHeight = RemotePadDimens.minTouch),
                enabled = enabled,
            )
        }
    }
}

/**
 * 剪貼簿裡的配對碼：先去掉空白與連字號，再抓一串「前後都不是數字」的 8 位數。
 *
 * 不直接把所有數字串起來截 8 位：主機型號、日期這類數字會混進來，抄錯的碼比沒抄到更難查。
 */
internal fun pairCodeFrom(text: String): String? =
    PAIR_CODE_PATTERN.find(text.replace(SEPARATORS, ""))?.value

/**
 * 只影響顯示的 4+4 分組：文字本身仍是 8 位純數字，送出前不必去空格。
 */
private val PairCodeTransformation = VisualTransformation { text ->
    val digits = text.text
    val grouped = if (digits.length > GROUP_SIZE) {
        digits.substring(0, GROUP_SIZE) + " " + digits.substring(GROUP_SIZE)
    } else {
        digits
    }
    TransformedText(
        AnnotatedString(grouped),
        object : OffsetMapping {
            override fun originalToTransformed(offset: Int): Int =
                if (offset <= GROUP_SIZE) offset else offset + 1

            override fun transformedToOriginal(offset: Int): Int =
                if (offset <= GROUP_SIZE) offset else offset - 1
        },
    )
}

private const val GROUP_SIZE = 4

private val SEPARATORS = Regex("[\\s\\-_.]")

private val PAIR_CODE_PATTERN = Regex("(?<!\\d)\\d{8}(?!\\d)")
