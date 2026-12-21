package com.dylan.remotepad.core.live.engine

import android.graphics.Bitmap
import android.view.Surface
import com.dylan.remotepad.core.live.api.CameraShape
import com.dylan.remotepad.core.live.api.CanvasSize
import com.dylan.remotepad.core.live.api.LiveOrientation
import com.dylan.remotepad.core.live.api.LiveSettings
import com.dylan.remotepad.core.live.api.NormRect
import com.dylan.remotepad.core.live.api.SceneKind
import com.dylan.remotepad.core.live.video.SceneSnapshot
import com.dylan.remotepad.core.session.ProFeature
import kotlinx.coroutines.flow.StateFlow

/**
 * 引擎內部各塊之間的契約（docs/28 §7）。畫面與串流頁不碰這裡，只碰 `api` 套件。
 */

/** 組一張畫布的場景需要知道的事。 */
data class SceneInput(
    /** 已經過權益與裝置能力的設定（`LiveController.effective`）。 */
    val settings: LiveSettings,
    val canvas: CanvasSize,
    val orientation: LiveOrientation,
    val scene: SceneKind,
    /** 隱私遮罩開著：遊戲畫面換成遮罩卡，鏡頭與其他圖層照常。 */
    val privacyCover: Boolean,
    /** 主機回報畫面不允許顯示：遊戲畫面換成提示卡（docs/28 §1.2）。 */
    val gameBlocked: Boolean,
    /** 主機那一路還在不在；不在時遊戲圖層不畫（外層會把場景切到 BRB）。 */
    val hostConnected: Boolean,
    /** 鏡頭輸入開著沒有；沒開就不要放鏡頭圖層。 */
    val cameraActive: Boolean,
    /** 浮水印是不是一定要畫（免費層）。 */
    val watermarkForced: Boolean,
    /** 聊天室疊加的點陣圖；沒有就不畫。 */
    val chat: OverlayFrame? = null,
    /** 正在播的 alert；沒有就不畫。 */
    val alert: OverlayFrame? = null,
)

/** 一張會變動的疊加點陣圖。內容變了 [version] 就要加一。 */
class OverlayFrame(val bitmap: Bitmap, val version: Long)

/**
 * 把設定變成合成器看得懂的場景（docs/28 §5.1）：版面模板、場景卡片、浮水印、圖片與文字圖層
 * 都在這裡畫成 Bitmap 並快取，內容沒變就沿用同一個 version。
 *
 * [compose] 在引擎的單一執行緒上呼叫，可以做 Canvas 繪製，但不要每次都重畫沒變的東西。
 */
interface SceneComposer {
    fun compose(input: SceneInput): SceneSnapshot

    /** 釋放快取的 Bitmap。直播結束時呼叫。 */
    fun release()
}

/** 版面模板的說明，給畫面列選單用（docs/28 §5.1）。 */
data class LayoutTemplate(
    val id: String,
    val orientation: LiveOrientation,
    /** 用到鏡頭或側欄，屬於 [ProFeature.LIVE_OVERLAYS]。 */
    val needsOverlays: Boolean,
)

/**
 * 一份設定排出來的畫面示意（docs/28 §5.1），座標都相對整張畫布。
 *
 * 開播前沒有真畫面；直播中手機上看到的也是遊戲本身，不是合成後送給觀眾的那一張。
 * 設定頁照這個畫一張縮圖，版面、鏡頭、浮水印各在哪才看得到。
 *
 * @param gameBackdrop 遊戲那一塊以外鋪著模糊放大的遊戲畫面（直式的置中、上下疊）；false 是黑底
 * @param camera 鏡頭小窗；沒開鏡頭、或這個版面沒有鏡頭的位置時 null
 * @param chat 聊天疊加；沒開時 null
 * @param watermark 浮水印；不顯示時 null
 */
data class SceneSketch(
    val game: NormRect,
    val gameBackdrop: Boolean,
    val camera: NormRect?,
    val cameraShape: CameraShape,
    val chat: NormRect?,
    val watermark: NormRect?,
)

interface LayoutCatalog {
    fun templates(orientation: LiveOrientation): List<LayoutTemplate>

    /**
     * [settings] 在 [orientation] 那張畫布上、「直播中」場景會排成什麼樣。跟引擎實際合成用的是同一套規劃，
     * 鏡頭讓浮水印之類的調整都算在內。
     *
     * @param settings 過了權益之後的設定（`LiveController.effective`），鏡頭沒解鎖就不會出現在示意裡
     * @param watermarkForced 關浮水印在收費又沒買：不管設定一律顯示
     */
    fun sketch(settings: LiveSettings, orientation: LiveOrientation, watermarkForced: Boolean): SceneSketch
}

