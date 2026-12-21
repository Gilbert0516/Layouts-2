package com.dylan.remotepad.core.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontSynthesis
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewParameter
import androidx.compose.ui.unit.dp
import com.dylan.remotepad.core.ui.preview.PreviewContainer
import com.dylan.remotepad.core.ui.preview.ThemeProvider
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.SquareShape
import com.dylan.remotepad.core.ui.theme.UiTheme
import com.dylan.remotepad.core.ui.theme.displayCase
import com.dylan.remotepad.core.ui.theme.localized

/**
 * 數據儀表單格（05 §7）：小標 + 數字 + 單位。
 *
 * Hud 每格底為 `background` 並在左側加 2dp 色條；Mecha 由 [StatTileRow] 統一畫外框。
 *
 * @param highlighted Hud 用來標示「目前值」的那一格。
 */
@Composable
fun StatTile(
    label: String,
    number: String,
    numberUnit: String?,
    modifier: Modifier = Modifier,
    highlighted: Boolean = false,
) {
    val colors = RemotePadTheme.colors
    val hudStyle = colors.hasGlow

    Row(
        modifier = modifier
            .then(if (hudStyle) Modifier.background(colors.background, SquareShape) else Modifier)
            .height(IntrinsicSize.Min),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (hudStyle) {
            Box(
                Modifier
                    .width(2.dp)
                    .fillMaxHeight()
                    .background(if (highlighted) colors.primaryBright else colors.outline)
            )
        }
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = displayCase(label),
                style = RemotePadTheme.type.label.localized(),
                color = colors.textMuted,
            )
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    text = number,
                    style = RemotePadTheme.type.number.copy(fontSynthesis = FontSynthesis.None),
                    color = if (highlighted) colors.primaryBright else colors.text,
                )
                if (!numberUnit.isNullOrEmpty()) {
                    Text(
                        text = numberUnit,
                        style = RemotePadTheme.type.numberUnit,
                        color = colors.textMuted,
                    )
                }
            }
        }
    }
}

/**
 * 三格一排的數據儀表（05 §7）。
 * Mecha 三格共用一個 1dp `outline` 外框，格間 1dp 分隔；Hud 由每格自己畫底與色條。
 */
@Composable
fun StatTileRow(
    tiles: List<StatTileData>,
    modifier: Modifier = Modifier,
    highlightedIndex: Int = -1,
) {
    val colors = RemotePadTheme.colors
    val shapes = RemotePadTheme.shapes
    val framed = !colors.hasGlow

    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .then(
                if (framed) {
                    Modifier.border(shapes.hairline, colors.outline, shapes.row)
                } else {
                    Modifier
                }
            ),
        horizontalArrangement = if (framed) Arrangement.Start else Arrangement.spacedBy(8.dp),
    ) {
        tiles.forEachIndexed { i, tile ->
            if (framed && i > 0) {
                Box(
                    Modifier
                        .width(shapes.hairline)
                        .fillMaxHeight()
                        .background(colors.outline)
                )
            }
            StatTile(
                label = tile.label,
                number = tile.number,
                numberUnit = tile.numberUnit,
                highlighted = i == highlightedIndex,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/** 一格儀表的資料。 */
data class StatTileData(
    val label: String,
    val number: String,
    val numberUnit: String? = null,
)

@Preview(name = "StatTileRow", showBackground = true)
@Composable
private fun StatTilePreview(@PreviewParameter(ThemeProvider::class) theme: UiTheme) {
    PreviewContainer(theme) {
        StatTileRow(
            tiles = listOf(
                StatTileData("Ping", "18", "MS"),
                StatTileData("Bitrate", "12", "Mbps"),
                StatTileData("Frame", "60", "fps"),
            ),
            highlightedIndex = 0,
        )
    }
}
