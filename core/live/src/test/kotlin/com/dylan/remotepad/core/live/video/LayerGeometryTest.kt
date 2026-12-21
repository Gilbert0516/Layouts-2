package com.dylan.remotepad.core.live.video

import com.dylan.remotepad.core.live.api.NormRect
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LayerGeometryTest {

    private val eps = 1e-4f
    private val out = Placement()

    private fun assertClose(expected: Float, actual: Float, label: String) {
        assertTrue(kotlin.math.abs(expected - actual) < eps, "$label: expected $expected but was $actual")
    }

    private fun assertDest(left: Float, top: Float, right: Float, bottom: Float) {
        assertClose(left, out.left, "left")
        assertClose(top, out.top, "top")
        assertClose(right, out.right, "right")
        assertClose(bottom, out.bottom, "bottom")
    }

    private fun assertUv(u0: Float, v0: Float, u1: Float, v1: Float) {
        assertClose(u0, out.u0, "u0")
        assertClose(v0, out.v0, "v0")
        assertClose(u1, out.u1, "u1")
        assertClose(v1, out.v1, "v1")
    }

    @Test
    fun fitSameAspectFillsRect() {
        LayerGeometry.place(NormRect.FULL, GameFit.FIT, 1920, 1080, 1280, 720, out)
        assertDest(0f, 0f, 1f, 1f)
        assertUv(0f, 0f, 1f, 1f)
    }

    @Test
    fun fitLandscapeGameIntoPortraitCanvasLetterboxesTopAndBottom() {
        // 16:9 遊戲放進 9:16 畫布：寬 1080、高 607.5，上下各留 656.25px
        LayerGeometry.place(NormRect.FULL, GameFit.FIT, 1920, 1080, 1080, 1920, out)
        val drawHeight = 1080f * 9f / 16f / 1920f
        assertDest(0f, (1f - drawHeight) / 2f, 1f, (1f + drawHeight) / 2f)
        assertUv(0f, 0f, 1f, 1f)
    }

    @Test
    fun fitUsesPixelAspectNotNormalizedAspect() {
        // 正規化座標上是正方形的區域，在 16:9 畫布上其實是 16:9 的長方形：16:9 的遊戲剛好放滿
        val rect = NormRect(0.25f, 0.25f, 0.75f, 0.75f)
        LayerGeometry.place(rect, GameFit.FIT, 1920, 1080, 1920, 1080, out)
        assertDest(0.25f, 0.25f, 0.75f, 0.75f)
    }

    @Test
    fun fitTallContentPillarboxes() {
        // 4:3 內容放進 16:9 區域：左右留邊
        LayerGeometry.place(NormRect.FULL, GameFit.FIT, 1440, 1080, 1920, 1080, out)
        val inset = (1920f - 1440f) / 2f / 1920f
        assertDest(inset, 0f, 1f - inset, 1f)
    }

    @Test
    fun fillCropsWiderContentHorizontally() {
        // 16:9 遊戲蓋滿 9:16 畫布：只取中間 (9/16)/(16/9) 的寬度
        LayerGeometry.place(NormRect.FULL, GameFit.FILL, 1920, 1080, 1080, 1920, out)
        val visible = (9f / 16f) / (16f / 9f)
        assertDest(0f, 0f, 1f, 1f)
        assertUv((1f - visible) / 2f, 0f, (1f + visible) / 2f, 1f)
    }

    @Test
    fun fillCropsTallerContentVertically() {
        // 直式鏡頭 720×1280 蓋滿 16:9 畫布上的 240×135 小窗
        val rect = NormRect(0f, 0f, 240f / 1920f, 135f / 1080f)
        LayerGeometry.place(rect, GameFit.FILL, 720, 1280, 1920, 1080, out)
        val visible = (720f / 1280f) / (240f / 135f)
        assertDest(rect.left, rect.top, rect.right, rect.bottom)
        assertUv(0f, (1f - visible) / 2f, 1f, (1f + visible) / 2f)
    }

    @Test
    fun invalidSizesFallBackToStretch() {
        val rect = NormRect(0.1f, 0.2f, 0.3f, 0.4f)
        LayerGeometry.place(rect, GameFit.FIT, 0, 0, 1920, 1080, out)
        assertDest(0.1f, 0.2f, 0.3f, 0.4f)
        assertUv(0f, 0f, 1f, 1f)
    }

    @Test
    fun placeCanReadFromItsOwnOutput() {
        out.set(0f, 0f, 0.5f, 1f)
        LayerGeometry.place(out.left, out.top, out.right, out.bottom, GameFit.FIT, 1920, 1080, 1920, 1080, out)
        // 960×1080 的區域放 16:9：寬 960、高 540，置中
        assertDest(0f, 0.25f, 0.5f, 0.75f)
    }

    @Test
    fun centeredSquareUsesShortSideInPixels() {
        // 16:9 畫布上 0.2×0.2 的區域是 384×216px，正方形邊長 216px
        val rect = NormRect(0.7f, 0.7f, 0.9f, 0.9f)
        LayerGeometry.centeredSquare(rect, 1920, 1080, out)
        val insetX = (384f - 216f) / 2f / 1920f
        assertDest(0.7f + insetX, 0.7f, 0.9f - insetX, 0.9f)
        assertClose(out.width * 1920f, out.height * 1080f, "square")
    }

    @Test
    fun ndcFlipsYAxis() {
        out.set(0.25f, 0.1f, 0.75f, 0.4f)
        assertClose(-0.5f, out.ndcLeft, "ndcLeft")
        assertClose(0.5f, out.ndcRight, "ndcRight")
        assertClose(0.8f, out.ndcTop, "ndcTop")
        assertClose(0.2f, out.ndcBottom, "ndcBottom")
    }

    @Test
    fun letterboxCentersCanvasInDisplay() {
        val box = IntArray(4)
        // 9:16 畫布放進 2400×1080 的橫向螢幕：高 1080、寬 608
        LayerGeometry.letterbox(1080, 1920, 2400, 1080, box)
        assertContentEquals(intArrayOf((2400 - 608) / 2, 0, 608, 1080), box)
        // 16:9 畫布放進 1080×2400 的直向螢幕
        LayerGeometry.letterbox(1920, 1080, 1080, 2400, box)
        assertContentEquals(intArrayOf(0, (2400 - 608) / 2, 1080, 608), box)
    }

    @Test
    fun letterboxExactAspectHasNoBars() {
        val box = IntArray(4)
        LayerGeometry.letterbox(1280, 720, 1920, 1080, box)
        assertContentEquals(intArrayOf(0, 0, 1920, 1080), box)
    }

    @Test
    fun letterboxInvalidContentFillsBox() {
        val box = IntArray(4)
        LayerGeometry.letterbox(0, 0, 800, 600, box)
        assertEquals(800, box[2])
        assertEquals(600, box[3])
    }
}
