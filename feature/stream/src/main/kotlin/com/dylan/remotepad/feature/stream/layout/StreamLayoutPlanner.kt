package com.dylan.remotepad.feature.stream.layout

import com.dylan.remotepad.core.data.prefs.StreamLayoutMode
import com.dylan.remotepad.core.input.layout.PadControlSpec
import com.dylan.remotepad.core.input.layout.PadLayout
import com.dylan.remotepad.core.input.layout.PadOrientation
import com.dylan.remotepad.core.input.layout.boxIn
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** 視窗像素座標下的矩形。純 Kotlin，版面計算與單測共用。 */
data class LayoutRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
    val centerX: Float get() = (left + right) / 2f
    val centerY: Float get() = (top + bottom) / 2f
    val isEmpty: Boolean get() = width <= 0f || height <= 0f

    /** 邊貼邊不算相交：分割版面裡畫面與手柄剛好相鄰是合法的。 */
    fun intersects(other: LayoutRect): Boolean =
        left < other.right && other.left < right && top < other.bottom && other.top < bottom

    fun inflate(amount: Float): LayoutRect =
        LayoutRect(left - amount, top - amount, right + amount, bottom + amount)
}

/** 摺疊機的轉軸（半開或會隔開畫面的那一條）；[vertical] 為 true 是書本模式。 */
data class Hinge(val bounds: LayoutRect, val vertical: Boolean)

/**
 * 串流頁量到的視窗狀態。
 *
 * @param safeLeft 等四邊：挖孔與系統手勢區的邊襯（04 §5.2 沉浸頁規則），分割時畫面與手柄都避開。
 * @param largeScreen `smallestScreenWidthDp >= 600`；手機（false）且沒有轉軸時一律疊加。
 * @param smallestWidthDp `smallestScreenWidthDp` 原值；精簡佈局要靠它判小螢幕（15 §2.5）。
 *   預設 0 代表還沒量到，這時不做任何依它而定的降級。
 * @param gap 畫面與手柄之間、以及它們與轉軸之間留的空隙。
 * @param inPip 在子母畫面小窗裡：只顯示畫面。
 */
data class StreamWindow(
    val width: Float,
    val height: Float,
    val safeLeft: Float = 0f,
    val safeTop: Float = 0f,
    val safeRight: Float = 0f,
    val safeBottom: Float = 0f,
    val largeScreen: Boolean,
    val smallestWidthDp: Int = 0,
    val hinge: Hinge? = null,
    val gap: Float = 0f,
    val inPip: Boolean = false,
) {
    /**
     * 小螢幕：精簡佈局在這裡退回標準（15 §2.5）。
     *
     * 精簡把所有控件縮到 0.7 倍，在 sw360dp 以下的機器上面鍵會小到按不準
     * （0.084 × 短邊，在 320dp 寬的機器上不到 27dp，遠低於 05 §6 的 44dp 最小觸控目標）。
     * 還沒量到尺寸（0）時不判小螢幕，寧可先給預設也不要一開始就閃一次佈局。
     */
    val compactTooSmall: Boolean get() = smallestWidthDp in 1 until COMPACT_MIN_WIDTH_DP

    companion object {
        /** 精簡佈局的最小 `smallestScreenWidthDp`（15 §2.5）。 */
        const val COMPACT_MIN_WIDTH_DP: Int = 360
    }
}

/** 實際採用的版面。 */
enum class StreamLayoutKind {
    /** 手柄疊在全螢幕畫面上（手機與以往的做法）。 */
    OVERLAY,

    /** 畫面在上、手柄在下：平板直向，或摺疊機桌面模式（水平轉軸）。 */
    STACKED,

    /** 畫面與手柄左右避讓：平板橫向選分割，或摺疊機書本模式（垂直轉軸）。 */
    SIDE,

    /**
     * 畫面完全不在這台裝置上：外接螢幕已接管，手機整面都是手柄（13 §6 批次 2）。
     *
     * 與 [OVERLAY] 的差別在於「底下沒有畫面」：按鍵背後的遮罩沒有意義（沒有亮色遊戲畫面
     * 要壓），快捷面板的版面那一組也不該再給選。
     */
    PAD_ONLY,
}

