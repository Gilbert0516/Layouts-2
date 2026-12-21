package com.dylan.remotepad.core.media

import java.nio.ByteBuffer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Annex-B 最小解析。
 *
 * 解碼器中途重建後靠 [NalUnits.isKeyFrame] 決定何時放行：判成「不是」會一直黑到逾時，
 * 判成「是」會把 P 幀送進沒有參考畫面的解碼器而花屏，兩種錯在真機上都只看得到結果。
 */
class NalUnitsTest {

    private fun nal(vararg header: Int, payload: Int = 4): ByteArray =
        byteArrayOf(0, 0, 0, 1) + header.map { it.toByte() }.toByteArray() + ByteArray(payload) { 0x55 }

    private fun buffer(vararg parts: ByteArray): ByteBuffer =
        ByteBuffer.wrap(parts.fold(ByteArray(0)) { acc, part -> acc + part })

    private fun isKey(data: ByteBuffer, h265: Boolean) =
        NalUnits.isKeyFrame(data, data.position(), data.limit(), h265)

    @Test
    fun h264IdrSliceIsKeyFrame() {
        assertTrue(isKey(buffer(nal(0x65)), h265 = false))
    }

    @Test
    fun h264NonIdrSliceIsNot() {
        assertFalse(isKey(buffer(nal(0x41)), h265 = false))
    }

    @Test
    fun h264SkipsSeiAndAudBeforeSlice() {
        assertTrue(isKey(buffer(nal(0x09), nal(0x06), nal(0x65)), h265 = false))
        assertFalse(isKey(buffer(nal(0x09), nal(0x06), nal(0x41)), h265 = false))
    }

    @Test
    fun h265IdrAndCraAreKeyFrames() {
        // IDR_N_LP（20）：PS5 實際送的那種；IDR_W_RADL（19）；CRA（21）
        assertTrue(isKey(buffer(nal(20 shl 1, 0x01)), h265 = true))
        assertTrue(isKey(buffer(nal(19 shl 1, 0x01)), h265 = true))
        assertTrue(isKey(buffer(nal(21 shl 1, 0x01)), h265 = true))
    }

    @Test
    fun h265TrailingSliceIsNot() {
        assertFalse(isKey(buffer(nal(1 shl 1, 0x01)), h265 = true))
    }

    @Test
    fun h265SkipsParameterSetsAndSei() {
        val vps = nal(32 shl 1, 0x01)
        val sei = nal(39 shl 1, 0x01)
        assertTrue(isKey(buffer(vps, sei, nal(20 shl 1, 0x01)), h265 = true))
    }

    @Test
    fun notAnnexBIsNot() {
        assertFalse(isKey(ByteBuffer.wrap(byteArrayOf(0x65, 0x00, 0x00)), h265 = false))
    }

    @Test
    fun respectsOffset() {
        val data = buffer(nal(0x67), nal(0x68), nal(0x65))
        val prefix = NalUnits.parameterSetPrefixLength(data, h265 = false)
        assertEquals(nal(0x67).size + nal(0x68).size, prefix)
        assertTrue(NalUnits.isKeyFrame(data, prefix, data.limit(), h265 = false))
    }
}
