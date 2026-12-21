package com.dylan.remotepad.core.live.engine.scene

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.media.ExifInterface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.Log
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.PathParser
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 品牌色票（`docs/design/brand.json` 的 Hud 主題，docs/05 §3.1）。這個模組不依賴 core-ui，
 * 色值照抄一份；改主題色時兩邊一起改。
 */
internal object BrandColors {
    const val BG: Int = 0xFF07090D.toInt()
    const val FG: Int = 0xFFE8F4F8.toInt()
    const val ACCENT: Int = 0xFF0070D1.toInt()

    /** 格線紋理：accentInk `#3D9BFF` @ 0.09（brand.json `texture.grid.color`）。 */
    const val GRID: Int = 0x173D9BFF

    /** 底圖上的壓暗層，讓白字在任何照片上都讀得到。 */
    const val SCRIM: Int = 0xA007090D.toInt()

    /** 文字陰影：同樣是底色加透明度，不另發明灰階（docs/05 §3.1 規則 2 的精神）。 */
    const val SHADOW: Int = 0xB307090D.toInt()

    // 浮水印（方案 B 切角底牌，docs/design/watermark/options.html 的 `.wm-b`）

    /** 浮水印底牌：bg @ 0.6。 */
    const val WATERMARK_PLATE: Int = 0x9907090D.toInt()

    /** 浮水印字標：設計稿的 `#F4F8FA`，比 [FG] 再白一點，壓在半透明底牌上才不發灰。 */
    const val WATERMARK_TEXT: Int = 0xFFF4F8FA.toInt()

    /** App 圖示的橘色漸層（上到下）與上面的圖形（docs/design/icon/relaypad-icon.svg）。 */
    const val ICON_TOP: Int = 0xFFFF9426.toInt()
    const val ICON_BOTTOM: Int = 0xFFFF5A0A.toInt()
    const val ICON_MARK: Int = 0xFF120C05.toInt()
}

/**
 * 把卡片、浮水印、文字與圖片圖層畫成 Bitmap（docs/28 §5.1）。只管畫，不管快取與位置。
 *
 * 字級全部依畫布短邊等比，720p 與 1080p 看起來一樣。字型用 core-ui 的 Chakra Petch Bold
 * （brand.json `type.display`）；缺字（CJK、阿拉伯文、泰文、天城文）由系統字型回退。
 *
 * 產出的 Bitmap 一律 ARGB_8888、非 hardware（合成器要 `texImage2D` 上傳）。
 */
internal class ScenePainter(private val context: Context) {

    private val displayTypeface: Typeface by lazy { loadFont("chakra_petch_bold") }

    // ---- 場景卡與提示卡 ----

    /**
     * 深色底（或使用者的底圖＋壓暗）、一條品牌色短槓、一行大字。
     *
     * @param latin 目前語言用不用拉丁字距（docs/05 §4.3）
     */
    fun card(text: String, latin: Boolean, width: Int, height: Int, background: Bitmap?): Bitmap {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val short = min(width, height).toFloat()

        if (background != null) {
            drawCenterCrop(canvas, background, width, height)
            canvas.drawColor(BrandColors.SCRIM)
        } else {
            canvas.drawColor(BrandColors.BG)
            drawGrid(canvas, width, height, short)
        }

        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = displayTypeface
            color = BrandColors.FG
            letterSpacing = if (latin) 0.04f else 0f
            if (background != null) setShadowLayer(short * 0.012f, 0f, short * 0.004f, BrandColors.SHADOW)
        }
        val maxWidth = (width * 0.84f).toInt().coerceAtLeast(1)
        val layout = fitLayout(
            text = text,
            paint = paint,
            width = maxWidth,
            startSize = short * 0.075f,
            maxHeight = height * 0.5f,
            maxLines = 2,
        )

        val barWidth = short * 0.08f
        val barHeight = max(2f, short * 0.008f)
        val gap = paint.textSize * 0.55f
        val total = barHeight + gap + layout.height
        val top = (height - total) / 2f

