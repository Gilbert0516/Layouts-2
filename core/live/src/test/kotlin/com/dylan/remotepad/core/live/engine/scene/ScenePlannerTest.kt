package com.dylan.remotepad.core.live.engine.scene

import com.dylan.remotepad.core.live.api.CameraSettings
import com.dylan.remotepad.core.live.api.CanvasSize
import com.dylan.remotepad.core.live.api.ChatOverlaySettings
import com.dylan.remotepad.core.live.api.Corner
import com.dylan.remotepad.core.live.api.CustomLayer
import com.dylan.remotepad.core.live.api.LiveOrientation
import com.dylan.remotepad.core.live.api.LiveSettings
import com.dylan.remotepad.core.live.api.NormRect
import com.dylan.remotepad.core.live.api.SceneKind
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import org.junit.Test

class ScenePlannerTest {

    private val landscape = CanvasSize(1280, 720)

    private fun input(
        settings: LiveSettings = LiveSettings(),
        scene: SceneKind = SceneKind.LIVE,
        privacy: Boolean = false,
        blocked: Boolean = false,
        host: Boolean = true,
        camera: Boolean = false,
        forced: Boolean = false,
        chat: Boolean = false,
        alert: Pair<Int, Int>? = null,
        canvas: CanvasSize = landscape,
        orientation: LiveOrientation = LiveOrientation.LANDSCAPE,
    ) = PlanInput(
        settings = settings,
        canvas = canvas,
        orientation = orientation,
        scene = scene,
        privacyCover = privacy,
        gameBlocked = blocked,
        hostConnected = host,
        cameraActive = camera,
        watermarkForced = forced,
        hasChat = chat,
        alertWidth = alert?.first ?: 0,
        alertHeight = alert?.second ?: 0,
    )

    private inline fun <reified T : PlannedLayer> List<PlannedLayer>.only(): List<T> = filterIsInstance<T>()

    private fun List<PlannedLayer>.hasWatermark() = any { it is PlannedLayer.Watermark }

    private fun List<PlannedLayer>.watermark(): NormRect = only<PlannedLayer.Watermark>().single().rect

    private fun clearance(wm: NormRect, canvas: CanvasSize) = SceneGeometry.watermarkClearance(wm, canvas)

    @Test
    fun liveFullShowsGameAndWatermarkOnTop() {
        val layers = ScenePlanner.plan(input())
        assertIs<PlannedLayer.Game>(layers.first())
        assertIs<PlannedLayer.Watermark>(layers.last())
    }

    @Test
    fun watermarkFollowsSettingUnlessForced() {
        val off = LiveSettings(watermarkEnabled = false)
        assertFalse(ScenePlanner.plan(input(settings = off)).hasWatermark())
        assertTrue(ScenePlanner.plan(input(settings = off, forced = true)).hasWatermark())
        assertTrue(ScenePlanner.plan(input(settings = off, scene = SceneKind.BRB, forced = true)).hasWatermark())
    }

    @Test
    fun watermarkDefaultsToTopRightAndUsesTheBitmapSize() {
        assertEquals(Corner.TOP_RIGHT, LiveSettings().watermarkCorner)
        val wm = ScenePlanner.plan(input().copy(watermarkWidth = 160, watermarkHeight = 37)).watermark()
        assertEquals(160f, wm.width * landscape.width, 0.5f)
        assertEquals(37f, wm.height * landscape.height, 0.5f)
        assertTrue(wm.left > 0.5f && wm.bottom < 0.5f, "top-right: $wm")
    }

    @Test
    fun defaultPipCameraAndWatermarkDoNotOverlap() {
        // docs/29 §5.1 第 2 項：預設的浮水印（右上）跟預設的鏡頭小窗（右下）錯開，鏡頭位置不動
        val s = LiveSettings(layoutId = LiveLayouts.PIP)
        for (canvas in listOf(CanvasSize(1280, 720), CanvasSize(1920, 1080))) {
            val layers = ScenePlanner.plan(input(settings = s, camera = true, canvas = canvas))
            val cam = layers.only<PlannedLayer.Camera>().single().rect
            assertEquals(s.camera.rectLandscape, cam)
            assertFalse(SceneGeometry.overlaps(cam, clearance(layers.watermark(), canvas)))
        }
        // 使用者把浮水印改到右下：鏡頭往上讓，設定本身不改
        val bottom = s.copy(watermarkCorner = Corner.BOTTOM_RIGHT)
        val layers = ScenePlanner.plan(input(settings = bottom, camera = true))
        val cam = layers.only<PlannedLayer.Camera>().single().rect
        assertFalse(SceneGeometry.overlaps(cam, clearance(layers.watermark(), landscape)))
        assertTrue(cam.bottom < bottom.camera.rectLandscape.bottom)
        assertEquals(bottom.camera.rectLandscape.height, cam.height, 1e-5f)
    }

