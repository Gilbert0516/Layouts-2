package com.dylan.remotepad.core.live.engine.scene

import com.dylan.remotepad.core.live.api.CameraSettings
import com.dylan.remotepad.core.live.api.CanvasSize
import com.dylan.remotepad.core.live.api.ChatOverlaySettings
import com.dylan.remotepad.core.live.api.Corner
import com.dylan.remotepad.core.live.api.LiveOrientation
import com.dylan.remotepad.core.live.api.NormRect
import com.dylan.remotepad.core.live.video.GameFit

/**
 * 一個版面在某張畫布上「遊戲、鏡頭、聊天室各在哪」（docs/28 §5.1）。
 *
 * @param gameRegion 遊戲那一塊；封鎖提示卡與隱私遮罩卡也畫在這裡
 * @param camera 鏡頭小窗的位置；null 表示這個版面不放鏡頭
 * @param chat 聊天室疊加的位置；null 表示放不下
 */
internal data class TemplateRegions(
    val gameRegion: NormRect,
    val gameFit: GameFit,
    val gameBackdrop: Boolean,
    val camera: NormRect?,
    val chat: NormRect?,
)

/**
 * 浮水印點陣圖裡各部分的位置（像素，原點在點陣圖左上）。由 [SceneGeometry.watermarkMetrics] 算，
 * [ScenePainter.watermark] 照著畫；拆出來是為了讓尺寸能在 JVM 上測。
 *
 * @param cut 底牌左上與右下兩個斜切角的邊長
 * @param textLeft 字標的起點 x；字標的 em 大小是 [textSize]，跟圖示垂直置中
 */
internal data class WatermarkMetrics(
    val width: Int,
    val height: Int,
    val cut: Float,
    val iconLeft: Float,
    val iconTop: Float,
    val iconSize: Float,
    val textLeft: Float,
    val textSize: Float,
)

/**
 * 版面與小圖層的矩形數學。純函式，不碰 Android。
 *
 * 比例一律用畫布的**像素**算：[NormRect] 兩軸各自正規化，直接拿正規化的寬高比在 16:9 畫布上
 * 會差 1.78 倍。邊距以畫布短邊為準，橫直兩種畫布看起來一樣寬。
 */
internal object SceneGeometry {

    /** 主機畫面的比例。PS5／PS4 的 Remote Play 一律 16:9（720p／1080p）。 */
    const val GAME_ASPECT = 16f / 9f

    /** side 版面遊戲那一欄佔的寬度。 */
    const val SIDE_GAME_WIDTH = 0.78f

    /** 小窗與格子之間的間距（畫布短邊的比例）。 */
    private const val GUTTER = 0.015f

    /** 使用者拖出來的矩形小於這個（任一軸）就當壞值，退回預設。 */
    private const val MIN_RECT = 0.02f

    /** 比較正規化座標時的容差（1080p 上不到 0.02 px）。 */
    private const val EPS = 1e-5f

    // ---- 浮水印（方案 B 切角底牌，docs/design/watermark/options.html 的 `.wm-b`）----
    // 尺寸一律以 u（畫布短邊的 1%）為單位，720p 與 1080p 看起來一樣大。

    /** 底牌外緣到定位框（[watermarkFrame]）邊緣的距離。 */
    const val WATERMARK_MARGIN_U = 3.2f

    /** 底牌總高：上下內距各 0.8 加圖示 3.6。 */
    const val WATERMARK_HEIGHT_U = 5.2f
    const val WATERMARK_PAD_LEFT_U = 0.9f
    const val WATERMARK_PAD_RIGHT_U = 1.5f
    const val WATERMARK_PAD_VERTICAL_U = 0.8f

    /** 底牌左上、右下的 45 度斜切角。 */
    const val WATERMARK_CUT_U = 1.1f

    /** 圖示方塊的邊長；圓角半徑是邊長的 [WATERMARK_ICON_RADIUS]。 */
    const val WATERMARK_ICON_U = 3.6f
    const val WATERMARK_ICON_RADIUS = 0.22f

    /** 圖示與字標的間距。 */
    const val WATERMARK_GAP_U = 0.85f

    /** 字標的字級（em 大小）。 */
    const val WATERMARK_TEXT_U = 3.0f

