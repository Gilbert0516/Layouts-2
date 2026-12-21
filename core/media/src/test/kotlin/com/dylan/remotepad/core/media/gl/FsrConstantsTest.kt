package com.dylan.remotepad.core.media.gl

import kotlin.math.exp
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * FSR 1.0 常數產生器的 JVM 單測。
 *
 * 這裡鎖的是「Kotlin 轉寫是否忠於 AMD 原式」與「0 尺寸不會把 NaN/Inf 灌進 GPU」兩件事。
 * shader 端能不能編、畫面對不對要在真機上驗，單測只能守住算式。
 */
class FsrConstantsTest {

    /** AMD 原式的所有除法都是 1.0/x，這裡用同樣的算式產生期望值，避免手算誤差。 */
    private fun expectedEasuCon(inputW: Int, inputH: Int, outputW: Int, outputH: Int): FloatArray {
        val rcpInW = 1.0f / inputW
        val rcpInH = 1.0f / inputH
        val rcpOutW = 1.0f / outputW
        val rcpOutH = 1.0f / outputH
        return floatArrayOf(
            inputW * rcpOutW,
            inputH * rcpOutH,
            0.5f * inputW * rcpOutW - 0.5f,
            0.5f * inputH * rcpOutH - 0.5f,
            rcpInW,
            rcpInH,
            1.0f * rcpInW,
            -1.0f * rcpInH,
            -1.0f * rcpInW,
            2.0f * rcpInH,
            1.0f * rcpInW,
            2.0f * rcpInH,
            0.0f * rcpInW,
            4.0f * rcpInH,
            0.0f,
            0.0f,
        )
    }

    private fun assertAllFinite(values: FloatArray, label: String) {
        values.forEachIndexed { index, value ->
            assertTrue(value.isFinite(), "$label[$index] 不是有限浮點數：$value")
        }
    }

    @Test
    fun `easuCon 1280x720 to 2560x1440 returns 16 finite floats matching AMD formula`() {
        val con = FsrConstants.easuCon(1280, 720, 2560, 1440)

        assertEquals(16, con.size)
        assertAllFinite(con, "easuCon(1280,720,2560,1440)")

        // 直接從算式可推導的欄位。
        assertEquals(0.5f, con[0], 1e-6f)   // con0.x = 1280/2560
        assertEquals(0.5f, con[1], 1e-6f)   // con0.y = 720/1440
        assertEquals(-0.25f, con[2], 1e-6f) // con0.z = 0.5*1280/2560 - 0.5
        assertEquals(-0.25f, con[3], 1e-6f) // con0.w = 0.5*720/1440 - 0.5
        assertEquals(1.0f / 1280.0f, con[4], 0.0f) // con1.x = 1/輸入寬度（輸入 texel 大小）
        assertEquals(1.0f / 720.0f, con[5], 0.0f)  // con1.y = 1/輸入高度
        assertEquals(1.0f / 1280.0f, con[6], 0.0f) // con1.z
        assertEquals(-1.0f / 720.0f, con[7], 0.0f) // con1.w
        assertEquals(0.0f, con[14], 0.0f) // con3.z
        assertEquals(0.0f, con[15], 0.0f) // con3.w

        // 整串與獨立算出的期望值逐位元相同。
        assertContentEquals(expectedEasuCon(1280, 720, 2560, 1440), con)
    }

    @Test
    fun `easuCon 不做 letterbox 時 viewport 等於 input size`() {
        // AMD 原文 con0.x/y 是 viewport/output，con1.x/y 是 1/inputSize。
        // 呼叫端不做 letterbox，所以兩者用同一組值；這裡鎖住 con0.z 用的是 viewport 而非 input。
        val con = FsrConstants.easuCon(1920, 1080, 3840, 2160)
        assertEquals(0.5f, con[0], 1e-6f)
        assertEquals(-0.25f, con[2], 1e-6f)
        assertEquals(0.5f * 1920.0f / 3840.0f - 0.5f, con[2], 0.0f)
        assertEquals(0.5f * 1080.0f / 2160.0f - 0.5f, con[3], 0.0f)
        // con0 用 viewport/output、con1 用 1/inputSize，兩者必須是不同來源。
        assertEquals(1.0f / 1920.0f, con[4], 0.0f)
        assertEquals(1.0f / 1080.0f, con[5], 0.0f)
    }

