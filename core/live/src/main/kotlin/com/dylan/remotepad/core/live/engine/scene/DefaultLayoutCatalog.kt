package com.dylan.remotepad.core.live.engine.scene

import com.dylan.remotepad.core.live.api.CanvasSize
import com.dylan.remotepad.core.live.api.LiveOrientation
import com.dylan.remotepad.core.live.api.LiveSettings
import com.dylan.remotepad.core.live.api.NormRect
import com.dylan.remotepad.core.live.api.SceneKind
import com.dylan.remotepad.core.live.engine.LayoutCatalog
import com.dylan.remotepad.core.live.engine.LayoutTemplate
import com.dylan.remotepad.core.live.engine.SceneSketch
import javax.inject.Inject
import javax.inject.Singleton

/** 內建的版面目錄（docs/28 §5.1）。內容在 [LiveLayouts]。 */
@Singleton
class DefaultLayoutCatalog @Inject constructor() : LayoutCatalog {
    override fun templates(orientation: LiveOrientation): List<LayoutTemplate> =
        LiveLayouts.templates(orientation)

    override fun sketch(settings: LiveSettings, orientation: LiveOrientation, watermarkForced: Boolean): SceneSketch {
        // 位置都是相對值，畫布多大不影響結果；用 1080p 那一檔算，浮水印的大小才是常見的比例
        val canvas = when (orientation) {
            LiveOrientation.LANDSCAPE -> CanvasSize(1920, 1080)
            LiveOrientation.PORTRAIT -> CanvasSize(1080, 1920)
        }
        val layers = ScenePlanner.plan(
            PlanInput(
                settings = settings,
                canvas = canvas,
                orientation = orientation,
                scene = SceneKind.LIVE,
                privacyCover = false,
                gameBlocked = false,
                hostConnected = true,
                cameraActive = settings.camera.enabled,
                watermarkForced = watermarkForced,
                hasChat = settings.chatOverlay.enabled,
            ),
        )
        val game = layers.firstNotNullOfOrNull { it as? PlannedLayer.Game }
        return SceneSketch(
            game = game?.rect ?: NormRect.FULL,
            gameBackdrop = game?.backdrop == true,
            camera = layers.firstNotNullOfOrNull { it as? PlannedLayer.Camera }?.rect,
            cameraShape = settings.camera.shape,
            chat = layers.firstNotNullOfOrNull { it as? PlannedLayer.Chat }?.rect,
            watermark = layers.firstNotNullOfOrNull { it as? PlannedLayer.Watermark }?.rect,
        )
    }
}
