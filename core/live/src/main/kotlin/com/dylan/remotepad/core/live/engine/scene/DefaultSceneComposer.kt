package com.dylan.remotepad.core.live.engine.scene

import android.content.Context
import android.graphics.Bitmap
import com.dylan.remotepad.core.live.R
import com.dylan.remotepad.core.live.api.CanvasSize
import com.dylan.remotepad.core.live.api.LiveSettings
import com.dylan.remotepad.core.live.engine.SceneComposer
import com.dylan.remotepad.core.live.engine.SceneInput
import com.dylan.remotepad.core.live.video.BitmapLayer
import com.dylan.remotepad.core.live.video.CameraLayer
import com.dylan.remotepad.core.live.video.GameLayer
import com.dylan.remotepad.core.live.video.SceneLayer
import com.dylan.remotepad.core.live.video.SceneSnapshot
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 把 [SceneInput] 組成合成器要的 [SceneSnapshot]（docs/28 §5.1）。
 *
 * 分兩段：[ScenePlanner] 決定要哪些圖層、放哪（純函式，有測試）；這裡把卡片、浮水印、文字與圖片
 * 畫成 Bitmap 並快取。快取的 key 涵蓋所有會改變內容的輸入，同樣的輸入回同一個 Bitmap 與
 * version，合成器就不會重傳紋理。
 *
 * 雙格式時引擎會用兩張不同的畫布輪流呼叫 [compose]：slot 名字帶畫布尺寸，兩張畫布的快取互不干擾。
 *
 * 只在引擎執行緒上呼叫，沒有同步。
 */
