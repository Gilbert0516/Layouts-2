package com.dylan.remotepad.core.live.video

import com.dylan.remotepad.core.live.api.CanvasSize
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TexMatricesAndLoadTest {

    private val m = FloatArray(16)
    private val point = FloatArray(2)

    private fun assertMaps(u: Float, v: Float, expectedU: Float, expectedV: Float) {
        TexMatrices.apply(m, u, v, point)
        assertTrue(
            kotlin.math.abs(point[0] - expectedU) < 1e-5f && kotlin.math.abs(point[1] - expectedV) < 1e-5f,
            "($u, $v) -> (${point[0]}, ${point[1]}), expected ($expectedU, $expectedV)",
        )
    }

    @Test
    fun flipVerticalInvertsV() {
        TexMatrices.setFlipVertical(m)
        assertMaps(0f, 0f, 0f, 1f)
        assertMaps(1f, 1f, 1f, 0f)
        assertMaps(0.3f, 0.25f, 0.3f, 0.75f)
    }

    @Test
    fun rotationZeroIsIdentity() {
        TexMatrices.setRotateMirror(0, false, m)
        assertMaps(0.2f, 0.7f, 0.2f, 0.7f)
    }

    @Test
    fun rotation90TakesTopRightFromTopLeft() {
        // 畫面要順時針轉 90 度才正：正過來之後的右上角，在原圖裡是左上角
        TexMatrices.setRotateMirror(90, false, m)
        assertMaps(1f, 1f, 0f, 1f)
        assertMaps(0f, 0f, 1f, 0f)
        assertMaps(0.5f, 0.5f, 0.5f, 0.5f)
    }

    @Test
    fun rotation180And270() {
        TexMatrices.setRotateMirror(180, false, m)
        assertMaps(0f, 0f, 1f, 1f)
        TexMatrices.setRotateMirror(270, false, m)
        assertMaps(1f, 1f, 1f, 0f)
        TexMatrices.setRotateMirror(-90, false, m)
        assertMaps(1f, 1f, 1f, 0f)
    }

    @Test
    fun mirrorFlipsInDisplaySpaceBeforeRotation() {
        TexMatrices.setRotateMirror(0, true, m)
        assertMaps(0f, 0.3f, 1f, 0.3f)
        // 轉 90 度＋鏡像：顯示的左上 (0,1) 先鏡像成右上 (1,1)，再回原圖的左上 (0,1)
        TexMatrices.setRotateMirror(90, true, m)
        assertMaps(0f, 1f, 0f, 1f)
    }

    @Test
    fun multiplyAppliesRightOperandFirst() {
        val flip = FloatArray(16).also { TexMatrices.setFlipVertical(it) }
        val rotate = FloatArray(16).also { TexMatrices.setRotateMirror(90, false, it) }
        TexMatrices.multiply(m, flip, rotate)
        // (1,1) 轉 90 → (0,1)，再上下翻 → (0,0)
        assertMaps(1f, 1f, 0f, 0f)
    }

    @Test
    fun cameraAxesSwapOnlyWhenExactlyOneQuarterTurn() {
        val identity = FloatArray(16).also { TexMatrices.setIdentity(it) }
        val flipped = FloatArray(16).also { TexMatrices.setFlipVertical(it) }
        val stRotated = FloatArray(16).also { TexMatrices.setRotateMirror(90, false, it) }
        // 平板常見：矩陣只有上下翻，角度 0 → 不對調；角度 270 → 對調
        assertFalse(TexMatrices.cameraAxesSwapped(identity, 0))
        assertFalse(TexMatrices.cameraAxesSwapped(flipped, 180))
        assertTrue(TexMatrices.cameraAxesSwapped(flipped, 270))
        // 手機橫拿：buffer 1280×720、矩陣已轉 90、傳進來 270 → 兩個都成立，不對調（畫面仍是 1280×720）
        assertFalse(TexMatrices.cameraAxesSwapped(stRotated, 270))
        assertTrue(TexMatrices.cameraAxesSwapped(stRotated, 0))
        assertTrue(TexMatrices.cameraAxesSwapped(stRotated, 180))
    }

    @Test
    fun macroblockMath() {
        assertEquals(80L * 45, EncoderLoad.macroblocksPerFrame(1280, 720))
        // 1080 不是 16 的倍數：68 列
        assertEquals(120L * 68, EncoderLoad.macroblocksPerFrame(1920, 1080))
        assertEquals(120L * 68 * 60, EncoderLoad.macroblocksPerSecond(1920, 1080, 60))
    }

    @Test
    fun combinedLoadIsExpressedOnTheLargerFrame() {
        val landscape = VideoEncodeSpec(CanvasSize(1920, 1080), fps = 30, bitrateKbps = 4500)
        val portrait = VideoEncodeSpec(CanvasSize(720, 1280), fps = 30, bitrateKbps = 3000)
        val (width, height, fps) = EncoderLoad.combinedAsLargest(portrait, landscape)
        assertEquals(1920, width)
        assertEquals(1080, height)
        val total = 120L * 68 * 30 + 45L * 80 * 30
        assertEquals(((total + 120 * 68 - 1) / (120 * 68)).toInt(), fps)

        val same = VideoEncodeSpec(CanvasSize(1280, 720), fps = 30, bitrateKbps = 3000)
        assertEquals(60, EncoderLoad.combinedAsLargest(same, same).third)
    }

    @Test
    fun softwareNames() {
        assertTrue(EncoderLoad.looksLikeSoftware("OMX.google.h264.encoder"))
        assertTrue(EncoderLoad.looksLikeSoftware("c2.android.avc.encoder"))
        assertFalse(EncoderLoad.looksLikeSoftware("c2.qti.avc.encoder"))
        assertFalse(EncoderLoad.looksLikeSoftware("OMX.Exynos.AVC.Encoder"))
    }
}
