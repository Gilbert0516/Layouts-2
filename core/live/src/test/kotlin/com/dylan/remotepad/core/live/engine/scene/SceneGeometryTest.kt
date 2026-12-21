package com.dylan.remotepad.core.live.engine.scene

import com.dylan.remotepad.core.live.api.CameraSettings
import com.dylan.remotepad.core.live.api.CanvasSize
import com.dylan.remotepad.core.live.api.ChatOverlaySettings
import com.dylan.remotepad.core.live.api.Corner
import com.dylan.remotepad.core.live.api.LiveOrientation
import com.dylan.remotepad.core.live.api.NormRect
import com.dylan.remotepad.core.live.video.GameFit
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

class SceneGeometryTest {

    private val landscapeCanvases = listOf(CanvasSize(1280, 720), CanvasSize(1920, 1080))
    private val portraitCanvases = listOf(CanvasSize(720, 1280), CanvasSize(1080, 1920))
    private val camera = CameraSettings()
    private val chat = ChatOverlaySettings()

    private fun canvasesFor(o: LiveOrientation) =
        if (o == LiveOrientation.LANDSCAPE) landscapeCanvases else portraitCanvases

    private fun assertInUnit(rect: NormRect, label: String) {
        val eps = 1e-4f
        assertTrue(rect.left >= -eps && rect.top >= -eps && rect.right <= 1f + eps && rect.bottom <= 1f + eps, "$label out of 0..1: $rect")
        assertTrue(rect.width > 0f && rect.height > 0f, "$label empty: $rect")
    }

    private fun overlaps(a: NormRect, b: NormRect): Boolean =
        a.left < b.right - 1e-5f && b.left < a.right - 1e-5f && a.top < b.bottom - 1e-5f && b.top < a.bottom - 1e-5f

    private fun pixelAspect(rect: NormRect, canvas: CanvasSize): Float =
        rect.width * canvas.width / (rect.height * canvas.height)

    private fun regions(
        id: String,
        o: LiveOrientation,
        c: CanvasSize,
        cam: CameraSettings = camera,
        ch: ChatOverlaySettings = chat,
        watermark: Corner? = null,
    ) = SceneGeometry.regions(id, o, c, cam, ch, watermark)

    @Test
    fun everyTemplateStaysInsideCanvasOnBothSizes() {
        for (o in LiveOrientation.entries) {
            for (t in LiveLayouts.templates(o)) {
                for (c in canvasesFor(o)) {
                    val r = regions(t.id, o, c, camera, chat)
                    val label = "${t.id}@${c.width}x${c.height}"
                    assertInUnit(r.gameRegion, "$label game")
                    r.camera?.let { assertInUnit(it, "$label camera") }
                    r.chat?.let { assertInUnit(it, "$label chat") }
                }
            }
        }
    }

    @Test
    fun fitTemplatesKeepGameAt16by9() {
        for (o in LiveOrientation.entries) {
            for (t in LiveLayouts.templates(o)) {
                for (c in canvasesFor(o)) {
                    val r = regions(t.id, o, c, camera, chat)
                    if (r.gameFit != GameFit.FIT) continue
                    assertEquals(16f / 9f, pixelAspect(r.gameRegion, c), 0.01f, "${t.id}@${c.width}x${c.height}")
                }
            }
        }
    }

    @Test
    fun fullHasNoCameraSlotAndFillsCanvas() {
        for (c in landscapeCanvases) {
            val r = regions(LiveLayouts.FULL, LiveOrientation.LANDSCAPE, c, camera, chat)
            assertNull(r.camera)
            assertEquals(NormRect.FULL, r.gameRegion)
            assertFalse(r.gameBackdrop)
        }
    }

    @Test
    fun pipUsesUserRectangle() {
        val custom = camera.copy(rectLandscape = NormRect(0.02f, 0.03f, 0.30f, 0.40f))
        val r = regions(LiveLayouts.PIP, LiveOrientation.LANDSCAPE, CanvasSize(1280, 720), custom, chat)
        assertEquals(custom.rectLandscape, r.camera)
        assertEquals(NormRect.FULL, r.gameRegion)
    }

