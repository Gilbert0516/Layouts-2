package com.dylan.remotepad.core.live.engine.scene

import com.dylan.remotepad.core.live.api.CameraSettings
import com.dylan.remotepad.core.live.api.Corner
import com.dylan.remotepad.core.live.api.LiveOrientation
import com.dylan.remotepad.core.live.api.LiveSettings
import com.dylan.remotepad.core.live.api.NormRect
import com.dylan.remotepad.core.live.engine.camera.CameraRotation
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Test

class LayoutCatalogTest {

    private val catalog = DefaultLayoutCatalog()

    @Test
    fun templatesPerOrientation() {
        assertEquals(listOf("full", "pip", "side"), catalog.templates(LiveOrientation.LANDSCAPE).map { it.id })
        assertEquals(listOf("center", "stack", "fullcrop"), catalog.templates(LiveOrientation.PORTRAIT).map { it.id })
        for (o in LiveOrientation.entries) {
            assertTrue(catalog.templates(o).all { it.orientation == o })
        }
    }

    @Test
    fun needsOverlaysOnlyWhereCameraOrSidebarIsTheLayout() {
        val flags = LiveOrientation.entries.flatMap { catalog.templates(it) }.associate { it.id to it.needsOverlays }
        assertEquals(
            mapOf("full" to false, "pip" to true, "side" to true, "center" to false, "stack" to true, "fullcrop" to false),
            flags,
        )
    }

    @Test
    fun defaultSettingsLayoutExists() {
        assertTrue(catalog.templates(LiveOrientation.LANDSCAPE).any { it.id == LiveSettings().layoutId })
    }

    @Test
    fun resolveMapsAcrossOrientations() {
        val l = LiveOrientation.LANDSCAPE
        val p = LiveOrientation.PORTRAIT
        assertEquals("side", LiveLayouts.resolve("stack", l))
        assertEquals("stack", LiveLayouts.resolve("side", p))
        assertEquals("center", LiveLayouts.resolve("full", p))
        assertEquals("center", LiveLayouts.resolve("pip", p))
        assertEquals("pip", LiveLayouts.resolve("center", l))
        assertEquals("pip", LiveLayouts.resolve("fullcrop", l))
        assertEquals("full", LiveLayouts.resolve("bogus", l))
        assertEquals("center", LiveLayouts.resolve("bogus", p))
        // 同方向原樣
        for (o in LiveOrientation.entries) {
            for (t in catalog.templates(o)) assertEquals(t.id, LiveLayouts.resolve(t.id, o))
        }
    }

    @Test
    fun onlyFullLacksACameraSlot() {
        assertFalse(LiveLayouts.hasCameraSlot("full", LiveOrientation.LANDSCAPE))
        assertTrue(LiveLayouts.hasCameraSlot("pip", LiveOrientation.LANDSCAPE))
        // full 放到直式畫布會變成 center，有小窗
        assertTrue(LiveLayouts.hasCameraSlot("full", LiveOrientation.PORTRAIT))
    }

    @Test
    fun sketchLandscapeFollowsCameraAndWatermarkCorner() {
        val settings = LiveSettings(
            layoutId = "pip",
            camera = CameraSettings(enabled = true),
            watermarkCorner = Corner.BOTTOM_LEFT,
        )
        val sketch = catalog.sketch(settings, LiveOrientation.LANDSCAPE, watermarkForced = false)
        assertEquals(NormRect.FULL, sketch.game)
        assertFalse(sketch.gameBackdrop)
        assertEquals(settings.camera.rectLandscape, sketch.camera)
        val mark = sketch.watermark!!
        assertTrue(mark.left < 0.1f && mark.bottom > 0.9f, "浮水印應該在左下：$mark")
        assertEquals(null, sketch.chat)
    }

    @Test
    fun sketchHidesWhatIsOff() {
        val off = LiveSettings(layoutId = "pip", watermarkEnabled = false)
        val sketch = catalog.sketch(off, LiveOrientation.LANDSCAPE, watermarkForced = false)
        assertEquals(null, sketch.camera)
        assertEquals(null, sketch.watermark)
        // 關浮水印在收費又沒買：照樣顯示
        assertTrue(catalog.sketch(off, LiveOrientation.LANDSCAPE, watermarkForced = true).watermark != null)
        // full 沒有鏡頭的位置，開了鏡頭也不畫
        val full = LiveSettings(layoutId = "full", camera = CameraSettings(enabled = true))
        assertEquals(null, catalog.sketch(full, LiveOrientation.LANDSCAPE, watermarkForced = false).camera)
    }

    @Test
    fun sketchPortraitKeepsWatermarkOnTheGameBand() {
        // 直式的置中：遊戲只佔中間一條，浮水印跟著遊戲那一塊的角，不放在螢幕邊角
        val settings = LiveSettings(layoutId = "center", camera = CameraSettings(enabled = true), watermarkCorner = Corner.BOTTOM_RIGHT)
        val sketch = catalog.sketch(settings, LiveOrientation.PORTRAIT, watermarkForced = false)
        val game = sketch.game
        assertTrue(sketch.gameBackdrop)
        assertTrue(game.top > 0.2f && game.bottom < 0.8f, "遊戲應該是中間一條：$game")
        val mark = sketch.watermark!!
        assertTrue(mark.top >= game.top && mark.bottom <= game.bottom && mark.right <= game.right, "浮水印應該在遊戲那一塊裡：$mark / $game")
        val camera = sketch.camera!!
        assertTrue(camera.top >= game.bottom, "預設的鏡頭在遊戲下方：$camera")
    }

    @Test
    fun cameraRotationAfterSurfaceTextureTransform() {
        // 有 camera transform：SurfaceTexture 已經轉到自然方向，只差螢幕的旋轉
        assertEquals(0, CameraRotation.compositorRotation(90, hasCameraTransform = true, displayRotationDegrees = 0))
        assertEquals(270, CameraRotation.compositorRotation(0, hasCameraTransform = true, displayRotationDegrees = 90))
        assertEquals(180, CameraRotation.compositorRotation(270, hasCameraTransform = true, displayRotationDegrees = 180))
        assertEquals(90, CameraRotation.compositorRotation(180, hasCameraTransform = true, displayRotationDegrees = 270))
        // 沒有：整段用 CameraX 算好的
        assertEquals(90, CameraRotation.compositorRotation(90, hasCameraTransform = false, displayRotationDegrees = 0))
        assertEquals(270, CameraRotation.compositorRotation(-90, hasCameraTransform = false, displayRotationDegrees = 0))
    }
}