    /**
     * Chakra Petch Bold 的「Relaypad」字寬（含 0.04em 字距），單位 em，從字型檔的 advance 量的。
     * 只在還沒畫出點陣圖時估寬用（規劃層的測試、第一次 compose 之前），實際寬度以畫好的點陣圖為準。
     */
    const val WATERMARK_TEXT_ADVANCE_EM = 4.79f

    /** 鏡頭、聊天室、alert 跟浮水印至少要隔開這麼遠。 */
    const val WATERMARK_CLEARANCE_U = 1f

    /**
     * 直式遊戲裁滿（fullcrop）與整張場景卡時，定位框上下要讓出短影音平台自己的介面：
     * 上方的分頁列與搜尋、下方的標題、說明與按鈕列。估值，待真機在 TikTok 上調。
     */
    const val PORTRAIT_PLATFORM_UI_TOP = 0.10f
    const val PORTRAIT_PLATFORM_UI_BOTTOM = 0.22f

    private val DEFAULT_CAMERA = CameraSettings()
    private val DEFAULT_CHAT = ChatOverlaySettings()

    /**
     * @param watermarkCorner 浮水印在哪個角；不畫浮水印時 null。只有 side 會用到：浮水印在右邊的角時
     *   正好落在右側那一欄，欄位要先讓出來（見下）。聊天室的點陣圖照這裡的大小畫，所以畫聊天室的
     *   L7 也要傳同一個值，兩邊算出來的矩形才會一樣大。
     */
    fun regions(
        layoutId: String,
        orientation: LiveOrientation,
        canvas: CanvasSize,
        camera: CameraSettings,
        chat: ChatOverlaySettings,
        watermarkCorner: Corner?,
    ): TemplateRegions {
        val w = canvas.width.coerceAtLeast(1).toFloat()
        val h = canvas.height.coerceAtLeast(1).toFloat()
        val gutterPx = GUTTER * minOf(w, h)
        val gx = gutterPx / w
        val gy = gutterPx / h
        return when (LiveLayouts.resolve(layoutId, orientation)) {
            LiveLayouts.PIP -> TemplateRegions(
                gameRegion = NormRect.FULL,
                gameFit = GameFit.FIT,
                gameBackdrop = false,
                camera = sanitize(camera.rectLandscape, DEFAULT_CAMERA.rectLandscape),
                chat = sanitize(chat.rectLandscape, DEFAULT_CHAT.rectLandscape),
            )

            LiveLayouts.SIDE -> {
                val game = fitAspect(NormRect(0f, 0f, SIDE_GAME_WIDTH, 1f), GAME_ASPECT, w, h)
                val colLeft = SIDE_GAME_WIDTH + gx
                val colRight = 1f - gx
                // 浮水印在右邊的角時整個落在這一欄裡（它比欄窄）。事後才把鏡頭往下推會壓到下面的聊天室，
                // 所以在這裡就讓欄的上緣（或下緣）退到浮水印外面
                val reserve = watermarkReservePx(canvas) / h
                val colTop = if (watermarkCorner == Corner.TOP_RIGHT) maxOf(gy, reserve) else gy
                val colBottom = if (watermarkCorner == Corner.BOTTOM_RIGHT) minOf(1f - gy, 1f - reserve) else 1f - gy
                // 鏡頭格子 4:3：一般前鏡頭是 16:9 或 4:3，4:3 格子裁掉的最少，臉也比較大
                val camHeight = (colRight - colLeft) * w * 3f / 4f / h
                val cam = NormRect(colLeft, colTop, colRight, (colTop + camHeight).coerceAtMost(0.5f))
                val chatTop = cam.bottom + gy
                val chatRect = NormRect(colLeft, chatTop, colRight, colBottom).takeIf { it.height >= 0.1f }
                TemplateRegions(game, GameFit.FIT, false, cam, chatRect)
            }

            LiveLayouts.STACK -> {
                // 上方留 5% 給短影音平台頂端的分頁列，遊戲不要被蓋到
                val gameTop = 0.05f
                val gameHeight = (w / GAME_ASPECT) / h
                val game = NormRect(0f, gameTop, 1f, (gameTop + gameHeight).coerceAtMost(1f))
                val side = 2f * gx
                val camTop = game.bottom + 1.5f * gy
                val camBottom = (camTop + 0.30f).coerceAtMost(1f - gy)
                val cam = NormRect(side, camTop, 1f - side, camBottom).takeIf { it.height >= 0.08f }
                val chatTop = (cam?.bottom ?: camTop) + gy
                val chatRect = NormRect(side, chatTop, 1f - side, 0.97f).takeIf { it.height >= 0.08f }
                TemplateRegions(game, GameFit.FIT, true, cam, chatRect)
            }

            LiveLayouts.CENTER -> {
                val band = fitAspect(NormRect.FULL, GAME_ASPECT, w, h)
                val cam = if (camera.rectPortrait == DEFAULT_CAMERA.rectPortrait) {
                    // 契約的直式預設位置是照 stack 的格子定的，放在 center 會壓在遊戲上，
                    // 使用者沒拖過就改用這個版面自己的預設：遊戲帶下方、置中
                    portraitPip(w, h, centerX = true, top = band.bottom + 0.03f)
                } else {
                    sanitize(camera.rectPortrait, DEFAULT_CAMERA.rectPortrait)
                }
                val chatRect = if (chat.rectPortrait == DEFAULT_CHAT.rectPortrait) {
                    // 同理：預設的聊天位置會跟上面的鏡頭小窗疊在一起，改放遊戲帶上方
                    NormRect(0.05f, 0.08f, 0.95f, band.top - 0.02f).takeIf { it.height >= 0.08f }
                } else {
                    sanitize(chat.rectPortrait, DEFAULT_CHAT.rectPortrait)
                }
                TemplateRegions(band, GameFit.FIT, true, cam, chatRect)
            }

            LiveLayouts.FULLCROP -> {
                val chatRect = sanitize(chat.rectPortrait, DEFAULT_CHAT.rectPortrait)
                val cam = if (camera.rectPortrait == DEFAULT_CAMERA.rectPortrait) {
                    // 預設鏡頭放左側、聊天室上方，兩者不重疊
                    val pip = portraitPip(w, h, centerX = false, top = 0f)
                    val bottom = DEFAULT_CHAT.rectPortrait.top - 0.02f
                    NormRect(pip.left, bottom - pip.height, pip.right, bottom)
                } else {
                    sanitize(camera.rectPortrait, DEFAULT_CAMERA.rectPortrait)
                }
                TemplateRegions(NormRect.FULL, GameFit.FILL, false, cam, chatRect)
            }

            // full：遊戲鋪滿，沒有鏡頭格子；聊天室照使用者的位置
            else -> TemplateRegions(
                gameRegion = NormRect.FULL,
                gameFit = GameFit.FIT,
                gameBackdrop = false,
                camera = null,
                chat = sanitize(chat.rectLandscape, DEFAULT_CHAT.rectLandscape),
            )
        }
    }