    @Test
    fun sideColumnDoesNotOverlapGameAndSplitsCameraAboveChat() {
        for (c in landscapeCanvases) {
            val r = regions(LiveLayouts.SIDE, LiveOrientation.LANDSCAPE, c, camera, chat)
            val cam = assertNotNull(r.camera)
            val chatRect = assertNotNull(r.chat)
            assertFalse(overlaps(r.gameRegion, cam))
            assertFalse(overlaps(r.gameRegion, chatRect))
            assertFalse(overlaps(cam, chatRect))
            assertTrue(cam.bottom <= chatRect.top)
            // 遊戲約佔 78% 寬
            assertEquals(SceneGeometry.SIDE_GAME_WIDTH, r.gameRegion.width, 0.001f)
            // 鏡頭格子 4:3
            assertEquals(4f / 3f, pixelAspect(cam, c), 0.02f)
        }
    }

    @Test
    fun stackPutsGameOnTopThenCameraThenChat() {
        for (c in portraitCanvases) {
            val r = regions(LiveLayouts.STACK, LiveOrientation.PORTRAIT, c, camera, chat)
            val cam = assertNotNull(r.camera)
            val chatRect = assertNotNull(r.chat)
            assertTrue(r.gameBackdrop)
            assertEquals(1f, r.gameRegion.width, 0.0001f)
            assertTrue(r.gameRegion.bottom <= cam.top)
            assertTrue(cam.bottom <= chatRect.top)
            assertFalse(overlaps(r.gameRegion, cam))
            assertFalse(overlaps(cam, chatRect))
        }
    }

    @Test
    fun centerWithDefaultsKeepsCameraAndChatOffTheGameBand() {
        for (c in portraitCanvases) {
            val r = regions(LiveLayouts.CENTER, LiveOrientation.PORTRAIT, c, camera, chat)
            val cam = assertNotNull(r.camera)
            val chatRect = assertNotNull(r.chat)
            assertTrue(r.gameBackdrop)
            // 遊戲帶垂直置中
            assertEquals(0.5f, (r.gameRegion.top + r.gameRegion.bottom) / 2f, 0.001f)
            assertFalse(overlaps(r.gameRegion, cam))
            assertFalse(overlaps(r.gameRegion, chatRect))
            assertFalse(overlaps(cam, chatRect))
            assertTrue(cam.top >= r.gameRegion.bottom, "camera sits below the band")
        }
    }

    @Test
    fun centerHonoursADraggedCameraRectangle() {
        val dragged = camera.copy(rectPortrait = NormRect(0.6f, 0.1f, 0.95f, 0.3f))
        val r = regions(LiveLayouts.CENTER, LiveOrientation.PORTRAIT, CanvasSize(720, 1280), dragged, chat)
        assertEquals(dragged.rectPortrait, r.camera)
    }

    @Test
    fun fullcropFillsCanvasAndDefaultCameraClearsDefaultChat() {
        for (c in portraitCanvases) {
            val r = regions(LiveLayouts.FULLCROP, LiveOrientation.PORTRAIT, c, camera, chat)
            assertEquals(NormRect.FULL, r.gameRegion)
            assertEquals(GameFit.FILL, r.gameFit)
            val cam = assertNotNull(r.camera)
            val chatRect = assertNotNull(r.chat)
            assertFalse(overlaps(cam, chatRect))
        }
    }

    @Test
    fun otherOrientationLayoutIdStillGetsAUsableLayout() {
        // 雙格式：主畫布橫式選 side，第二張直式畫布要落到 stack
        val r = regions(LiveLayouts.SIDE, LiveOrientation.PORTRAIT, CanvasSize(720, 1280), camera, chat)
        assertTrue(r.gameBackdrop)
        assertNotNull(r.camera)
        assertEquals(16f / 9f, pixelAspect(r.gameRegion, CanvasSize(720, 1280)), 0.01f)
    }