@Singleton
class DefaultSceneComposer @Inject constructor(
    @ApplicationContext private val context: Context,
) : SceneComposer {

    private val painter = ScenePainter(context)
    private val cache = SlotCache<Bitmap>(CACHE_BUDGET_BYTES) { it.allocationByteCount.toLong() }

    override fun compose(input: SceneInput): SceneSnapshot {
        cache.beginPass()
        val canvas = input.canvas
        if (canvas.width <= 0 || canvas.height <= 0) return SceneSnapshot(emptyList(), BrandColors.BG)

        // 字串每次依目前 locale 取：使用者在系統設定換了 app 語言，下一次 compose 卡片就換字
        val locale = currentLocale()
        val latin = ScenePainter.usesLatinTypography(locale)
        val alert = input.alert
        // 浮水印先畫好：其他疊層要照它的實際大小讓位
        val watermark = if (ScenePlanner.showsWatermark(input.settings, input.watermarkForced)) watermarkEntry(canvas) else null
        val watermarkBitmap = watermark?.value
        val plan = ScenePlanner.plan(
            PlanInput(
                settings = input.settings,
                canvas = canvas,
                orientation = input.orientation,
                scene = input.scene,
                privacyCover = input.privacyCover,
                gameBlocked = input.gameBlocked,
                hostConnected = input.hostConnected,
                cameraActive = input.cameraActive,
                watermarkForced = input.watermarkForced,
                hasChat = input.chat != null,
                alertWidth = alert?.bitmap?.width ?: 0,
                alertHeight = alert?.bitmap?.height ?: 0,
                watermarkWidth = watermarkBitmap?.width ?: 0,
                watermarkHeight = watermarkBitmap?.height ?: 0,
            ),
        )

        val layers = ArrayList<SceneLayer>(plan.size)
        for (p in plan) {
            when (p) {
                is PlannedLayer.Game -> layers += GameLayer(rect = p.rect, fit = p.fit, blurredBackdrop = p.backdrop)

                is PlannedLayer.Camera -> layers += CameraLayer(
                    rect = p.rect,
                    shape = p.shape,
                    mirror = p.mirror,
                    borderWidth = p.borderWidth,
                    borderColor = BrandColors.FG,
                )

                is PlannedLayer.Card -> cardLayer(p, input.settings, canvas, locale, latin)?.let { layers += it }

                is PlannedLayer.Custom -> customLayer(p, canvas)?.let { layers += it }

                // 聊天室與 alert 的點陣圖由 L7 畫好、自己管 version，這裡只決定位置。
                // 聊天室的透明度（chatOverlay.opacity）由 L7 套在它自己的底板上：整層乘 alpha 會連字一起變淡。
                is PlannedLayer.Chat -> input.chat?.let {
                    layers += BitmapLayer(id = "chat", version = it.version, bitmap = it.bitmap, rect = p.rect)
                }

                is PlannedLayer.Alert -> alert?.let {
                    layers += BitmapLayer(id = "alert", version = it.version, bitmap = it.bitmap, rect = p.rect)
                }

                is PlannedLayer.Watermark -> if (watermark != null && watermarkBitmap != null) {
                    layers += BitmapLayer(id = watermarkSlot(canvas), version = watermark.version, bitmap = watermarkBitmap, rect = p.rect)
                }
            }
        }
        return SceneSnapshot(layers = layers, backgroundColor = BrandColors.BG)
    }

    override fun release() {
        // 不 recycle：合成器手上可能還有上一份場景，交給 GC（見 SlotCache 的說明）
        cache.clear()
    }

    // ---- 各種點陣圖圖層 ----

    private data class CardKey(
        val text: String,
        val latin: Boolean,
        val width: Int,
        val height: Int,
        val backgroundPath: String?,
        val backgroundStamp: Long,
    )

    private fun cardLayer(
        p: PlannedLayer.Card,
        settings: LiveSettings,
        canvas: CanvasSize,
        locale: Locale,
        latin: Boolean,
    ): BitmapLayer? {
        val (w, h) = SceneGeometry.pixelSize(p.rect, canvas)
        val text = cardText(p.kind, settings, locale)
        // 只有整張場景卡吃使用者的底圖；蓋在遊戲區的提示卡一律品牌底，跟場景卡區分開
        val bgPath = if (p.fullCanvas) settings.sceneCards.backgroundPath?.takeIf { it.isNotBlank() } else null
        val key = CardKey(text, latin, w, h, bgPath, bgPath?.let(::fileStamp) ?: 0L)
        val slot = "${if (p.fullCanvas) "card" else "gcard"}.${p.kind.name.lowercase(Locale.ROOT)}.${w}x$h"
        val entry = cache.get(slot, key) {
            // 底圖壞了不影響卡片本身：退回品牌底
            val background = bgPath?.let { painter.decodeCover(it, w, h) }
            painter.card(text, latin, w, h, background)
        }
        val bitmap = entry.value ?: return null
        return BitmapLayer(id = slot, version = entry.version, bitmap = bitmap, rect = p.rect)
    }

    private fun cardText(kind: CardKind, settings: LiveSettings, locale: Locale): String {
        val cards = settings.sceneCards
        // 使用者自己打的字照原樣（可能有帳號名、大小寫有意義）；內建文案照品牌轉大寫
        val custom = when (kind) {
            CardKind.STARTING -> cards.startingText
            CardKind.BRB -> cards.brbText
            CardKind.ENDED -> cards.endedText
            CardKind.BLOCKED, CardKind.PRIVACY -> null
        }?.trim()?.takeIf { it.isNotEmpty() }
        if (custom != null) return custom
        val res = when (kind) {
            CardKind.STARTING -> R.string.live_card_starting
            CardKind.BRB -> R.string.live_card_brb
            CardKind.ENDED -> R.string.live_card_ended
            CardKind.BLOCKED -> R.string.live_scene_blocked
            CardKind.PRIVACY -> R.string.live_scene_privacy
        }
        return ScenePainter.displayCase(context.getString(res), locale)
    }

    private data class CustomKey(
        val text: String?,
        val imagePath: String?,
        val imageStamp: Long,
        val width: Int,
        val height: Int,
    )

    private fun customLayer(p: PlannedLayer.Custom, canvas: CanvasSize): BitmapLayer? {
        val (w, h) = SceneGeometry.pixelSize(p.rect, canvas)
        val path = p.layer.imagePath?.takeIf { it.isNotBlank() }
        // 有圖片就用圖片，文字當備註不畫（兩個都填時避免疊在一起）
        val text = if (path == null) p.layer.text?.trim()?.takeIf { it.isNotEmpty() } else null
        if (path == null && text == null) return null
        // 圖片的解碼尺寸按 1.25 倍分級：使用者拖曳縮放時不會每一步都重讀檔案，
        // 差在一級以內的由合成器縮放（線性取樣，縮小不到 1.25 倍看不出鋸齒）
        val tw = if (path != null) SceneGeometry.sizeBucket(w).coerceAtMost(canvas.width) else w
        val th = if (path != null) SceneGeometry.sizeBucket(h).coerceAtMost(canvas.height) else h
        val key = CustomKey(text, path, path?.let(::fileStamp) ?: 0L, tw, th)
        val slot = "custom.${p.layer.id}.${canvas.width}x${canvas.height}"
        val entry = cache.get(slot, key) {
            if (path != null) painter.decodeFitted(path, tw, th) else painter.text(text!!, w, h)
        }
        // 解碼失敗：略過這一層，不崩，也不會每次 compose 重解（失敗結果也快取了）
        val bitmap = entry.value ?: return null
        val rect = if (path != null) SceneGeometry.fitInside(p.rect, bitmap.width, bitmap.height, canvas) else p.rect
        return BitmapLayer(id = slot, version = entry.version, bitmap = bitmap, rect = rect)
    }

    /**
     * 浮水印的點陣圖只跟畫布短邊有關（角落、版面只影響位置），同一張畫布一直沿用同一張、同一個 version，
     * 合成器不會每幀重傳紋理。
     */
    private fun watermarkEntry(canvas: CanvasSize): SlotCache.Entry<Bitmap> {
        val shortSide = minOf(canvas.width, canvas.height)
        return cache.get(watermarkSlot(canvas), shortSide) { painter.watermark(shortSide) }
    }

    private fun watermarkSlot(canvas: CanvasSize): String = "watermark.${canvas.width}x${canvas.height}"

    // ---- 小工具 ----

    private fun currentLocale(): Locale {
        val locales = context.resources.configuration.locales
        return if (locales.isEmpty) Locale.getDefault() else locales[0]
    }

    /** 檔案換過（同一路徑覆寫）要重畫：用修改時間與大小當版本。檔案不在回 -1。 */
    private fun fileStamp(path: String): Long {
        val f = File(path)
        if (!f.isFile) return -1L
        return f.lastModified() * 31 + f.length()
    }

    private companion object {
        /**
         * 卡片快取的上限。1080×1920 的整張卡約 8 MB，雙格式時兩張畫布各三張場景卡就要 50 MB；
         * 超過時先丟最久沒用到的（多半是別的場景的卡），要用時再畫一次（幾十毫秒）。
         */
        const val CACHE_BUDGET_BYTES = 40L * 1024 * 1024
    }
}