data class StreamLayoutInput(
    val window: StreamWindow,
    val mode: StreamLayoutMode,
    /** 虛擬手柄這一刻畫不畫；不畫時分割沒有意義，直接全畫面。 */
    val padShown: Boolean,
    val videoAspect: Float,
    val landscape: PadLayout,
    val portrait: PadLayout,
    /**
     * 外接螢幕已接管（13）：畫面在電視上，這個視窗只剩手柄。
     *
     * 預設 false，手機與平板在沒有接外接螢幕時的行為與這一批之前完全相同。
     */
    val externalActive: Boolean = false,
)

/**
 * @param video 畫面矩形；null 代表照舊填滿整個視窗。
 * @param pad 要交給畫布與引擎的佈局。畫布永遠是整個視窗，分割時控件座標已經換算到手柄區裡，
 *   所以繪製與命中判定用的是同一份，不會出現「看到的鍵和按得到的位置不一樣」。
 */
data class StreamLayoutPlan(
    val kind: StreamLayoutKind,
    val video: LayoutRect?,
    val pad: PadLayout,
)

/**
 * 平板與摺疊機的分割版面（01 §4.7：畫面與虛擬手柄不重疊）。
 *
 * 輸入視窗尺寸、轉軸、兩套內建佈局與影片比例，輸出畫面矩形與換算過的手柄佈局。
 * 所有控件的換算都是**等比縮放 + 平移**（尺寸以短邊為基準，見 `PadControlSpec.boxIn`），
 * 同一組控件之間的相對位置不變，原本不重疊的鍵換算後也不重疊。
 */
object StreamLayoutPlanner {

    fun resolveKind(input: StreamLayoutInput): StreamLayoutKind {
        val window = input.window
        // 畫面不在這個視窗裡，沒有東西要避讓：手柄拿整面，比例與轉軸都不必算
        if (input.externalActive) return StreamLayoutKind.PAD_ONLY
        if (!input.padShown || input.mode == StreamLayoutMode.OVERLAY) return StreamLayoutKind.OVERLAY
        if (window.width <= 0f || window.height <= 0f) return StreamLayoutKind.OVERLAY
        // 轉軸優先於尺寸：半開的摺疊機不管自動或分割都該避開轉軸（手機本身不會回報轉軸）
        window.hinge?.let { return if (it.vertical) StreamLayoutKind.SIDE else StreamLayoutKind.STACKED }
        if (!window.largeScreen) return StreamLayoutKind.OVERLAY
        if (window.height > window.width) return StreamLayoutKind.STACKED
        return if (input.mode == StreamLayoutMode.SPLIT) StreamLayoutKind.SIDE else StreamLayoutKind.OVERLAY
    }

    fun plan(input: StreamLayoutInput): StreamLayoutPlan {
        val overlay = StreamLayoutPlan(StreamLayoutKind.OVERLAY, video = null, pad = input.landscape)
        if (input.externalActive) {
            return StreamLayoutPlan(StreamLayoutKind.PAD_ONLY, video = null, pad = input.landscape)
        }
        val window = input.window
        val safe = LayoutRect(
            left = window.safeLeft,
            top = window.safeTop,
            right = window.width - window.safeRight,
            bottom = window.height - window.safeBottom,
        )
        if (safe.isEmpty) return overlay
        val aspect = if (input.videoAspect.isFinite() && input.videoAspect > 0f) input.videoAspect else DEFAULT_ASPECT
        val hinge = window.hinge
        // 任何一種分割算不出合理結果（視窗太小、轉軸不在安全區內）都退回疊加，不留半套版面
        return when (resolveKind(input)) {
            StreamLayoutKind.OVERLAY, StreamLayoutKind.PAD_ONLY -> overlay
            StreamLayoutKind.STACKED -> stacked(input, safe, aspect, hinge) ?: overlay
            StreamLayoutKind.SIDE ->
                if (hinge != null) book(input, safe, aspect, hinge) else sideBySide(input, safe, aspect) ?: overlay
        } ?: overlay
    }