    @Test
    fun noWatermarkMeansNoAvoidance() {
        val s = LiveSettings(
            layoutId = LiveLayouts.PIP,
            watermarkEnabled = false,
            watermarkCorner = Corner.BOTTOM_RIGHT,
        )
        val cam = ScenePlanner.plan(input(settings = s, camera = true)).only<PlannedLayer.Camera>().single().rect
        assertEquals(s.camera.rectLandscape, cam)
    }

    @Test
    fun chatAndAlertStepAsideForTheWatermark() {
        val portrait = CanvasSize(720, 1280)
        val s = LiveSettings(
            layoutId = LiveLayouts.FULLCROP,
            orientation = LiveOrientation.PORTRAIT,
            chatOverlay = ChatOverlaySettings(enabled = true),
            alertsEnabled = true,
            watermarkCorner = Corner.TOP_RIGHT,
        )
        val layers = ScenePlanner.plan(
            input(settings = s, chat = true, alert = 400 to 64, canvas = portrait, orientation = LiveOrientation.PORTRAIT),
        )
        val wm = clearance(layers.watermark(), portrait)
        val alert = layers.only<PlannedLayer.Alert>().single().rect
        assertFalse(SceneGeometry.overlaps(alert, wm))
        assertEquals(wm.bottom, alert.top, 1e-5f)

        val bottom = s.copy(watermarkCorner = Corner.BOTTOM_RIGHT)
        val bottomLayers = ScenePlanner.plan(
            input(settings = bottom, chat = true, canvas = portrait, orientation = LiveOrientation.PORTRAIT),
        )
        val chatRect = bottomLayers.only<PlannedLayer.Chat>().single().rect
        assertFalse(SceneGeometry.overlaps(chatRect, clearance(bottomLayers.watermark(), portrait)))
        assertEquals(bottom.chatOverlay.rectPortrait.height, chatRect.height, 1e-5f)
    }

    @Test
    fun watermarkFollowsTheGameBandInPortraitCenter() {
        val portrait = CanvasSize(1080, 1920)
        val s = LiveSettings(layoutId = LiveLayouts.CENTER, orientation = LiveOrientation.PORTRAIT)
        val layers = ScenePlanner.plan(input(settings = s, canvas = portrait, orientation = LiveOrientation.PORTRAIT))
        val game = layers.only<PlannedLayer.Game>().single().rect
        val wm = layers.watermark()
        assertTrue(wm.top >= game.top && wm.bottom <= game.bottom, "inside the band: $wm in $game")
        // 換成 BRB 卡片：沒有遊戲帶，改用扣掉平台介面的整張畫布
        val card = ScenePlanner.plan(input(settings = s, scene = SceneKind.BRB, canvas = portrait, orientation = LiveOrientation.PORTRAIT))
        assertTrue(card.watermark().top >= SceneGeometry.PORTRAIT_PLATFORM_UI_TOP)
    }

    @Test
    fun blockedAndPrivacyReplaceGameWithCards() {
        val blocked = ScenePlanner.plan(input(blocked = true))
        assertTrue(blocked.only<PlannedLayer.Game>().isEmpty())
        assertEquals(CardKind.BLOCKED, blocked.only<PlannedLayer.Card>().single().kind)

        // 兩個都開：隱私遮罩優先
        val both = ScenePlanner.plan(input(blocked = true, privacy = true))
        assertEquals(CardKind.PRIVACY, both.only<PlannedLayer.Card>().single().kind)
        assertFalse(both.only<PlannedLayer.Card>().single().fullCanvas)
    }