    // ---- 浮水印（方案 B）----

    private val allCanvases = landscapeCanvases + portraitCanvases

    private fun orientationOf(c: CanvasSize) = if (c.width >= c.height) LiveOrientation.LANDSCAPE else LiveOrientation.PORTRAIT

    /** u：畫布短邊的 1%（像素）。 */
    private fun u(c: CanvasSize) = minOf(c.width, c.height) * 0.01f

    /** 用估計寬度與底牌高度算出某個定位框裡的浮水印。 */
    private fun watermark(corner: Corner, c: CanvasSize, frame: NormRect = NormRect.FULL): NormRect =
        SceneGeometry.watermarkRect(corner, frame, c, SceneGeometry.estimatedWatermarkWidthPx(c), SceneGeometry.watermarkHeightPx(c))

    @Test
    fun watermarkMetricsFollowTheSpecInUnits() {
        for (c in allCanvases) {
            val short = minOf(c.width, c.height)
            val unit = u(c)
            val textAdvance = 4.79f * 3f * unit
            val m = SceneGeometry.watermarkMetrics(short, textAdvance)
            val label = "${c.width}x${c.height}"
            // 底牌高 5.2u，圖示 3.6u 上下置中（各留約 0.8u）
            assertEquals(5.2f * unit, m.height.toFloat(), 0.5f, label)
            assertEquals(3.6f * unit, m.iconSize, 1e-3f, label)
            assertEquals(0.8f * unit, m.iconTop, 0.5f, label)
            // 左內距 0.9u、圖示到字 0.85u、右內距 1.5u
            assertEquals(0.9f * unit, m.iconLeft, 1e-3f, label)
            assertEquals((0.9f + 3.6f + 0.85f) * unit, m.textLeft, 1e-3f, label)
            assertEquals(m.textLeft + textAdvance + 1.5f * unit, m.width.toFloat(), 1f, label)
            assertEquals(3.0f * unit, m.textSize, 1e-3f, label)
            assertEquals(1.1f * unit, m.cut, 1e-3f, label)
        }
        // 720p 與 1080p 的實際像素
        assertEquals(37, SceneGeometry.watermarkHeightPx(CanvasSize(1280, 720)))
        assertEquals(56, SceneGeometry.watermarkHeightPx(CanvasSize(1920, 1080)))
        assertEquals(37, SceneGeometry.watermarkHeightPx(CanvasSize(720, 1280)))
        assertEquals(56, SceneGeometry.watermarkHeightPx(CanvasSize(1080, 1920)))
        assertEquals(153, SceneGeometry.estimatedWatermarkWidthPx(CanvasSize(1280, 720)))
        assertEquals(230, SceneGeometry.estimatedWatermarkWidthPx(CanvasSize(1920, 1080)))
    }

    @Test
    fun watermarkSitsInEachCornerOfTheCanvasWithMargin() {
        for (c in allCanvases) {
            val bw = SceneGeometry.estimatedWatermarkWidthPx(c)
            val bh = SceneGeometry.watermarkHeightPx(c)
            val margin = 3.2f * u(c)
            val label = "${c.width}x${c.height}"
            val tl = watermark(Corner.TOP_LEFT, c)
            val tr = watermark(Corner.TOP_RIGHT, c)
            val bl = watermark(Corner.BOTTOM_LEFT, c)
            val br = watermark(Corner.BOTTOM_RIGHT, c)
            for (r in listOf(tl, tr, bl, br)) {
                assertInUnit(r, "$label watermark")
                // 原像素大小貼上
                assertEquals(bw.toFloat(), r.width * c.width, 0.5f, label)
                assertEquals(bh.toFloat(), r.height * c.height, 0.5f, label)
            }
            // 底牌外緣離畫布邊 3.2u（像素上兩軸相等）
            assertEquals(margin, tl.left * c.width, 0.01f, label)
            assertEquals(margin, tl.top * c.height, 0.01f, label)
            assertEquals(margin, (1f - tr.right) * c.width, 0.01f, label)
            assertEquals(margin, tr.top * c.height, 0.01f, label)
            assertEquals(margin, bl.left * c.width, 0.01f, label)
            assertEquals(margin, (1f - bl.bottom) * c.height, 0.01f, label)
            assertEquals(margin, (1f - br.right) * c.width, 0.01f, label)
            assertEquals(margin, (1f - br.bottom) * c.height, 0.01f, label)
        }
    }