    /** 上下分：畫面在上、手柄在下。 */
    private fun stacked(input: StreamLayoutInput, safe: LayoutRect, aspect: Float, hinge: Hinge?): StreamLayoutPlan? {
        val gap = input.window.gap
        if (hinge != null) {
            // 桌面模式：轉軸以上給畫面、以下給手柄，轉軸本身什麼都不放
            val videoRegion = safe.copy(bottom = min(safe.bottom, hinge.bounds.top - gap / 2f))
            val padRegion = safe.copy(top = max(safe.top, hinge.bounds.bottom + gap / 2f))
            val pad = bestFit(input, padRegion) ?: return null
            val video = fitAspect(videoRegion, aspect) ?: return null
            return StreamLayoutPlan(StreamLayoutKind.STACKED, video, pad.layout)
        }
        // 沒有轉軸：先替畫面保留滿寬的高度（但不超過一半，手柄區要夠大），手柄塞進剩下的區域並靠底，
        // 手柄縮完之後上方多出來的空間再還給畫面
        val reserved = min(safe.width / aspect, safe.height * STACKED_MAX_VIDEO_FRACTION)
        val padRegion = safe.copy(top = safe.top + reserved + gap)
        val pad = bestFit(input, padRegion) ?: return null
        val video = fitAspect(safe.copy(bottom = pad.bounds.top - gap), aspect) ?: return null
        return StreamLayoutPlan(StreamLayoutKind.STACKED, video, pad.layout)
    }

    /** 書本模式：轉軸左邊畫面、右邊手柄。 */
    private fun book(input: StreamLayoutInput, safe: LayoutRect, aspect: Float, hinge: Hinge): StreamLayoutPlan? {
        val gap = input.window.gap
        val videoRegion = safe.copy(right = min(safe.right, hinge.bounds.left - gap / 2f))
        val padRegion = safe.copy(left = max(safe.left, hinge.bounds.right + gap / 2f))
        val pad = bestFit(input, padRegion) ?: return null
        val video = fitAspect(videoRegion, aspect) ?: return null
        return StreamLayoutPlan(StreamLayoutKind.SIDE, video, pad.layout)
    }

    /**
     * 平板橫向選分割。
     *
     * 橫向標準佈局的觸控板與功能鍵在正中間，保持原尺寸的話畫面找不到任何夠大的空位。
     * 做法是把控件分成左、中、右三組，各自朝底邊的左角、中點、右角等比縮小，
     * 讓出上方與中間的空間，再找不碰任何控件的最大比例矩形。縮放從 1 往下試，
     * 畫面寬度到視窗一半就停，手柄不必縮得比需要的更小。
     */
    private fun sideBySide(input: StreamLayoutInput, safe: LayoutRect, aspect: Float): StreamLayoutPlan? {
        val window = input.window
        var fallback: StreamLayoutPlan? = null
        for (step in 0..SIDE_SCALE_STEPS) {
            val scale = 1f - step * SIDE_SCALE_STEP
            val pad = anchoredScale(input.landscape, window.width, window.height, safe, scale)
            val obstacles = controlBoxes(pad, window.width, window.height).map { it.inflate(window.gap) }
            val video = largestFreeRect(safe, obstacles, aspect) ?: continue
            val plan = StreamLayoutPlan(StreamLayoutKind.SIDE, video, pad)
            if (video.width >= safe.width * SIDE_MIN_VIDEO_WIDTH_FRACTION) return plan
            fallback = plan
        }
        return fallback
    }