    @Test
    fun privacyKeepsCameraAndOtherLayers() {
        val s = LiveSettings(layoutId = LiveLayouts.PIP, chatOverlay = ChatOverlaySettings(enabled = true))
        val layers = ScenePlanner.plan(input(settings = s, privacy = true, camera = true, chat = true))
        assertEquals(1, layers.only<PlannedLayer.Camera>().size)
        assertEquals(1, layers.only<PlannedLayer.Chat>().size)
    }

    @Test
    fun hostGoneDrawsNoGameAndNoBlockedCard() {
        val layers = ScenePlanner.plan(input(host = false, blocked = true))
        assertTrue(layers.only<PlannedLayer.Game>().isEmpty())
        assertTrue(layers.only<PlannedLayer.Card>().isEmpty())
    }

    @Test
    fun cameraOnlyWhenActiveAndLayoutHasASlot() {
        val pip = LiveSettings(layoutId = LiveLayouts.PIP)
        assertTrue(ScenePlanner.plan(input(settings = pip)).only<PlannedLayer.Camera>().isEmpty())
        assertEquals(1, ScenePlanner.plan(input(settings = pip, camera = true)).only<PlannedLayer.Camera>().size)
        // full 沒有鏡頭格子
        assertTrue(ScenePlanner.plan(input(camera = true)).only<PlannedLayer.Camera>().isEmpty())
    }

    @Test
    fun cameraBorderAndShapeFollowSettings() {
        val s = LiveSettings(layoutId = LiveLayouts.PIP, camera = CameraSettings(border = false))
        val cam = ScenePlanner.plan(input(settings = s, camera = true)).only<PlannedLayer.Camera>().single()
        assertEquals(0f, cam.borderWidth)
        val withBorder = ScenePlanner.plan(input(settings = LiveSettings(layoutId = LiveLayouts.PIP), camera = true))
            .only<PlannedLayer.Camera>().single()
        assertTrue(withBorder.borderWidth > 0f)
    }

    @Test
    fun frontCameraIsAlreadyMirroredBySurfaceTexture() {
        // 前鏡頭＋要鏡像：SurfaceTexture 已經翻過，合成器不要再翻
        assertFalse(ScenePlanner.layerMirror(settingsMirror = true, front = true))
        assertTrue(ScenePlanner.layerMirror(settingsMirror = false, front = true))
        // 後鏡頭照設定
        assertTrue(ScenePlanner.layerMirror(settingsMirror = true, front = false))
        assertFalse(ScenePlanner.layerMirror(settingsMirror = false, front = false))
    }

    @Test
    fun chatNeedsBothSettingAndFrame() {
        val enabled = LiveSettings(chatOverlay = ChatOverlaySettings(enabled = true))
        assertTrue(ScenePlanner.plan(input(settings = enabled)).only<PlannedLayer.Chat>().isEmpty())
        assertTrue(ScenePlanner.plan(input(chat = true)).only<PlannedLayer.Chat>().isEmpty())
        assertEquals(1, ScenePlanner.plan(input(settings = enabled, chat = true)).only<PlannedLayer.Chat>().size)
    }

    @Test
    fun alertNeedsSettingAndIsSkippedOnEndedCard() {
        val on = LiveSettings(alertsEnabled = true)
        assertTrue(ScenePlanner.plan(input(alert = 400 to 100)).only<PlannedLayer.Alert>().isEmpty())
        assertEquals(1, ScenePlanner.plan(input(settings = on, alert = 400 to 100)).only<PlannedLayer.Alert>().size)
        assertEquals(1, ScenePlanner.plan(input(settings = on, alert = 400 to 100, scene = SceneKind.BRB)).only<PlannedLayer.Alert>().size)
        assertTrue(ScenePlanner.plan(input(settings = on, alert = 400 to 100, scene = SceneKind.ENDED)).only<PlannedLayer.Alert>().isEmpty())
    }