    @Test
    fun landscapeFrameIsTheWholeCanvas() {
        for (c in landscapeCanvases) {
            for (t in LiveLayouts.templates(LiveOrientation.LANDSCAPE)) {
                assertEquals(NormRect.FULL, SceneGeometry.watermarkFrame(t.id, LiveOrientation.LANDSCAPE, c, fullCanvasCard = false))
            }
            assertEquals(NormRect.FULL, SceneGeometry.watermarkFrame(LiveLayouts.PIP, LiveOrientation.LANDSCAPE, c, fullCanvasCard = true))
        }
    }

    @Test
    fun portraitBandLayoutsAnchorToTheGameBand() {
        for (c in portraitCanvases) {
            for (id in listOf(LiveLayouts.CENTER, LiveLayouts.STACK)) {
                val frame = SceneGeometry.watermarkFrame(id, LiveOrientation.PORTRAIT, c, fullCanvasCard = false)
                val game = regions(id, LiveOrientation.PORTRAIT, c).gameRegion
                assertEquals(game, frame, "$id@${c.width}x${c.height}")
                val margin = 3.2f * u(c)
                // 右上角貼著遊戲那一塊的右上，不是畫布的右上
                val tr = watermark(Corner.TOP_RIGHT, c, frame)
                assertEquals(game.top * c.height + margin, tr.top * c.height, 0.01f)
                assertEquals(margin, (1f - tr.right) * c.width, 0.01f)
                val br = watermark(Corner.BOTTOM_LEFT, c, frame)
                assertEquals(game.bottom * c.height - margin, br.bottom * c.height, 0.01f)
                // 整塊落在遊戲畫面裡
                assertTrue(tr.top >= game.top && tr.bottom <= game.bottom)
                assertTrue(br.top >= game.top && br.bottom <= game.bottom)
            }
        }
    }

    @Test
    fun portraitFullcropAndCardsLeaveRoomForPlatformUi() {
        for (c in portraitCanvases) {
            val crop = SceneGeometry.watermarkFrame(LiveLayouts.FULLCROP, LiveOrientation.PORTRAIT, c, fullCanvasCard = false)
            assertEquals(NormRect(0f, 0.10f, 1f, 0.78f), crop)
            // 整張場景卡沒有遊戲那一塊可以跟，不管選了哪個版面都用同一個框
            for (t in LiveLayouts.templates(LiveOrientation.PORTRAIT)) {
                assertEquals(crop, SceneGeometry.watermarkFrame(t.id, LiveOrientation.PORTRAIT, c, fullCanvasCard = true))
            }
            val margin = 3.2f * u(c)
            val tr = watermark(Corner.TOP_RIGHT, c, crop)
            assertEquals(0.10f * c.height + margin, tr.top * c.height, 0.01f)
            assertEquals(margin, (1f - tr.right) * c.width, 0.01f)
            val bl = watermark(Corner.BOTTOM_LEFT, c, crop)
            assertEquals(0.78f * c.height - margin, bl.bottom * c.height, 0.01f)
            assertEquals(margin, bl.left * c.width, 0.01f)
        }
    }