    /**
     * 場景卡片上的鏡頭小窗：固定在下方角落，浮水印在右下時換到左下。卡片中央是大字，
     * 不用使用者在直播版面拖的位置（直式預設那塊會壓在字上）。
     *
     * 這樣四個角都碰不到浮水印：浮水印在上方角落時，橫式小窗的上緣約在 65%、離得很遠；在左下時小窗在右下，
     * 兩者左右錯開；直式卡片的浮水印定位框底部讓出了 22%（[PORTRAIT_PLATFORM_UI_BOTTOM]），小窗整塊在
     * 那條線下面。規劃層仍會再過一次 [avoidWatermark] 當保險。
     */
    fun cardCamera(canvas: CanvasSize, orientation: LiveOrientation, watermarkCorner: Corner): NormRect {
        val w = canvas.width.coerceAtLeast(1).toFloat()
        val h = canvas.height.coerceAtLeast(1).toFloat()
        val short = minOf(w, h)
        val widthPx = if (orientation == LiveOrientation.LANDSCAPE) 0.24f * w else 0.42f * w
        val heightPx = widthPx * 3f / 4f
        val marginPx = 0.03f * short
        val right = watermarkCorner != Corner.BOTTOM_RIGHT
        val left = if (right) (w - marginPx - widthPx) / w else marginPx / w
        val bottom = (h - marginPx) / h
        return NormRect(left, bottom - heightPx / h, left + widthPx / w, bottom)
    }

    // ---- 浮水印 ----

    /** u：畫布短邊的 1%（像素）。浮水印的尺寸都以它為單位。 */
    fun unitPx(canvas: CanvasSize): Float = unitPx(minOf(canvas.width, canvas.height))

    fun unitPx(shortSide: Int): Float = shortSide.coerceAtLeast(1) * 0.01f

