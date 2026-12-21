package com.dylan.remotepad.core.live.chat

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.core.content.res.ResourcesCompat
import com.dylan.remotepad.core.live.engine.scene.BrandColors
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 聊天疊加與 alert 的點陣圖（docs/28 §5.1）。配色照場景卡片（`ScenePainter`、brand.json 的 Hud 主題）：
 * 品牌深色底、前景色字、品牌藍短槓、左上與右下的對角切角。
 *
 * 字級依畫布短邊等比，720p 與 1080p 看起來一樣大。聊天內文用系統字型（CJK、emoji 回退完整、小字好讀）；
 * alert 用品牌的 Chakra Petch Bold，缺字由系統回退。
 *
 * 產出一律 ARGB_8888、非 hardware；交出去之後不再改它，也不 recycle（`BitmapLayer` 的約定）。
 * 只在聊天執行緒上呼叫。
 */
internal class ChatPainters(private val context: Context) {

    private val displayTypeface: Typeface by lazy { loadFont("chakra_petch_bold") }

    private val namePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.DEFAULT_BOLD }
    private val bodyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.DEFAULT
        color = BrandColors.FG
    }
    private val panelPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    // ---- 聊天疊加 ----

    /** 依畫布短邊算的字級（1080p 約 28 px、720p 約 19 px）。 */
    fun chatTextSize(canvasShortSide: Int): Float = max(12f, canvasShortSide * CHAT_TEXT_RATIO)

    fun chatSpec(width: Int, height: Int, textSize: Float): ChatLayout.Spec = ChatLayout.Spec(
        width = width.toFloat(),
        height = height.toFloat(),
        padding = textSize * 0.6f,
        lineHeight = textSize * 1.32f,
        messageGap = textSize * 0.3f,
    )

    val measurer: TextMeasurer = TextMeasurer { text, name -> (if (name) namePaint else bodyPaint).measureText(text) }

    fun setChatTextSize(size: Float) {
        namePaint.textSize = size
        bodyPaint.textSize = size
        val shadow = max(1f, size * 0.08f)
        namePaint.setShadowLayer(shadow, 0f, shadow * 0.4f, BrandColors.SHADOW)
        bodyPaint.setShadowLayer(shadow, 0f, shadow * 0.4f, BrandColors.SHADOW)
    }

    /**
     * 畫一張 [width]×[height] 的聊天框。底板只畫在有字的那一段（由下往上長），上面留透明；
     * 底板的不透明度是 [opacity]（`chatOverlay.opacity`），字永遠是實色。
     */
    fun chat(
        width: Int,
        height: Int,
        layout: ChatLayoutResult,
        entries: List<OverlayEntry>,
        opacity: Float,
        spec: ChatLayout.Spec,
    ): Bitmap? {
        val top = layout.contentTop ?: return null
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)

        val alpha = (opacity.coerceIn(0f, 1f) * 255).roundToInt()
        if (alpha > 0) {
            panelPaint.color = (alpha shl 24) or (BrandColors.BG and 0x00FFFFFF)
            canvas.drawPath(cutCornerRect(0f, max(0f, top), width.toFloat(), height.toFloat(), spec.padding * 0.8f), panelPaint)
        }

        val fm = bodyPaint.fontMetrics
        val textHeight = fm.descent - fm.ascent
        val inset = (spec.lineHeight - textHeight) / 2f - fm.ascent
        for (line in layout.lines) {
            val baseline = line.top + inset
            val color = entries.getOrNull(line.entryIndex)?.nameColor ?: BrandColors.FG
            for (run in line.runs) {
                val paint = if (run.name) namePaint.also { it.color = color } else bodyPaint
                canvas.drawText(run.text, spec.padding + run.x, baseline, paint)
            }
        }
        return bmp
    }

    // ---- alert ----

    /**
     * 一張 alert 卡（完全不透明的那一階）：品牌深色底、左側品牌藍粗槓、一到兩行大字。
     * 寬度依字長，最寬畫布的 60%（`SceneGeometry.alertRect` 的上限，超過它會等比縮）。
     */
    fun alert(text: String, canvasWidth: Int, canvasHeight: Int): Bitmap {
        val short = min(canvasWidth, canvasHeight).coerceAtLeast(1).toFloat()
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = displayTypeface
            color = BrandColors.FG
            textSize = short * ALERT_TEXT_RATIO
        }
        val padX = paint.textSize * 0.9f
        val padY = paint.textSize * 0.55f
        val bar = max(3f, short * 0.008f)
        val maxTextWidth = (canvasWidth * 0.6f - padX * 2 - bar).toInt().coerceAtLeast(1)
        val natural = ceil(paint.measureText(text)).toInt()
        val textWidth = min(natural, maxTextWidth).coerceAtLeast(1)
        val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, textWidth)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setIncludePad(false)
            .setMaxLines(2)
            .setEllipsize(android.text.TextUtils.TruncateAt.END)
            .build()
        val contentWidth = (0 until layout.lineCount).maxOfOrNull { ceil(layout.getLineWidth(it)).toInt() } ?: textWidth
        val w = (bar + padX * 2 + contentWidth).roundToInt().coerceAtLeast(1)
        val h = (padY * 2 + layout.height).roundToInt().coerceAtLeast(1)

        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val cut = min(h * 0.18f, paint.textSize * 0.5f)
        canvas.drawPath(cutCornerRect(0f, 0f, w.toFloat(), h.toFloat(), cut), Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ALERT_BG })
        canvas.drawRect(0f, cut, bar, h.toFloat(), Paint().apply { color = BrandColors.ACCENT })
        canvas.save()
        canvas.translate(bar + padX, padY)
        layout.draw(canvas)
        canvas.restore()
        return bmp
    }

    /** 淡入淡出的各階：[AlertQueue.ALPHA_STEPS] 張，最後一張就是 [full] 本身。 */
    fun alphaSteps(full: Bitmap): List<Bitmap> {
        val out = ArrayList<Bitmap>(AlertQueue.ALPHA_STEPS)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        for (step in 1 until AlertQueue.ALPHA_STEPS) {
            val bmp = Bitmap.createBitmap(full.width, full.height, Bitmap.Config.ARGB_8888)
            paint.alpha = (AlertQueue.alphaOf(step) * 255).roundToInt()
            Canvas(bmp).drawBitmap(full, 0f, 0f, paint)
            out += bmp
        }
        out += full
        return out
    }

    // ---- 小工具 ----

    /** 品牌的對角切角矩形（docs/05 §5.1：左上與右下切角）。 */
    private fun cutCornerRect(left: Float, top: Float, right: Float, bottom: Float, cut: Float): Path {
        val c = cut.coerceAtMost(min(right - left, bottom - top) / 2f).coerceAtLeast(0f)
        return Path().apply {
            moveTo(left + c, top)
            lineTo(right, top)
            lineTo(right, bottom - c)
            lineTo(right - c, bottom)
            lineTo(left, bottom)
            lineTo(left, top + c)
            close()
        }
    }

    /** 跟 `ScenePainter.loadFont` 同一個做法：字型在 core-ui，用名字在合併後的資源裡找，找不到用系統粗體。 */
    @SuppressLint("DiscouragedApi")
    private fun loadFont(name: String): Typeface = try {
        val id = context.resources.getIdentifier(name, "font", context.packageName)
        if (id != 0) ResourcesCompat.getFont(context, id) ?: Typeface.DEFAULT_BOLD else Typeface.DEFAULT_BOLD
    } catch (_: Exception) {
        Typeface.DEFAULT_BOLD
    }

    private companion object {
        const val CHAT_TEXT_RATIO = 0.026f
        const val ALERT_TEXT_RATIO = 0.042f

        /** alert 底：品牌深色 @ 0.9，壓在任何遊戲畫面上都讀得到。 */
        const val ALERT_BG: Int = 0xE607090D.toInt()
    }
}