    @Test
    fun `easuCon 在 0 或負尺寸時不拋例外且不產生 NaN 或 Inf`() {
        val cases = listOf(
            intArrayOf(0, 0, 0, 0),
            intArrayOf(0, 720, 0, 1440),
            intArrayOf(1280, 0, 2560, 0),
            intArrayOf(-1280, -720, -2560, -1440),
            intArrayOf(0, 0, 2560, 1440),
            intArrayOf(1280, 720, 0, 0),
            intArrayOf(Int.MIN_VALUE, Int.MIN_VALUE, Int.MIN_VALUE, Int.MIN_VALUE),
        )
        for (case in cases) {
            val con = FsrConstants.easuCon(case[0], case[1], case[2], case[3])
            val label = "easuCon(${case.joinToString()})"
            assertEquals(16, con.size, label)
            assertAllFinite(con, label)
        }
    }

    @Test
    fun `easuCon 0 尺寸等同於把尺寸夾到 1`() {
        assertContentEquals(
            FsrConstants.easuCon(1, 1, 1, 1),
            FsrConstants.easuCon(0, 0, 0, 0),
        )
        assertContentEquals(
            FsrConstants.easuCon(1280, 720, 1, 1),
            FsrConstants.easuCon(1280, 720, 0, 0),
        )
    }

    @Test
    fun `rcasCon sharpness 0 0_8 2 回傳長度 4 且 x 隨 sharpness 單調遞減`() {
        val sharp = FsrConstants.rcasCon(0.0f)
        val medium = FsrConstants.rcasCon(0.8f)
        val soft = FsrConstants.rcasCon(2.0f)

        listOf(sharp, medium, soft).forEachIndexed { index, con ->
            assertEquals(4, con.size, "rcasCon #$index")
            assertAllFinite(con, "rcasCon #$index")
        }

        // AMD 原式：sharpness = exp2(-sharpness)，沒有再乘任何係數。
        // FsrConstants 內部用 exp(-s*ln2) 實作 exp2，測試端的 ln2 常數精度略有不同，
        // 所以這幾條用 1e-5 容差（等同 exp2 的 float32 精度）。
        val ln2 = 0.6931472f
        assertEquals(1.0f, sharp[0], 0.0f)                    // exp2(-0) = 1
        assertEquals(exp(-0.8f * ln2), medium[0], 1e-5f)      // exp2(-0.8) ≈ 0.5743
        assertEquals(0.25f, soft[0], 1e-5f)                   // exp2(-2) = 0.25

        assertTrue(sharp[0] > medium[0], "0.0 應該比 0.8 銳")
        assertTrue(medium[0] > soft[0], "0.8 應該比 2.0 銳")
        assertTrue(soft[0] < sharp[0] && soft[0] < medium[0], "sharpness=2 應該是最鈍（.x 最小）")

        // con.y 是 half2 打包（AMD 的 AU1_AH2_AF2），shader 端不讀；這裡只鎖住它跟 .x 一致。
        // half 只有 10 bit 尾數，0.8 這條的容差放到 1e-3。
        assertEquals(sharp[0], halfFromBits(sharp[1].toRawBits() and 0xFFFF), 1e-4f)
        assertEquals(medium[0], halfFromBits(medium[1].toRawBits() and 0xFFFF), 1e-3f)
        assertEquals(soft[0], halfFromBits(soft[1].toRawBits() and 0xFFFF), 1e-4f)
    }

    @Test
    fun `rcasCon 在 0 或負尺寸無關的邊界值上仍然有限`() {
        for (value in listOf(0.0f, 2.0f, 8.0f, Float.MAX_VALUE, -3.0f, Float.NaN)) {
            val con = FsrConstants.rcasCon(value)
            assertEquals(4, con.size, "sharpness=$value")
            assertAllFinite(con, "sharpness=$value")
            assertTrue(con[0] > 0.0f, "sharpness=$value 的 .x 必須為正")
        }
    }

    /** `unpackHalf2x16` 的低 16 bit 部分，只為了驗證 rcasCon 的 con.y 打包。 */
    private fun halfFromBits(bits: Int): Float {
        val sign = if ((bits and 0x8000) != 0) -1.0f else 1.0f
        val exponent = (bits ushr 10) and 0x1F
        val mantissa = bits and 0x3FF
        return when (exponent) {
            0 -> sign * mantissa * Math.scalb(1.0f, -24)
            0x1F -> if (mantissa == 0) sign * Float.POSITIVE_INFINITY else Float.NaN
            else -> sign * (1.0f + mantissa / 1024.0f) * Math.scalb(1.0f, exponent - 15)
        }
    }
}