    /** 浮水印底牌的高（像素），[WATERMARK_HEIGHT_U]。 */
    fun watermarkHeightPx(canvas: CanvasSize): Int = watermarkHeightPx(minOf(canvas.width, canvas.height))

    private fun watermarkHeightPx(shortSide: Int): Int =
        Math.round(WATERMARK_HEIGHT_U * unitPx(shortSide)).coerceAtLeast(1)

    /**
     * 浮水印點陣圖的尺寸與裡面各部分的位置。寬度跟著字標實際量出來的寬（[textAdvancePx]，字級
     * [WATERMARK_TEXT_U]）走，缺字型時退回系統粗體也不會切到字。
     *
     * 由左到右：內距 0.9u、圖示 3.6u、間距 0.85u、字標、內距 1.5u；圖示上下各留 0.8u。
     */
    fun watermarkMetrics(shortSide: Int, textAdvancePx: Float): WatermarkMetrics {
        val u = unitPx(shortSide)
        val height = watermarkHeightPx(shortSide)
        val icon = WATERMARK_ICON_U * u
        val iconLeft = WATERMARK_PAD_LEFT_U * u
        val textLeft = iconLeft + icon + WATERMARK_GAP_U * u
        val width = Math.ceil((textLeft + textAdvancePx.coerceAtLeast(0f) + WATERMARK_PAD_RIGHT_U * u).toDouble()).toInt()
        return WatermarkMetrics(
            width = width.coerceAtLeast(1),
            height = height,
            cut = WATERMARK_CUT_U * u,
            iconLeft = iconLeft,
            iconTop = (height - icon) / 2f,
            iconSize = icon,
            textLeft = textLeft,
            textSize = WATERMARK_TEXT_U * u,
        )
    }

    /** 還沒有點陣圖時的估計寬度（像素），用 Chakra Petch Bold 的字寬算。 */
    fun estimatedWatermarkWidthPx(canvas: CanvasSize): Int {
        val short = minOf(canvas.width, canvas.height)
        return watermarkMetrics(short, WATERMARK_TEXT_ADVANCE_EM * WATERMARK_TEXT_U * unitPx(short)).width
    }

    /**
     * 浮水印的定位框：浮水印貼著這個框的角，離框邊 [WATERMARK_MARGIN_U]。
     *
     * - 橫式：整張畫布。
     * - 直式、遊戲只佔中間一塊（center、stack）：遊戲那一塊。浮水印跟著遊戲畫面走，不放在螢幕的邊角
     *   （短影音平台的介面蓋在那裡，設計稿「直向 9:16」那一節）。
     * - 直式、遊戲裁滿（fullcrop）或整張場景卡（[fullCanvasCard]，卡片沒有遊戲那一塊可以跟）：整張畫布，
     *   上下再讓出 [PORTRAIT_PLATFORM_UI_TOP]／[PORTRAIT_PLATFORM_UI_BOTTOM]。
     *
     * 遊戲那一塊跟鏡頭、聊天室的設定無關，這裡用預設值算。
     */
    fun watermarkFrame(layoutId: String, orientation: LiveOrientation, canvas: CanvasSize, fullCanvasCard: Boolean): NormRect {
        if (orientation == LiveOrientation.LANDSCAPE) return NormRect.FULL
        val platformSafe = NormRect(0f, PORTRAIT_PLATFORM_UI_TOP, 1f, 1f - PORTRAIT_PLATFORM_UI_BOTTOM)
        if (fullCanvasCard) return platformSafe
        return when (LiveLayouts.resolve(layoutId, orientation)) {
            LiveLayouts.STACK, LiveLayouts.CENTER ->
                regions(layoutId, orientation, canvas, DEFAULT_CAMERA, DEFAULT_CHAT, watermarkCorner = null).gameRegion
            else -> platformSafe
        }
    }

