package com.dylan.remotepad.feature.live.panel

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.dylan.remotepad.core.live.api.CameraShape
import com.dylan.remotepad.core.live.api.LiveOrientation
import com.dylan.remotepad.core.live.api.NormRect
import com.dylan.remotepad.core.live.engine.SceneSketch
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.localized
import com.dylan.remotepad.feature.live.R
import com.dylan.remotepad.feature.live.model.CameraPlacement
import com.dylan.remotepad.feature.live.ui.LiveSectionTitle

/**
 * 觀眾看到的畫面示意：一張照畫布比例縮小的圖，畫出遊戲、鏡頭、浮水印各在哪（docs/28 §5.1）。
 *
 * 開播前沒有真畫面；直播中手機上看到的是遊戲本身，也不是合成後送出去的那一張。沒有這張圖，
 * 版面與浮水印的角落只能開播後請別人幫忙看。位置由 core 算（[SceneSketch]），跟引擎合成用同一套。
 * 只看不能拖：鏡頭的位置在鏡頭那一區的小畫布上調。
 */
@Composable
internal fun SceneSketchView(sketch: SceneSketch, orientation: LiveOrientation) {
    val colors = RemotePadTheme.colors
    val shapes = RemotePadTheme.shapes
    val description = stringResource(R.string.live_sketch_cd)
    val gameColor = colors.surfaceElevated
    val cameraColor = colors.primaryBright
    val watermarkColor = colors.accent
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        LiveSectionTitle(stringResource(R.string.live_sketch_title))
        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Canvas(
                // 跟鏡頭位置的小畫布同樣大小，上下兩張對得起來
                modifier = Modifier
                    .widthIn(max = if (orientation == LiveOrientation.PORTRAIT) 120.dp else 320.dp)
                    .heightIn(max = 220.dp)
                    .fillMaxWidth()
                    .aspectRatio(CameraPlacement.canvasAspect(orientation))
                    .background(colors.immersiveBackground, shapes.small)
                    .border(shapes.hairline, colors.outline, shapes.small)
                    .semantics { contentDescription = description },
            ) {
                val stroke = shapes.iconStroke.toPx()
                // 模糊鋪底：遊戲那一塊以外不是黑的
                if (sketch.gameBackdrop) drawRect(gameColor.copy(alpha = 0.35f))
                block(sketch.game, gameColor, radius = 0f)
                block(sketch.game, colors.outline, radius = 0f, stroke = stroke)
                sketch.chat?.let { block(it, colors.textMuted, radius = stroke * 2, stroke = stroke) }
                sketch.camera?.let { rect ->
                    if (sketch.cameraShape == CameraShape.CIRCLE) {
                        drawOval(colors.primaryContainer, rect.topLeft(size), rect.extent(size))
                        drawOval(cameraColor, rect.topLeft(size), rect.extent(size), style = Stroke(stroke))
                    } else {
                        val radius = if (sketch.cameraShape == CameraShape.ROUNDED) stroke * 2 else 0f
                        block(rect, colors.primaryContainer, radius)
                        block(rect, cameraColor, radius, stroke = stroke)
                    }
                }
                // 浮水印實際上很小（高約短邊的 5%），照比例畫；用強調色才找得到
                sketch.watermark?.let { block(it, watermarkColor, radius = stroke) }
            }
        }
        SketchLegend(
            buildList {
                add(gameColor to stringResource(R.string.live_sketch_game))
                if (sketch.camera != null) add(cameraColor to stringResource(R.string.live_camera_section))
                if (sketch.watermark != null) add(watermarkColor to stringResource(R.string.live_watermark_section))
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SketchLegend(items: List<Pair<Color, String>>) {
    val colors = RemotePadTheme.colors
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        items.forEach { (color, label) ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .background(color, CircleShape)
                        .border(RemotePadTheme.shapes.hairline, colors.outline, CircleShape),
                )
                Text(text = label, style = RemotePadTheme.type.bodySmall.localized(), color = colors.textSecondary)
            }
        }
    }
}

private fun NormRect.topLeft(size: Size): Offset = Offset(left * size.width, top * size.height)

private fun NormRect.extent(size: Size): Size = Size(width * size.width, height * size.height)

private fun DrawScope.block(rect: NormRect, color: Color, radius: Float, stroke: Float? = null) {
    drawRoundRect(
        color = color,
        topLeft = rect.topLeft(size),
        size = rect.extent(size),
        cornerRadius = CornerRadius(radius),
        style = if (stroke != null) Stroke(stroke) else androidx.compose.ui.graphics.drawscope.Fill,
    )
}
