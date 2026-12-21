package com.dylan.remotepad.core.live.engine.scene

import com.dylan.remotepad.core.live.api.CameraShape
import com.dylan.remotepad.core.live.api.CanvasSize
import com.dylan.remotepad.core.live.api.CustomLayer
import com.dylan.remotepad.core.live.api.LiveOrientation
import com.dylan.remotepad.core.live.api.LiveSettings
import com.dylan.remotepad.core.live.api.NormRect
import com.dylan.remotepad.core.live.api.SceneKind
import com.dylan.remotepad.core.live.engine.camera.CameraRotation
import com.dylan.remotepad.core.live.video.GameFit

/** 整張或一塊區域的卡片要寫什麼。 */
internal enum class CardKind { STARTING, BRB, ENDED, BLOCKED, PRIVACY }

/**
 * `SceneInput` 去掉 Bitmap 之後的樣子，讓決定「要哪些圖層、放哪」的邏輯能在 JVM 上測。
 *
 * @param alertWidth／alertHeight 正在播的 alert 點陣圖像素大小；沒有 alert 時為 0
 * @param watermarkWidth／watermarkHeight 畫好的浮水印點陣圖像素大小；0 時用 [SceneGeometry] 的估計值
 */
internal data class PlanInput(
    val settings: LiveSettings,
    val canvas: CanvasSize,
    val orientation: LiveOrientation,
    val scene: SceneKind,
    val privacyCover: Boolean,
    val gameBlocked: Boolean,
    val hostConnected: Boolean,
    val cameraActive: Boolean,
    val watermarkForced: Boolean,
    val hasChat: Boolean,
    val alertWidth: Int = 0,
    val alertHeight: Int = 0,
    val watermarkWidth: Int = 0,
    val watermarkHeight: Int = 0,
)

/** 規劃好的一層。由下往上排；畫成 Bitmap 的事交給 [DefaultSceneComposer]。 */
internal sealed interface PlannedLayer {
    data class Game(val rect: NormRect, val fit: GameFit, val backdrop: Boolean) : PlannedLayer

    data class Camera(
        val rect: NormRect,
        val shape: CameraShape,
        val mirror: Boolean,
        val borderWidth: Float,
    ) : PlannedLayer

    /** @param fullCanvas true 是整張場景卡（可帶自訂底圖），false 是蓋在遊戲區的提示卡 */
    data class Card(val kind: CardKind, val rect: NormRect, val fullCanvas: Boolean) : PlannedLayer

    /** 圖片的最終位置要等解碼出寬高才知道，這裡給的是使用者的矩形。 */
    data class Custom(val layer: CustomLayer, val rect: NormRect) : PlannedLayer

    data class Chat(val rect: NormRect) : PlannedLayer

    data class Alert(val rect: NormRect) : PlannedLayer

    data class Watermark(val rect: NormRect) : PlannedLayer
}

/**
 * 決定一張畫布上要放哪些圖層（docs/28 §5.1）。純函式。
 *
 * 由下往上：遊戲（或代替它的卡片）→ 鏡頭 → 自訂圖層 → 聊天室 → alert → 浮水印。
 * 浮水印永遠最上面，免費層的「一定看得到」才成立。
 *
 * 浮水印的位置是固定的，鏡頭、聊天室與 alert 跟它重疊時由它們讓開（[SceneGeometry.avoidWatermark]），
 * 只改這一幀算出來的位置。自訂圖層是使用者自己擺的，不推。
 */
internal object ScenePlanner {

    /** 鏡頭小窗邊框：畫布短邊的 0.4%（720p 約 3 px）。 */
    const val CAMERA_BORDER = 0.004f

    /** 這一幀要不要畫浮水印。合成器也用它決定要不要先備好點陣圖。 */
    fun showsWatermark(settings: LiveSettings, forced: Boolean): Boolean = forced || settings.watermarkEnabled