    @Test
    fun customLayersSkipHiddenEmptyAndBrokenRects() {
        val good = CustomLayer("a", text = "@me", rectLandscape = NormRect(0.1f, 0.1f, 0.3f, 0.2f), rectPortrait = NormRect.FULL)
        val hidden = good.copy(id = "b", visible = false)
        val empty = good.copy(id = "c", text = "  ")
        val broken = good.copy(id = "d", rectLandscape = NormRect(0.5f, 0.5f, 0.5f, 0.9f))
        val image = good.copy(id = "e", text = null, imagePath = "/data/x.png")
        val s = LiveSettings(customLayers = listOf(good, hidden, empty, broken, image))
        val ids = ScenePlanner.plan(input(settings = s)).only<PlannedLayer.Custom>().map { it.layer.id }
        assertEquals(listOf("a", "e"), ids)
    }

    @Test
    fun customLayerUsesRectOfCurrentOrientation() {
        val layer = CustomLayer("a", text = "x", rectLandscape = NormRect(0.1f, 0.1f, 0.3f, 0.2f), rectPortrait = NormRect(0.5f, 0.5f, 0.9f, 0.6f))
        val s = LiveSettings(customLayers = listOf(layer), layoutId = LiveLayouts.CENTER)
        val portrait = ScenePlanner.plan(input(settings = s, canvas = CanvasSize(720, 1280), orientation = LiveOrientation.PORTRAIT))
        assertEquals(layer.rectPortrait, portrait.only<PlannedLayer.Custom>().single().rect)
    }

    @Test
    fun sceneCardsCoverTheCanvas() {
        for ((scene, kind) in listOf(SceneKind.STARTING to CardKind.STARTING, SceneKind.BRB to CardKind.BRB, SceneKind.ENDED to CardKind.ENDED)) {
            val layers = ScenePlanner.plan(input(scene = scene))
            val card = layers.first()
            assertIs<PlannedLayer.Card>(card)
            assertEquals(kind, card.kind)
            assertTrue(card.fullCanvas)
            assertEquals(NormRect.FULL, card.rect)
            assertTrue(layers.only<PlannedLayer.Game>().isEmpty())
        }
    }

    @Test
    fun cardsShowCameraExceptEnded() {
        assertEquals(1, ScenePlanner.plan(input(scene = SceneKind.STARTING, camera = true)).only<PlannedLayer.Camera>().size)
        assertEquals(1, ScenePlanner.plan(input(scene = SceneKind.BRB, camera = true)).only<PlannedLayer.Camera>().size)
        assertTrue(ScenePlanner.plan(input(scene = SceneKind.ENDED, camera = true)).only<PlannedLayer.Camera>().isEmpty())
    }

    @Test
    fun cardsDoNotCarryCustomLayersOrChat() {
        val s = LiveSettings(
            chatOverlay = ChatOverlaySettings(enabled = true),
            customLayers = listOf(CustomLayer("a", text = "x", rectLandscape = NormRect(0.1f, 0.1f, 0.3f, 0.2f), rectPortrait = NormRect.FULL)),
            watermarkCorner = Corner.TOP_LEFT,
        )
        val layers = ScenePlanner.plan(input(settings = s, scene = SceneKind.BRB, chat = true))
        assertTrue(layers.only<PlannedLayer.Custom>().isEmpty())
        assertTrue(layers.only<PlannedLayer.Chat>().isEmpty())
    }

    @Test
    fun layerOrderIsGameCameraCustomChatAlertWatermark() {
        val s = LiveSettings(
            layoutId = LiveLayouts.PIP,
            chatOverlay = ChatOverlaySettings(enabled = true),
            alertsEnabled = true,
            customLayers = listOf(CustomLayer("a", text = "x", rectLandscape = NormRect(0.1f, 0.1f, 0.3f, 0.2f), rectPortrait = NormRect.FULL)),
        )
        val layers = ScenePlanner.plan(input(settings = s, camera = true, chat = true, alert = 300 to 80))
        val order = layers.map { it::class.simpleName }
        assertEquals(listOf("Game", "Camera", "Custom", "Chat", "Alert", "Watermark"), order)
    }

    @Test
    fun portraitStackUsesBackdrop() {
        val s = LiveSettings(layoutId = LiveLayouts.STACK, orientation = LiveOrientation.PORTRAIT)
        val game = ScenePlanner.plan(input(settings = s, canvas = CanvasSize(1080, 1920), orientation = LiveOrientation.PORTRAIT))
            .only<PlannedLayer.Game>().single()
        assertTrue(game.backdrop)
    }
}