    /**
     * 浮水印的位置：貼著 [frame] 的 [corner]、離框邊 [WATERMARK_MARGIN_U]，再夾回畫布內。
     *
     * 遊戲的 HUD 通常落在 5% 的 title-safe 邊界以內，浮水印擠在邊界外那一圈就不會壓到小地圖、血條、
     * 彈藥數。[bitmapWidth]／[bitmapHeight] 是畫好的浮水印點陣圖像素大小，原尺寸貼上去不縮放。
     */
    fun watermarkRect(corner: Corner, frame: NormRect, canvas: CanvasSize, bitmapWidth: Int, bitmapHeight: Int): NormRect {
        val w = canvas.width.coerceAtLeast(1).toFloat()
        val h = canvas.height.coerceAtLeast(1).toFloat()
        val marginPx = WATERMARK_MARGIN_U * unitPx(canvas)
        val bw = bitmapWidth.coerceIn(1, canvas.width.coerceAtLeast(1)).toFloat()
        val bh = bitmapHeight.coerceIn(1, canvas.height.coerceAtLeast(1)).toFloat()
        val leftPx = when (corner) {
            Corner.TOP_LEFT, Corner.BOTTOM_LEFT -> frame.left * w + marginPx
            Corner.TOP_RIGHT, Corner.BOTTOM_RIGHT -> frame.right * w - marginPx - bw
        }.coerceIn(0f, w - bw)
        val topPx = when (corner) {
            Corner.TOP_LEFT, Corner.TOP_RIGHT -> frame.top * h + marginPx
            Corner.BOTTOM_LEFT, Corner.BOTTOM_RIGHT -> frame.bottom * h - marginPx - bh
        }.coerceIn(0f, h - bh)
        return NormRect(leftPx / w, topPx / h, (leftPx + bw) / w, (topPx + bh) / h)
    }

    /**
     * 讓 [rect]（鏡頭小窗、聊天室）避開浮水印：跟 [watermark] 外擴 [WATERMARK_CLEARANCE_U] 的範圍重疊時，
     * 沿垂直方向推到剛好不重疊；不重疊就原樣回傳。
     *
     * 往上、往下兩個方向裡，挑整塊還留在畫布內、推得比較少的那個（預設的位置多半只是擦到邊，推一點點就好）；
     * 兩個方向都放不下時往畫面內側推（浮水印在上方角落就往下）再夾回畫布內。大小不變：聊天室的點陣圖
     * 是照原本的大小畫的。只是這一幀的位置，不回寫使用者的設定。
     */
    fun avoidWatermark(rect: NormRect, watermark: NormRect, corner: Corner, canvas: CanvasSize): NormRect {
        val obstacle = watermarkClearance(watermark, canvas)
        if (!overlaps(rect, obstacle)) return rect
        val height = rect.height
        val downTop = obstacle.bottom
        val upTop = obstacle.top - height
        val downFits = downTop + height <= 1f + EPS
        val upFits = upTop >= -EPS
        val inwardDown = corner == Corner.TOP_LEFT || corner == Corner.TOP_RIGHT
        val top = when {
            downFits && upFits -> {
                val down = downTop - rect.top
                val up = rect.top - upTop
                if (down < up || (down == up && inwardDown)) downTop else upTop
            }
            downFits -> downTop
            upFits -> upTop
            inwardDown -> downTop
            else -> upTop
        }.coerceIn(0f, (1f - height).coerceAtLeast(0f))
        return NormRect(rect.left, top, rect.right, top + height)
    }

    /** Alert（上方置中）跟浮水印外擴 [WATERMARK_CLEARANCE_U] 的範圍重疊時，往下移到那條下緣之下，並留在畫布內。 */
    fun alertBelowWatermark(alert: NormRect, watermark: NormRect, canvas: CanvasSize): NormRect {
        val obstacle = watermarkClearance(watermark, canvas)
        if (!overlaps(alert, obstacle)) return alert
        val top = obstacle.bottom.coerceAtMost((1f - alert.height).coerceAtLeast(0f))
        return NormRect(alert.left, top, alert.right, top + alert.height)
    }

    /** 浮水印外擴 [WATERMARK_CLEARANCE_U]（兩軸都是同樣的像素數）。 */
    fun watermarkClearance(watermark: NormRect, canvas: CanvasSize): NormRect {
        val u = unitPx(canvas) * WATERMARK_CLEARANCE_U
        val dx = u / canvas.width.coerceAtLeast(1)
        val dy = u / canvas.height.coerceAtLeast(1)
        return NormRect(watermark.left - dx, watermark.top - dy, watermark.right + dx, watermark.bottom + dy)
    }

    /** 兩塊有沒有重疊（只碰到邊不算）。 */
    fun overlaps(a: NormRect, b: NormRect): Boolean =
        a.left < b.right - EPS && b.left < a.right - EPS && a.top < b.bottom - EPS && b.top < a.bottom - EPS