    @Test
    fun avoidPushesOverlappingRectJustClearAndKeepsSize() {
        for (c in landscapeCanvases) {
            val wm = watermark(Corner.TOP_RIGHT, c)
            val clearance = SceneGeometry.watermarkClearance(wm, c)
            // 使用者把鏡頭拖到右上角：往下推到剛好碰不到
            val cam = NormRect(0.74f, 0.03f, 0.98f, 0.33f)
            val pushed = SceneGeometry.avoidWatermark(cam, wm, Corner.TOP_RIGHT, c)
            assertEquals(clearance.bottom, pushed.top, 1e-5f)
            assertEquals(cam.width, pushed.width, 1e-6f)
            assertEquals(cam.height, pushed.height, 1e-5f)
            assertEquals(cam.left, pushed.left)
            assertFalse(overlaps(pushed, clearance))
            assertInUnit(pushed, "pushed")
            // 外擴 1u：底牌與小窗之間至少隔 1u
            assertEquals(u(c), (pushed.top - wm.bottom) * c.height, 0.01f)
        }
    }

    @Test
    fun avoidLeavesNonOverlappingRectAlone() {
        val c = CanvasSize(1280, 720)
        val wm = watermark(Corner.TOP_RIGHT, c)
        val defaultCam = CameraSettings().rectLandscape
        assertEquals(defaultCam, SceneGeometry.avoidWatermark(defaultCam, wm, Corner.TOP_RIGHT, c))
        val defaultChat = ChatOverlaySettings().rectLandscape
        assertEquals(defaultChat, SceneGeometry.avoidWatermark(defaultChat, wm, Corner.TOP_RIGHT, c))
    }

    @Test
    fun avoidWithBottomWatermarkPushesDefaultPipCameraUp() {
        // docs/29 §5.1 第 2 項：浮水印選右下、鏡頭小窗預設也在右下
        for (c in landscapeCanvases) {
            val wm = watermark(Corner.BOTTOM_RIGHT, c)
            val clearance = SceneGeometry.watermarkClearance(wm, c)
            val cam = CameraSettings().rectLandscape
            assertTrue(overlaps(cam, clearance), "precondition: default camera overlaps a bottom-right watermark")
            val pushed = SceneGeometry.avoidWatermark(cam, wm, Corner.BOTTOM_RIGHT, c)
            assertEquals(clearance.top, pushed.bottom, 1e-5f)
            assertFalse(overlaps(pushed, clearance))
            assertInUnit(pushed, "pushed up")
        }
    }

    @Test
    fun avoidStaysInsideCanvasWhenNoDirectionFits() {
        for (c in allCanvases) {
            for (corner in Corner.entries) {
                val wm = watermark(corner, c)
                // 幾乎整張畫布高的小窗：上下都推不開，只能夾在畫布內
                val tall = NormRect(0.02f, 0.005f, 0.98f, 0.995f)
                val r = SceneGeometry.avoidWatermark(tall, wm, corner, c)
                assertInUnit(r, "tall@${c.width}x${c.height} $corner")
                assertEquals(tall.height, r.height, 1e-5f)
                // 一般大小、壓在浮水印上的小窗：推開後不重疊、仍在畫布內
                val box = NormRect(wm.left - 0.05f, wm.top - 0.02f, (wm.left + 0.2f).coerceAtMost(1f), wm.top + 0.15f)
                    .let { NormRect(it.left.coerceAtLeast(0f), it.top.coerceAtLeast(0f), it.right, it.bottom.coerceAtMost(1f)) }
                val moved = SceneGeometry.avoidWatermark(box, wm, corner, c)
                assertInUnit(moved, "box@${c.width}x${c.height} $corner")
                assertFalse(overlaps(moved, SceneGeometry.watermarkClearance(wm, c)), "box@${c.width}x${c.height} $corner")
            }
        }
    }