/**
 * 鏡頭（docs/28 §7.5）。用 CameraX，自己持有一個 LifecycleOwner，不依賴任何 Activity。
 * 呼叫端負責先拿到 CAMERA 權限。
 */
interface LiveCamera {

    /** 這台裝置有沒有鏡頭、有沒有權限。 */
    fun available(): Boolean

    /**
     * 開鏡頭。CameraX 決定好解析度後呼叫 [surfaceProvider] 要一個 Surface 來畫
     * （引擎在裡面呼叫 `LiveCompositor.openCameraInput`）。
     *
     * [surfaceProvider] 回 null（合成器已釋放或開不起來）等同開鏡頭失敗：放棄這次 request 並呼叫 [onStopped]。
     *
     * @param lowFps 發熱降級時把幀率壓到 15
     */
    fun start(
        front: Boolean,
        lowFps: Boolean,
        surfaceProvider: (width: Int, height: Int, rotationDegrees: Int) -> Surface?,
        onStopped: () -> Unit,
    )

    fun stop()

    val running: StateFlow<Boolean>
}

/**
 * 直播這一側的權益判定（docs/28 §9）。引擎只問這個，不直接看購買狀態，
 * 所以日後多一種權益來源（訂閱）不用動引擎（docs/28 §9.3 第 3 點）。
 */
interface LiveEntitlements {

    /**
     * 這個功能現在能不能用：不收費、已擁有，或（只限進階四項 [ProFeature.LiveAdvanced]）這一場在試用額度內。
     * 關浮水印不吃試用：試用場的浮水印照樣強制。
     */
    fun allows(feature: ProFeature): Boolean

    /**
     * 現在屬於哪一層（`live_start` 埋點用）。[allows] 只回答「能不能用」，分不出「沒在賣所以放行」與
     * 「買過了」，這裡分得出來。直播進行中（[onStreamStarted] 之後）[EntitlementTier.TRIAL] 表示這一場算試用；
     * 沒在直播時表示還有試用額度。
     */
    val tier: EntitlementTier

    /** 試用還剩幾場；已擁有 Pro，或進階四項這次啟動不收費（沒有試用可言）時為 null。 */
    val trialStreamsLeft: StateFlow<Int?>

    /**
     * 權益的對外狀態（擁有與否、[trialStreamsLeft]）一變就遞增。引擎靠它重算生效設定。
     *
     * 不能只看 [trialStreamsLeft]：早期用戶（進階不收費、浮水印在收）買 Pro 前後它都是 null，
     * 只看它的話買完浮水印還在。
     */
    val revision: StateFlow<Long>

    /** 一場直播開始；回傳這一場是不是算試用（總結頁要說明）。 */
    fun onStreamStarted(): Boolean

    /** 一場直播結束。不滿 5 分鐘的試用場不扣額度（docs/28 §9.2）。 */
    fun onStreamEnded(durationMs: Long)
}

/** 直播權益的層級（[LiveEntitlements.tier]）。 */
enum class EntitlementTier {
    /** 直播什麼都沒收費（`live_paid_since` 沒套到這個人、`live_watermark_paid` 也關著）：全部放行，也不記試用。 */
    NOT_SELLING,

    /** 擁有 Pro（買過，或付費下載期的舊用戶）。 */
    OWNED,

    /**
     * 早期用戶：進階四項不收費（安裝早於 `live_paid_since`，或時間戳沒設），沒有試用；
     * 關浮水印仍可能在收費（`live_watermark_paid`），沒買的話浮水印照樣強制。
     */
    EARLY,

    /** 試用：這一場算試用，或（沒在直播時）還有額度。 */
    TRIAL,

    /** 免費層：進階四項在收費、沒擁有、試用用完。 */
    FREE,
}

/** 聊天室疊加與 alert 的來源（L7 實作；沒人提供時引擎當作沒有）。 */
interface OverlayFeed {
    val chat: StateFlow<OverlayFrame?>
    val alert: StateFlow<OverlayFrame?>

    /** 觀看人數；平台不提供時為 null。 */
    val viewers: StateFlow<Int?>

    /** 直播開始與結束時引擎會呼叫，讓來源連上或斷開聊天室。 */
    fun onLiveStarted(destinationIds: List<String>, canvas: CanvasSize)
    fun onLiveEnded()
}