    /** 浮水印在上方或下方角落時，從畫布邊緣算起要讓出多少（像素）：離邊距離＋底牌高＋間隔。 */
    private fun watermarkReservePx(canvas: CanvasSize): Float =
        (WATERMARK_MARGIN_U + WATERMARK_CLEARANCE_U) * unitPx(canvas) + watermarkHeightPx(canvas)

    /**
     * Alert 的位置：水平置中、偏上（上緣在 12%）。點陣圖以原像素大小貼，太大才等比縮到
     * 寬不超過畫布 60%、高不超過 30%。
     */
    fun alertRect(canvas: CanvasSize, bitmapWidth: Int, bitmapHeight: Int): NormRect {
        val w = canvas.width.coerceAtLeast(1).toFloat()
        val h = canvas.height.coerceAtLeast(1).toFloat()
        val bw = bitmapWidth.coerceAtLeast(1).toFloat()
        val bh = bitmapHeight.coerceAtLeast(1).toFloat()
        val scale = minOf(1f, 0.6f * w / bw, 0.3f * h / bh)
        val dw = bw * scale / w
        val dh = bh * scale / h
        val left = (1f - dw) / 2f
        val top = 0.12f
        return NormRect(left, top, left + dw, top + dh)
    }

    /** 把 [contentWidth]×[contentHeight] 的內容等比放進 [rect] 裡、置中（圖片圖層用）。 */
    fun fitInside(rect: NormRect, contentWidth: Int, contentHeight: Int, canvas: CanvasSize): NormRect {
        if (contentWidth <= 0 || contentHeight <= 0) return rect
        return fitAspect(
            rect,
            contentWidth.toFloat() / contentHeight,
            canvas.width.coerceAtLeast(1).toFloat(),
            canvas.height.coerceAtLeast(1).toFloat(),
        )
    }

    /** [rect] 換成畫布上的像素寬高，至少 1。 */
    fun pixelSize(rect: NormRect, canvas: CanvasSize): Pair<Int, Int> {
        val pw = Math.round(rect.width * canvas.width).coerceIn(1, canvas.width.coerceAtLeast(1))
        val ph = Math.round(rect.height * canvas.height).coerceIn(1, canvas.height.coerceAtLeast(1))
        return pw to ph
    }

    /** 不小於 [px] 的下一個 1.25 的整數次方（至少 16）。圖片解碼尺寸的分級用。 */
    fun sizeBucket(px: Int): Int {
        var size = 16.0
        while (size < px) size *= 1.25
        return Math.ceil(size).toInt()
    }

    /**
     * 使用者拖出來的矩形：每個值夾到 0..1，太小或顛倒就退回 [fallback]。
     * 設定檔可能被舊版本或壞資料寫進怪值，畫面上不能因此整層不見或畫出界。
     */
    fun sanitize(rect: NormRect, fallback: NormRect): NormRect {
        val l = rect.left.coerceIn(0f, 1f)
        val t = rect.top.coerceIn(0f, 1f)
        val r = rect.right.coerceIn(0f, 1f)
        val b = rect.bottom.coerceIn(0f, 1f)
        if (r - l < MIN_RECT || b - t < MIN_RECT || l.isNaN() || t.isNaN() || r.isNaN() || b.isNaN()) {
            return fallback
        }
        return NormRect(l, t, r, b)
    }

    private fun fitAspect(region: NormRect, aspect: Float, w: Float, h: Float): NormRect {
        val rw = region.width * w
        val rh = region.height * h
        if (rw <= 0f || rh <= 0f) return region
        return if (rw / rh > aspect) {
            val dw = rh * aspect / w
            val inset = (region.width - dw) / 2f
            NormRect(region.left + inset, region.top, region.right - inset, region.bottom)
        } else {
            val dh = rw / aspect / h
            val inset = (region.height - dh) / 2f
            NormRect(region.left, region.top + inset, region.right, region.bottom - inset)
        }
    }

    /** 直式畫布的預設鏡頭小窗：寬 42%、4:3。 */
    private fun portraitPip(w: Float, h: Float, centerX: Boolean, top: Float): NormRect {
        val widthPx = 0.42f * w
        val heightN = widthPx * 3f / 4f / h
        val left = if (centerX) (1f - 0.42f) / 2f else 0.05f
        val clampedTop = top.coerceAtMost(1f - heightN - 0.02f).coerceAtLeast(0f)
        return NormRect(left, clampedTop, left + 0.42f, clampedTop + heightN)
    }
}