    @Test
    fun fullcropDefaultChatClearsABottomWatermark() {
        for (c in portraitCanvases) {
            val frame = SceneGeometry.watermarkFrame(LiveLayouts.FULLCROP, LiveOrientation.PORTRAIT, c, fullCanvasCard = false)
            for (corner in listOf(Corner.BOTTOM_LEFT, Corner.BOTTOM_RIGHT)) {
                val wm = watermark(corner, c, frame)
                val chatRect = assertNotNull(regions(LiveLayouts.FULLCROP, LiveOrientation.PORTRAIT, c).chat)
                val moved = SceneGeometry.avoidWatermark(chatRect, wm, corner, c)
                assertFalse(overlaps(moved, SceneGeometry.watermarkClearance(wm, c)), "$corner@${c.width}x${c.height}")
                assertInUnit(moved, "chat")
                assertEquals(chatRect.height, moved.height, 1e-5f)
            }
        }
    }

    @Test
    fun alertMovesBelowAnOverlappingWatermark() {
        // 直式裁滿＋右上：浮水印在 10% 線下 3.2u，alert 上緣在 12%，兩者重疊
        for (c in portraitCanvases) {
            val frame = SceneGeometry.watermarkFrame(LiveLayouts.FULLCROP, LiveOrientation.PORTRAIT, c, fullCanvasCard = false)
            val wm = watermark(Corner.TOP_RIGHT, c, frame)
            val alert = SceneGeometry.alertRect(c, (c.width * 0.55f).toInt(), (c.height * 0.05f).toInt())
            val clearance = SceneGeometry.watermarkClearance(wm, c)
            assertTrue(overlaps(alert, clearance), "precondition")
            val moved = SceneGeometry.alertBelowWatermark(alert, wm, c)
            assertEquals(clearance.bottom, moved.top, 1e-5f)
            assertEquals(alert.left, moved.left)
            assertEquals(alert.height, moved.height, 1e-5f)
            assertFalse(overlaps(moved, clearance))
            assertInUnit(moved, "alert")
        }
        // 不重疊：橫式右上，alert 在中間
        val c = CanvasSize(1280, 720)
        val alert = SceneGeometry.alertRect(c, 400, 100)
        assertEquals(alert, SceneGeometry.alertBelowWatermark(alert, watermark(Corner.TOP_RIGHT, c), c))
        // 往下移也不出畫布
        val huge = NormRect(0.2f, 0.12f, 0.8f, 0.99f)
        val wm = watermark(Corner.TOP_RIGHT, c, NormRect(0f, 0.1f, 1f, 1f))
        assertInUnit(SceneGeometry.alertBelowWatermark(huge, wm, c), "huge alert")
    }

    @Test
    fun sideColumnMakesRoomForARightWatermark() {
        for (c in landscapeCanvases) {
            val plain = regions(LiveLayouts.SIDE, LiveOrientation.LANDSCAPE, c)
            // 浮水印在左邊或不畫：欄位不變
            assertEquals(plain, regions(LiveLayouts.SIDE, LiveOrientation.LANDSCAPE, c, watermark = Corner.TOP_LEFT))
            assertEquals(plain, regions(LiveLayouts.SIDE, LiveOrientation.LANDSCAPE, c, watermark = Corner.BOTTOM_LEFT))

            val top = regions(LiveLayouts.SIDE, LiveOrientation.LANDSCAPE, c, watermark = Corner.TOP_RIGHT)
            val topWm = SceneGeometry.watermarkClearance(watermark(Corner.TOP_RIGHT, c), c)
            val topCam = assertNotNull(top.camera)
            val topChat = assertNotNull(top.chat)
            assertFalse(overlaps(topCam, topWm))
            assertFalse(overlaps(topChat, topWm))
            assertFalse(overlaps(topCam, topChat))
            assertEquals(4f / 3f, pixelAspect(topCam, c), 0.02f)

            val bottom = regions(LiveLayouts.SIDE, LiveOrientation.LANDSCAPE, c, watermark = Corner.BOTTOM_RIGHT)
            val bottomWm = SceneGeometry.watermarkClearance(watermark(Corner.BOTTOM_RIGHT, c), c)
            val bottomCam = assertNotNull(bottom.camera)
            val bottomChat = assertNotNull(bottom.chat)
            assertFalse(overlaps(bottomCam, bottomWm))
            assertFalse(overlaps(bottomChat, bottomWm))
            assertFalse(overlaps(bottomCam, bottomChat))
            assertEquals(plain.camera, bottomCam)
        }
    }