    /** 分組朝底邊錨點縮放（見 [sideBySide]）。畫布就是整個視窗。 */
    internal fun anchoredScale(
        layout: PadLayout,
        width: Float,
        height: Float,
        safe: LayoutRect,
        scale: Float,
    ): PadLayout {
        val shortSide = min(width, height)
        val controls = layout.controls.map { spec ->
            val box = spec.boxIn(width, height)
            val (fromX, toX) = when {
                spec.centerX < GROUP_LEFT_MAX -> 0f to safe.left
                spec.centerX > GROUP_RIGHT_MIN -> width to safe.right
                else -> width / 2f to safe.centerX
            }
            val x = toX + (box.centerX - fromX) * scale
            val y = safe.bottom + (box.centerY - height) * scale
            spec.relocated(x, y, width, height, spec.size * scale, shortSide)
        }
        return layout.copy(controls = controls)
    }

    private class Fitted(val layout: PadLayout, val bounds: LayoutRect, val scale: Float)

    /** 橫向、直向佈局各試一次，取能放得比較大的那套（手柄區偏直就會選到直向佈局）。 */
    private fun bestFit(input: StreamLayoutInput, region: LayoutRect): Fitted? {
        if (region.isEmpty) return null
        val window = input.window
        val candidates = listOfNotNull(
            fitInto(input.landscape, window.width, window.height, region),
            fitInto(input.portrait, window.width, window.height, region),
        )
        return candidates.maxByOrNull { it.scale }?.takeIf { it.scale >= MIN_PAD_SCALE }
    }

    /**
     * 把整套佈局等比塞進 [region]：水平置中、靠底（上方留給 HUD 與畫面）。
     *
     * 控件先在它**設計時的畫布**上量出外框（橫向佈局是長邊當寬，直向佈局是短邊當寬），
     * 而不是在手柄區上量：直接把直向佈局的比例座標套到一塊近乎正方形的區域，縱向會被壓扁、鍵疊在一起。
     */
    private fun fitInto(layout: PadLayout, width: Float, height: Float, region: LayoutRect): Fitted? {
        val longSide = max(width, height)
        val shortSide = min(width, height)
        val designWidth = if (layout.orientation == PadOrientation.PORTRAIT) shortSide else longSide
        val designHeight = if (layout.orientation == PadOrientation.PORTRAIT) longSide else shortSide
        val visible = layout.controls.filter { it.visible }
        if (visible.isEmpty()) return null
        val boxes = visible.map { it.boxIn(designWidth, designHeight) }
        val left = boxes.minOf { it.left }
        val top = boxes.minOf { it.top }
        val right = boxes.maxOf { it.right }
        val bottom = boxes.maxOf { it.bottom }
        if (right <= left || bottom <= top) return null
        val scale = minOf(MAX_PAD_SCALE, region.width / (right - left), region.height / (bottom - top))
        if (scale <= 0f) return null
        val placedWidth = (right - left) * scale
        val placedHeight = (bottom - top) * scale
        val originX = region.centerX - placedWidth / 2f
        val originY = region.bottom - placedHeight
        val controls = layout.controls.map { spec ->
            val box = spec.boxIn(designWidth, designHeight)
            spec.relocated(
                x = originX + (box.centerX - left) * scale,
                y = originY + (box.centerY - top) * scale,
                width = width,
                height = height,
                // 設計畫布與實際畫布的短邊相同，所以 size 直接乘縮放倍率就是等比
                size = spec.size * scale,
                shortSide = shortSide,
            )
        }
        return Fitted(
            layout = layout.copy(controls = controls),
            bounds = LayoutRect(originX, originY, originX + placedWidth, originY + placedHeight),
            scale = scale,
        )
    }

    /** 在 [region] 裡置中放一個 [aspect] 比例的最大矩形。 */
    internal fun fitAspect(region: LayoutRect, aspect: Float): LayoutRect? {
        if (region.isEmpty) return null
        val width = min(region.width, region.height * aspect)
        val height = width / aspect
        if (width < MIN_VIDEO_EDGE || height < MIN_VIDEO_EDGE) return null
        val left = region.centerX - width / 2f
        val top = region.centerY - height / 2f
        return LayoutRect(left, top, left + width, top + height)
    }

