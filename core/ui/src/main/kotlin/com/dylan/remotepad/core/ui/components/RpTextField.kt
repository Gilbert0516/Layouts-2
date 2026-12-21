package com.dylan.remotepad.core.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewParameter
import androidx.compose.ui.unit.dp
import com.dylan.remotepad.core.ui.preview.PreviewContainer
import com.dylan.remotepad.core.ui.preview.ThemeProvider
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.UiTheme
import com.dylan.remotepad.core.ui.theme.displayCase
import com.dylan.remotepad.core.ui.theme.localized

/**
 * 輸入框（05 §7）：標籤在上、`body` 文字。
 * Hud 只有底線，聚焦轉 `primaryBright`；Mecha 全邊 1dp，聚焦轉 `primary`。
 * 錯誤態依 05 §8.1：線改 `error` 並在下方加一行說明。
 */
@Composable
fun RpTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    enabled: Boolean = true,
    isError: Boolean = false,
    errorText: String? = null,
    singleLine: Boolean = true,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    visualTransformation: VisualTransformation = VisualTransformation.None,
) {
    val colors = RemotePadTheme.colors
    val shapes = RemotePadTheme.shapes
    val interaction = rememberInteractionSource()
    val focused by interaction.collectIsFocusedAsState()

    val lineColor = when {
        isError -> colors.error
        focused -> colors.primaryBright
        else -> colors.outline
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = displayCase(label),
            style = RemotePadTheme.type.label.localized(),
            color = if (isError) colors.error else colors.textMuted,
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 44.dp)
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
                    }
                )
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            if (value.isEmpty() && placeholder != null) {
                Text(
                    text = placeholder,
                    style = RemotePadTheme.type.body.localized(),
                    color = colors.textMuted,
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                modifier = Modifier.fillMaxWidth(),
                enabled = enabled,
                singleLine = singleLine,
                textStyle = RemotePadTheme.type.body.localized().copy(color = colors.text),
                cursorBrush = SolidColor(colors.primaryBright),
                interactionSource = interaction,
                keyboardOptions = keyboardOptions,
                keyboardActions = keyboardActions,
                visualTransformation = visualTransformation,
            )
        }
        if (isError && !errorText.isNullOrEmpty()) {
            Text(
                text = errorText,
                style = RemotePadTheme.type.bodySmall.localized(),
                color = colors.error,
            )
        }
    }
}

@Preview(name = "RpTextField", showBackground = true)
@Composable
private fun RpTextFieldPreview(@PreviewParameter(ThemeProvider::class) theme: UiTheme) {
    PreviewContainer(theme) {
        RpTextField(
            value = "192.168.1.24",
            onValueChange = {},
            label = "Console address",
        )
        RpTextField(
            value = "",
            onValueChange = {},
            label = "Pairing code",
            placeholder = "8 digits",
            isError = true,
            errorText = "That code did not work.",
        )
    }
}