    @Test
    fun cardCameraAvoidsTheWatermarkCorner() {
        val c = CanvasSize(1280, 720)
        val whenWatermarkBottomRight = SceneGeometry.cardCamera(c, LiveOrientation.LANDSCAPE, Corner.BOTTOM_RIGHT)
        assertTrue(whenWatermarkBottomRight.right < 0.5f, "moves to the left")
        val whenWatermarkTopLeft = SceneGeometry.cardCamera(c, LiveOrientation.LANDSCAPE, Corner.TOP_LEFT)
        assertTrue(whenWatermarkTopLeft.left > 0.5f, "stays bottom-right")
        // 新尺寸下四個角都碰不到浮水印（含 1u 間隔），不需要規劃層再推
        for (cv in allCanvases) {
            val o = orientationOf(cv)
            val frame = SceneGeometry.watermarkFrame(LiveLayouts.PIP, o, cv, fullCanvasCard = true)
            for (corner in Corner.entries) {
                val cam = SceneGeometry.cardCamera(cv, o, corner)
                assertInUnit(cam, "card camera")
                val clearance = SceneGeometry.watermarkClearance(watermark(corner, cv, frame), cv)
                assertFalse(overlaps(cam, clearance), "$corner@${cv.width}x${cv.height}")
            }
        }
    }

    @Test
    fun alertIsCenteredHighAndShrinksWhenTooBig() {
        val c = CanvasSize(1280, 720)
        val small = SceneGeometry.alertRect(c, 400, 100)
        assertEquals(0.5f, (small.left + small.right) / 2f, 1e-4f)
        assertEquals(0.12f, small.top, 1e-4f)
        assertEquals(400f, small.width * c.width, 0.5f)
        val huge = SceneGeometry.alertRect(c, 4000, 1000)
        assertTrue(huge.width <= 0.6f + 1e-4f && huge.height <= 0.3f + 1e-4f)
        // 等比
        assertEquals(4f, huge.width * c.width / (huge.height * c.height), 0.01f)
    }

    @Test
    fun sanitizeClampsAndFallsBack() {
        val fallback = NormRect(0.1f, 0.1f, 0.2f, 0.2f)
        assertEquals(NormRect(0f, 0.5f, 1f, 1f), SceneGeometry.sanitize(NormRect(-0.5f, 0.5f, 1.4f, 2f), fallback))
        assertEquals(fallback, SceneGeometry.sanitize(NormRect(0.5f, 0.5f, 0.4f, 0.9f), fallback))
        assertEquals(fallback, SceneGeometry.sanitize(NormRect(0.5f, 0.5f, 0.505f, 0.9f), fallback))
        assertEquals(fallback, SceneGeometry.sanitize(NormRect(Float.NaN, 0f, 1f, 1f), fallback))
    }

    @Test
    fun fitInsideKeepsImageAspectAndCenters() {
        val c = CanvasSize(1280, 720)
        val box = NormRect(0.1f, 0.1f, 0.5f, 0.5f) // 512×288 px
        val square = SceneGeometry.fitInside(box, 100, 100, c)
        assertEquals(1f, pixelAspect(square, c), 0.01f)
        assertEquals((box.left + box.right) / 2f, (square.left + square.right) / 2f, 1e-4f)
        assertEquals(box.top, square.top, 1e-4f)
    }

    @Test
    fun sizeBucketStepsAreCoarse() {
        assertEquals(16, SceneGeometry.sizeBucket(1))
        val b = SceneGeometry.sizeBucket(300)
        assertTrue(b >= 300 && b < 300 * 1.25f + 1)
        // 小幅拖曳落在同一級
        assertEquals(SceneGeometry.sizeBucket(301), SceneGeometry.sizeBucket(305))
        assertTrue(abs(SceneGeometry.sizeBucket(1000) - 1000) < 260)
    }
}