    /**
     * 不碰任何 [obstacles] 的最大 [aspect] 比例矩形；面積相同時取離 [bounds] 中心最近的（置中）。
     *
     * 候選的上下緣只可能是安全區邊界或某個障礙物的邊，逐一列舉水平帶，
     * 在帶內找出沒被擋住的最寬區間，再放進比例矩形。控件數量是二十個上下，列舉成本可以忽略。
     */
    internal fun largestFreeRect(bounds: LayoutRect, obstacles: List<LayoutRect>, aspect: Float): LayoutRect? {
        val relevant = obstacles.filter { it.intersects(bounds) }
        val tops = (listOf(bounds.top) + relevant.map { it.bottom }).filter { it >= bounds.top && it < bounds.bottom }
        val bottoms = (listOf(bounds.bottom) + relevant.map { it.top }).filter { it > bounds.top && it <= bounds.bottom }
        var best: LayoutRect? = null
        var bestArea = 0f

        fun consider(candidate: LayoutRect?) {
            candidate ?: return
            val area = candidate.width * candidate.height
            val current = best
            val better = current == null || area > bestArea + AREA_EPSILON ||
                (abs(area - bestArea) <= AREA_EPSILON && distance(candidate, bounds) < distance(current, bounds))
            if (better) {
                best = candidate
                bestArea = area
            }
        }

        for (top in tops) {
            for (bottom in bottoms) {
                if (bottom <= top) continue
                val blocked = relevant
                    .filter { it.top < bottom && it.bottom > top }
                    .map { max(it.left, bounds.left) to min(it.right, bounds.right) }
                    .sortedBy { it.first }
                var cursor = bounds.left
                for ((blockLeft, blockRight) in blocked) {
                    if (blockLeft > cursor) consider(fitAspect(LayoutRect(cursor, top, blockLeft, bottom), aspect))
                    cursor = max(cursor, blockRight)
                }
                if (bounds.right > cursor) consider(fitAspect(LayoutRect(cursor, top, bounds.right, bottom), aspect))
            }
        }
        return best
    }

    /** 佈局在畫布上的控件外框（只算看得見的）。 */
    fun controlBoxes(layout: PadLayout, width: Float, height: Float): List<LayoutRect> =
        layout.controls.filter { it.visible }.map { spec ->
            val box = spec.boxIn(width, height)
            LayoutRect(box.left, box.top, box.right, box.bottom)
        }

    private fun distance(rect: LayoutRect, bounds: LayoutRect): Float =
        abs(rect.centerX - bounds.centerX) + abs(rect.centerY - bounds.centerY)

    /** 像素中心與尺寸 → 對整個畫布的比例座標（`PadControlSpec` 的座標系）。 */
    private fun PadControlSpec.relocated(
        x: Float,
        y: Float,
        width: Float,
        height: Float,
        size: Float,
        shortSide: Float,
    ): PadControlSpec {
        // shortSide 只用來確認畫布有效；size 本來就是對短邊的比例
        if (shortSide <= 0f) return this
        return copy(centerX = x / width, centerY = y / height, size = size)
    }

    private const val DEFAULT_ASPECT = 16f / 9f

    /** 上下分時畫面最多佔安全區高度的一半，手柄區不能被擠得太小。 */
    private const val STACKED_MAX_VIDEO_FRACTION = 0.5f

    /** 手柄最多原尺寸，不放大；小於這個倍率就太小不好按，放棄分割。 */
    private const val MAX_PAD_SCALE = 1f
    private const val MIN_PAD_SCALE = 0.45f

    /** 橫向分割的縮放嘗試：1.0、0.95……到 0.55。 */
    private const val SIDE_SCALE_STEP = 0.05f
    private const val SIDE_SCALE_STEPS = 9
    private const val SIDE_MIN_VIDEO_WIDTH_FRACTION = 0.5f

    /** 橫向佈局分組的界線（比例座標）：功能鍵在 0.40／0.60，觸控板與 PS 在 0.50。 */
    private const val GROUP_LEFT_MAX = 0.45f
    private const val GROUP_RIGHT_MIN = 0.55f

    private const val MIN_VIDEO_EDGE = 1f
    private const val AREA_EPSILON = 1f
}