        // 短槓用品牌的對角切角（docs/05 §5.1：左上與右下切角），切角量等於槓的高度
        val barLeft = (width - barWidth) / 2f
        val cut = barHeight
        val bar = Path().apply {
            moveTo(barLeft + cut, top)
            lineTo(barLeft + barWidth, top)
            lineTo(barLeft + barWidth, top + barHeight - cut)
            lineTo(barLeft + barWidth - cut, top + barHeight)
            lineTo(barLeft, top + barHeight)
            lineTo(barLeft, top + cut)
            close()
        }
        canvas.drawPath(bar, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = BrandColors.ACCENT })

        canvas.save()
        canvas.translate((width - maxWidth) / 2f, top + barHeight + gap)
        layout.draw(canvas)
        canvas.restore()
        return bmp
    }

    // ---- 浮水印 ----

    /**
     * 方案 B：半透明深色切角底牌，左邊是 App 圖示方塊，右邊是「Relaypad」字標。品牌名不翻譯、不轉大寫。
     *
     * 直接照 [shortSide]（畫布短邊）算出的像素大小畫，不畫小圖再放大，720p 與 1080p 都銳利。
     * 尺寸與各部分位置在 [SceneGeometry.watermarkMetrics]。沒有描邊、沒有陰影。
     */
    fun watermark(shortSide: Int): Bitmap {
        val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = displayTypeface
            color = BrandColors.WATERMARK_TEXT
            letterSpacing = 0.04f
            textSize = SceneGeometry.WATERMARK_TEXT_U * SceneGeometry.unitPx(shortSide)
        }
        val m = SceneGeometry.watermarkMetrics(shortSide, textPaint.measureText(WATERMARK_TEXT))
        val bmp = Bitmap.createBitmap(m.width, m.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val w = m.width.toFloat()
        val h = m.height.toFloat()

        // 底牌：左上與右下切角（品牌的對角切角，docs/05 §5.1），右上與左下是直角
        val plate = Path().apply {
            moveTo(m.cut, 0f)
            lineTo(w, 0f)
            lineTo(w, h - m.cut)
            lineTo(w - m.cut, h)
            lineTo(0f, h)
            lineTo(0f, m.cut)
            close()
        }
        canvas.drawPath(plate, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = BrandColors.WATERMARK_PLATE })

        drawIconTile(canvas, m.iconLeft, m.iconTop, m.iconSize)

        // 字標跟圖示垂直置中：把字型的 ascent 到 descent 那一段置中（等同設計稿 line-height 1 的 flex 置中）
        val fm = textPaint.fontMetrics
        canvas.drawText(WATERMARK_TEXT, m.textLeft, h / 2f - (fm.ascent + fm.descent) / 2f, textPaint)
        return bmp
    }

    /**
     * App 圖示方塊（docs/design/icon/relaypad-icon.svg）：圓角方塊、上到下的橘色漸層，上面是深色的
     * 軌道環、圓點與手把。圖形用原檔的 108 座標系，縮放到 [size]。
     */
    private fun drawIconTile(canvas: Canvas, left: Float, top: Float, size: Float) {
        canvas.save()
        canvas.translate(left, top)
        val tile = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(0f, 0f, 0f, size, BrandColors.ICON_TOP, BrandColors.ICON_BOTTOM, Shader.TileMode.CLAMP)
        }
        val radius = size * SceneGeometry.WATERMARK_ICON_RADIUS
        canvas.drawRoundRect(0f, 0f, size, size, radius, radius, tile)

        canvas.scale(size / ICON_VIEWBOX, size / ICON_VIEWBOX)
        val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = BrandColors.ICON_MARK
            style = Paint.Style.STROKE
            strokeWidth = 7f
            strokeCap = Paint.Cap.ROUND
        }
        canvas.drawPath(IconPaths.ring, ring)
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = BrandColors.ICON_MARK }
        canvas.drawCircle(54f, 24f, 4.8f, fill)
        canvas.drawPath(IconPaths.controller, fill)
        canvas.restore()
    }

    // ---- 自訂圖層 ----

    /** 文字圖層：在 [width]×[height] 裡等比縮到放得下、置中，加一層底色陰影壓在遊戲畫面上也讀得到。 */
    fun text(text: String, width: Int, height: Int): Bitmap {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = displayTypeface
            color = BrandColors.FG
        }
        val pad = (min(width, height) * 0.08f).coerceAtLeast(1f)
        val innerWidth = (width - pad * 2).toInt().coerceAtLeast(1)
        val layout = fitLayout(
            text = text,
            paint = paint,
            width = innerWidth,
            startSize = height * 0.7f,
            maxHeight = height - pad * 2,
            maxLines = Int.MAX_VALUE,
        )
        paint.setShadowLayer(paint.textSize * 0.1f, 0f, paint.textSize * 0.03f, BrandColors.SHADOW)
        val canvas = Canvas(bmp)
        canvas.translate(pad, (height - layout.height) / 2f)
        layout.draw(canvas)
        return bmp
    }

    /**
     * 解碼一張圖，縮到能放進 [maxWidth]×[maxHeight]（保持比例）。解不了回 null。
     * 有 EXIF 方向的 JPEG 會先轉正（相簿裡的照片常見）。
     */
    fun decodeFitted(path: String, maxWidth: Int, maxHeight: Int): Bitmap? {
        val decoded = decodeSampled(path, maxWidth, maxHeight) ?: return null
        val scale = min(maxWidth.toFloat() / decoded.width, maxHeight.toFloat() / decoded.height)
        if (scale >= 1f) return decoded
        val w = (decoded.width * scale).roundToInt().coerceAtLeast(1)
        val h = (decoded.height * scale).roundToInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(decoded, w, h, true)
    }

    /** 卡片底圖：解到至少蓋滿 [width]×[height]，之後由 [card] 置中裁切。 */
    fun decodeCover(path: String, width: Int, height: Int): Bitmap? = decodeSampled(path, width, height)

    // ---- 內部 ----

    /**
     * 從 [startSize] 開始每次縮 10%，直到行數與高度都放得下。單字太長時 StaticLayout 會在字中間斷行，
     * 縮字級是唯一不截字的做法（docs/05 §4.3：不允許截斷）。
     */
    private fun fitLayout(
        text: String,
        paint: TextPaint,
        width: Int,
        startSize: Float,
        maxHeight: Float,
        maxLines: Int,
    ): StaticLayout {
        var size = startSize.coerceAtLeast(MIN_TEXT_PX)
        var layout: StaticLayout
        var guard = 0
        while (true) {
            paint.textSize = size
            layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, width)
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setIncludePad(false)
                .build()
            val fits = layout.lineCount <= maxLines && layout.height <= maxHeight && !hasBrokenWord(layout, text)
            if (fits || size <= MIN_TEXT_PX || guard++ > 40) return layout
            size = (size * 0.9f).coerceAtLeast(MIN_TEXT_PX)
        }
    }

    /** 有沒有某一行是在單字中間斷開的（行尾與下一行開頭都是字母或數字）。只看拉丁類文字，CJK 本來就逐字斷。 */
    private fun hasBrokenWord(layout: StaticLayout, text: String): Boolean {
        for (line in 0 until layout.lineCount - 1) {
            val end = layout.getLineEnd(line)
            if (end <= 0 || end >= text.length) continue
            val before = text[end - 1]
            val after = text[end]
            if (before.isLetterOrDigit() && after.isLetterOrDigit() && isLatinLike(before) && isLatinLike(after)) return true
        }
        return false
    }

    private fun isLatinLike(c: Char): Boolean =
        Character.UnicodeScript.of(c.code).let {
            it == Character.UnicodeScript.LATIN || it == Character.UnicodeScript.CYRILLIC ||
                it == Character.UnicodeScript.GREEK || it == Character.UnicodeScript.COMMON
        }

    private fun drawGrid(canvas: Canvas, width: Int, height: Int, short: Float) {
        // brand.json texture.grid：24 dp 方格；手機短邊約 360 dp，換算成短邊的 1/15
        val cell = short / 15f
        val paint = Paint().apply {
            color = BrandColors.GRID
            strokeWidth = max(1f, short / 720f)
        }
        val offsetX = (width % cell) / 2f
        val offsetY = (height % cell) / 2f
        var x = offsetX
        while (x <= width) {
            canvas.drawLine(x, 0f, x, height.toFloat(), paint)
            x += cell
        }
        var y = offsetY
        while (y <= height) {
            canvas.drawLine(0f, y, width.toFloat(), y, paint)
            y += cell
        }
    }

    private fun drawCenterCrop(canvas: Canvas, src: Bitmap, width: Int, height: Int) {
        val scale = max(width.toFloat() / src.width, height.toFloat() / src.height)
        val cropW = width / scale
        val cropH = height / scale
        val left = ((src.width - cropW) / 2f).roundToInt().coerceAtLeast(0)
        val top = ((src.height - cropH) / 2f).roundToInt().coerceAtLeast(0)
        val srcRect = Rect(
            left,
            top,
            (left + cropW).roundToInt().coerceAtMost(src.width),
            (top + cropH).roundToInt().coerceAtMost(src.height),
        )
        canvas.drawBitmap(src, srcRect, RectF(0f, 0f, width.toFloat(), height.toFloat()), Paint(Paint.FILTER_BITMAP_FLAG))
    }

    /** 先讀邊界算 inSampleSize（解出來的圖兩軸都不小於目標），再真的解，最後依 EXIF 轉正。 */
    private fun decodeSampled(path: String, targetWidth: Int, targetHeight: Int): Bitmap? {
        return try {
            val orientation = readExifOrientation(path)
            val swap = orientation == ExifInterface.ORIENTATION_ROTATE_90 || orientation == ExifInterface.ORIENTATION_ROTATE_270 ||
                orientation == ExifInterface.ORIENTATION_TRANSPOSE || orientation == ExifInterface.ORIENTATION_TRANSVERSE
            // 轉正之前的寬高跟目標比較時要對調
            val tw = if (swap) targetHeight else targetWidth
            val th = if (swap) targetWidth else targetHeight

            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= tw && bounds.outHeight / (sample * 2) >= th) sample *= 2
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val raw = BitmapFactory.decodeFile(path, opts) ?: return null
            applyExif(toArgb8888(raw), orientation)
        } catch (e: Exception) {
            // 路徑本身是使用者的檔案位置，不進 log
            Log.w(TAG, "decode failed: ${e.javaClass.simpleName}")
            null
        } catch (e: OutOfMemoryError) {
            Log.w(TAG, "decode OOM")
            null
        }
    }

    /**
     * `inPreferredConfig = ARGB_8888` 擋不住高精度格式：16-bit PNG 照樣解成 `RGBA_F16`、10-bit HEIF／AVIF
     * 解成 `RGBA_1010102`（Skia 的 `computeOutputColorType` 對 N32 的請求遇到高位深會改回高精度）。
     * 合成器上傳紋理只吃 8888，在這裡一次轉好，不要等 GL 執行緒每換一個版本就拷一次（docs/28 §8.1）。
     * 拷不出來就原樣交出去，合成器那邊還有一道轉換。
     */
    private fun toArgb8888(src: Bitmap): Bitmap {
        if (src.config == Bitmap.Config.ARGB_8888) return src
        val copy = src.copy(Bitmap.Config.ARGB_8888, false) ?: return src
        src.recycle()
        return copy
    }

    private fun readExifOrientation(path: String): Int = try {
        ExifInterface(path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
    } catch (_: Exception) {
        ExifInterface.ORIENTATION_NORMAL
    }

    private fun applyExif(src: Bitmap, orientation: Int): Bitmap {
        val m = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> m.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> m.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> m.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { m.postRotate(90f); m.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_TRANSVERSE -> { m.postRotate(270f); m.postScale(-1f, 1f) }
            else -> return src
        }
        return Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
    }

    /**
     * 字型在 core-ui 的 res/font，這個模組沒有依賴 core-ui（也不該為了一個字型依賴整套 Compose 主題），
     * 所以用名字在合併後的 app 資源裡找；找不到（模組單獨測試、資源被改名）就退回系統粗體。
     */
    @SuppressLint("DiscouragedApi")
    private fun loadFont(name: String): Typeface {
        return try {
            val id = context.resources.getIdentifier(name, "font", context.packageName)
            if (id != 0) ResourcesCompat.getFont(context, id) ?: fallbackFont() else fallbackFont()
        } catch (_: Exception) {
            fallbackFont()
        }
    }

    private fun fallbackFont(): Typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)

    /**
     * 圖示的向量，照抄 relaypad-icon.svg（app 的 ic_launcher_foreground 同參數）。Path 本身不可變地共用，
     * 第一次畫浮水印時才解析。
     */
    private object IconPaths {
        /** 軌道環：從 3 點鐘方向順時針繞 270 度到 12 點鐘（缺口在右上），線寬 7、圓頭。 */
        val ring: Path = PathParser.createPathFromPathData("M84,54A30,30 0 1 1 54,24")

        /** 手把（evenodd 挖出十字鍵與四顆鍵），外面套原檔的 `translate(54,55) scale(0.8) translate(-54,-62.5)`。 */
        val controller: Path = PathParser.createPathFromPathData(
            "M40,52h28a6,6 0 0 1 6,6v2l4,10a5,5 0 0 1 -9,3l-4,-6h-22l-4,6a5,5 0 0 1 -9,-3l4,-10v-2a6,6 0 0 1 6,-6z " +
                "M41.7,56h2.6v2.7h2.7v2.6h-2.7v2.7h-2.6v-2.7h-2.7v-2.6h2.7z " +
                "M65,56.2m-1.7,0a1.7,1.7 0 1 1 3.4,0a1.7,1.7 0 1 1 -3.4,0z " +
                "M65,63.8m-1.7,0a1.7,1.7 0 1 1 3.4,0a1.7,1.7 0 1 1 -3.4,0z " +
                "M61.2,60m-1.7,0a1.7,1.7 0 1 1 3.4,0a1.7,1.7 0 1 1 -3.4,0z " +
                "M68.8,60m-1.7,0a1.7,1.7 0 1 1 3.4,0a1.7,1.7 0 1 1 -3.4,0z",
        ).apply {
            fillType = Path.FillType.EVEN_ODD
            transform(
                Matrix().apply {
                    postTranslate(-54f, -62.5f)
                    postScale(0.8f, 0.8f)
                    postTranslate(54f, 55f)
                },
            )
        }
    }

    companion object {
        private const val TAG = "LiveScenePainter"
        private const val WATERMARK_TEXT = "Relaypad"
        private const val MIN_TEXT_PX = 8f

        /** 圖示原檔的座標系是 108×108（對齊 adaptive icon）。 */
        private const val ICON_VIEWBOX = 108f

        /** 不套用大寫、字距歸零的語言（docs/05 §4.3；同 core-ui `TextCase.NonLatinLanguages`）。 */
        private val NON_LATIN = setOf("zh", "ja", "ko", "th", "ar", "hi")

        fun usesLatinTypography(locale: Locale): Boolean = locale.language.lowercase(Locale.ROOT) !in NON_LATIN

        /** 預設文案的顯示大小寫：拉丁語系轉大寫（brand.json `type.caps = all`），其餘原樣。 */
        fun displayCase(text: String, locale: Locale): String =
            if (usesLatinTypography(locale)) text.uppercase(locale) else text
    }
}