    fun plan(input: PlanInput): List<PlannedLayer> {
        val s = input.settings
        val layers = ArrayList<PlannedLayer>(8)
        val hasAlert = s.alertsEnabled && input.alertWidth > 0 && input.alertHeight > 0
        // 浮水印先定位置，其他疊層再照它讓
        val watermark = if (showsWatermark(s, input.watermarkForced)) watermarkRect(input) else null

        when (input.scene) {
            SceneKind.LIVE -> {
                val regions = SceneGeometry.regions(
                    s.layoutId,
                    input.orientation,
                    input.canvas,
                    s.camera,
                    s.chatOverlay,
                    watermarkCorner = if (watermark != null) s.watermarkCorner else null,
                )
                when {
                    // 隱私遮罩優先於封鎖提示：使用者主動要蓋的，不能因為主機也在擋就露出別的字
                    input.privacyCover -> layers += PlannedLayer.Card(CardKind.PRIVACY, regions.gameRegion, fullCanvas = false)
                    // 主機不在就沒有畫面可畫（引擎隨後會切 BRB），這時也不用提示卡
                    !input.hostConnected -> Unit
                    input.gameBlocked -> layers += PlannedLayer.Card(CardKind.BLOCKED, regions.gameRegion, fullCanvas = false)
                    else -> layers += PlannedLayer.Game(regions.gameRegion, regions.gameFit, regions.gameBackdrop)
                }
                if (input.cameraActive && regions.camera != null) layers += camera(input, avoid(input, regions.camera, watermark))
                for (custom in s.customLayers) {
                    if (!custom.visible) continue
                    val hasText = !custom.text.isNullOrBlank()
                    val hasImage = !custom.imagePath.isNullOrBlank()
                    if (!hasText && !hasImage) continue
                    val raw = if (input.orientation == LiveOrientation.LANDSCAPE) custom.rectLandscape else custom.rectPortrait
                    val rect = SceneGeometry.sanitize(raw, INVALID)
                    if (rect === INVALID) continue
                    layers += PlannedLayer.Custom(custom, rect)
                }
                if (input.hasChat && s.chatOverlay.enabled && regions.chat != null) {
                    layers += PlannedLayer.Chat(avoid(input, regions.chat, watermark))
                }
                if (hasAlert) layers += alert(input, watermark)
            }

            SceneKind.STARTING, SceneKind.BRB, SceneKind.ENDED -> {
                val kind = when (input.scene) {
                    SceneKind.STARTING -> CardKind.STARTING
                    SceneKind.BRB -> CardKind.BRB
                    else -> CardKind.ENDED
                }
                layers += PlannedLayer.Card(kind, NormRect.FULL, fullCanvas = true)
                // 「即將開始」「馬上回來」時讓觀眾看得到人；「已結束」就收乾淨
                if (input.cameraActive && kind != CardKind.ENDED) {
                    val rect = SceneGeometry.cardCamera(input.canvas, input.orientation, s.watermarkCorner)
                    layers += camera(input, avoid(input, rect, watermark))
                }
                // 休息中有人追蹤／贈禮照樣要跳，結束卡不跳
                if (hasAlert && kind != CardKind.ENDED) layers += alert(input, watermark)
            }
        }

        if (watermark != null) layers += PlannedLayer.Watermark(watermark)
        return layers
    }

    /** 浮水印在這張畫布上的位置：定位框跟著版面走（[SceneGeometry.watermarkFrame]），大小用畫好的點陣圖。 */
    private fun watermarkRect(input: PlanInput): NormRect {
        val s = input.settings
        val frame = SceneGeometry.watermarkFrame(
            s.layoutId,
            input.orientation,
            input.canvas,
            fullCanvasCard = input.scene != SceneKind.LIVE,
        )
        val width = input.watermarkWidth.takeIf { it > 0 } ?: SceneGeometry.estimatedWatermarkWidthPx(input.canvas)
        val height = input.watermarkHeight.takeIf { it > 0 } ?: SceneGeometry.watermarkHeightPx(input.canvas)
        return SceneGeometry.watermarkRect(s.watermarkCorner, frame, input.canvas, width, height)
    }

    private fun avoid(input: PlanInput, rect: NormRect, watermark: NormRect?): NormRect =
        if (watermark == null) rect else SceneGeometry.avoidWatermark(rect, watermark, input.settings.watermarkCorner, input.canvas)

    private fun camera(input: PlanInput, rect: NormRect): PlannedLayer.Camera {
        val cam = input.settings.camera
        return PlannedLayer.Camera(
            rect = rect,
            shape = cam.shape,
            mirror = layerMirror(cam.mirror, cam.front),
            borderWidth = if (cam.border) CAMERA_BORDER else 0f,
        )
    }

    /**
     * `CameraLayer.mirror` 是「合成器要不要再左右翻一次」，`CameraSettings.mirror` 是「觀眾看到的是不是
     * 自拍那種鏡像」，兩者在前鏡頭時相反：前鏡頭直接畫進 SurfaceTexture 時相機服務已經翻過一次
     * （見 [CameraRotation.isPreMirrored]）。
     */
    fun layerMirror(settingsMirror: Boolean, front: Boolean): Boolean =
        settingsMirror != CameraRotation.isPreMirrored(front, hasCameraTransform = true)

    private fun alert(input: PlanInput, watermark: NormRect?): PlannedLayer.Alert {
        val rect = SceneGeometry.alertRect(input.canvas, input.alertWidth, input.alertHeight)
        return PlannedLayer.Alert(if (watermark == null) rect else SceneGeometry.alertBelowWatermark(rect, watermark, input.canvas))
    }

    /** sanitize 的退回值哨兵：自訂圖層的矩形壞掉就整層略過，不要跑到別的地方。 */
    private val INVALID = NormRect(0f, 0f, 0f, 0f)
}
