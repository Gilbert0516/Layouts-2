package com.dylan.remotepad.core.live.video

import java.nio.ByteBuffer
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class AnnexBTest {

    private val sps = byteArrayOf(0x67, 0x64, 0x00, 0x1F, 0xAC.toByte(), 0x2B)
    private val pps = byteArrayOf(0x68, 0xEE.toByte(), 0x3C, 0x80.toByte())
    private val idr = byteArrayOf(0x65, 0x88.toByte(), 0x84.toByte(), 0x00, 0x00, 0x03, 0x01, 0x7F)
    private val slice = byteArrayOf(0x41, 0x9A.toByte(), 0x02, 0x10)
    private val sei = byteArrayOf(0x06, 0x05, 0x01, 0x80.toByte())
    private val aud = byteArrayOf(0x09, 0xF0.toByte())

    private val sc4 = byteArrayOf(0, 0, 0, 1)
    private val sc3 = byteArrayOf(0, 0, 1)

    private fun bytes(vararg parts: ByteArray): ByteArray = parts.fold(ByteArray(0)) { acc, part -> acc + part }

    private fun remainingBytes(buffer: ByteBuffer): ByteArray {
        val copy = buffer.duplicate()
        return ByteArray(copy.remaining()).also { copy.get(it) }
    }

    @Test
    fun findsThreeAndFourByteStartCodes() {
        val data = ByteBuffer.wrap(bytes(sc4, sps, sc3, pps))
        assertEquals(1, AnnexB.findStartCode(data, 0, data.limit()))
        assertEquals(4 + sps.size, AnnexB.findStartCode(data, 4, data.limit()))
        assertEquals(-1, AnnexB.findStartCode(ByteBuffer.wrap(sps), 0, sps.size))
    }

    @Test
    fun startCodeSearchDoesNotTreatNegativeBytesAsSmall() {
        // 0xFF 轉成有號是 -1，沒有 and 0xFF 的話會被當成「小於等於 1」而亂判
        val data = ByteBuffer.wrap(byteArrayOf(0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0, 0, 1, 0x41))
        assertEquals(3, AnnexB.findStartCode(data, 0, data.limit()))
    }

    @Test
    fun walksNalsAndStripsTrailingZeros() {
        val withTrailing = bytes(sc4, sps, byteArrayOf(0, 0), sc3, pps, sc4, idr)
        val buffer = ByteBuffer.wrap(withTrailing)
        val types = mutableListOf<Int>()
        val payloads = mutableListOf<ByteArray>()
        AnnexB.forEachNal(buffer) { _, start, end, _ ->
            types += AnnexB.nalType(buffer.get(start))
            payloads += AnnexB.copy(buffer, start, end)
            true
        }
        assertEquals(listOf(7, 8, 5), types)
        assertContentEquals(sps, payloads[0])
        assertContentEquals(pps, payloads[1])
        assertContentEquals(idr, payloads[2])
    }

    @Test
    fun regionsCoverTheWholeBufferContiguously() {
        val data = bytes(sc4, aud, sc4, sps, sc3, pps, sc4, idr)
        val buffer = ByteBuffer.wrap(data)
        var expectedStart = 0
        AnnexB.forEachNal(buffer) { regionStart, _, _, regionEnd ->
            assertEquals(expectedStart, regionStart)
            expectedStart = regionEnd
            true
        }
        assertEquals(data.size, expectedStart)
    }

    @Test
    fun respectsBufferPositionAndLimit() {
        val data = bytes(byteArrayOf(9, 9, 9), sc4, sps, sc4, pps, byteArrayOf(7, 7))
        val buffer = ByteBuffer.wrap(data)
        buffer.position(3)
        buffer.limit(data.size - 2)
        val sets = AnnexB.extractParameterSets(buffer)
        assertContentEquals(sps, sets.sps)
        assertContentEquals(pps, sets.pps)
        // 呼叫端的 position／limit 不被動到
        assertEquals(3, buffer.position())
        assertEquals(data.size - 2, buffer.limit())
    }

    @Test
    fun extractsFromSeparateCsdBuffersAndMerges() {
        val csd0 = AnnexB.extractParameterSets(ByteBuffer.wrap(bytes(sc4, sps)))
        val csd1 = AnnexB.extractParameterSets(ByteBuffer.wrap(bytes(sc4, pps)))
        assertNull(csd0.pps)
        assertNull(csd1.sps)
        val merged = csd0.merge(csd1)
        assertContentEquals(sps, merged.sps)
        assertContentEquals(pps, merged.pps)
    }

    @Test
    fun extractsCsdWithoutStartCode() {
        val sets = AnnexB.extractParameterSets(ByteBuffer.wrap(sps))
        assertContentEquals(sps, sets.sps)
        assertNull(sets.pps)
    }

    @Test
    fun filterPassesThroughWhenNoParameterSets() {
        val filter = ParameterSetFilter()
        val buffer = ByteBuffer.wrap(bytes(sc4, slice))
        val result = filter.filter(buffer)
        assertSame(buffer, result)
        assertNull(filter.lastInBand)
    }

    @Test
    fun filterRemovesInBandParameterSetsBeforeKeyFrame() {
        val filter = ParameterSetFilter()
        val buffer = ByteBuffer.wrap(bytes(sc4, aud, sc4, sps, sc4, pps, sc4, sei, sc4, idr))
        val result = filter.filter(buffer)
        assertContentEquals(bytes(sc4, aud, sc4, sei, sc4, idr), remainingBytes(result))
        val inBand = assertNotNull(filter.lastInBand)
        assertContentEquals(sps, inBand.sps)
        assertContentEquals(pps, inBand.pps)
    }

    @Test
    fun filterKeepsEverythingAfterFirstVcl() {
        // 多 slice 的影格：第一個 VCL 之後原樣保留（含第二個 slice）
        val filter = ParameterSetFilter()
        val buffer = ByteBuffer.wrap(bytes(sc4, sps, sc4, pps, sc3, idr, sc3, idr))
        val result = filter.filter(buffer)
        assertContentEquals(bytes(sc3, idr, sc3, idr), remainingBytes(result))
    }

    @Test
    fun filterHonoursOffsetIntoCodecBuffer() {
        val filter = ParameterSetFilter()
        val data = bytes(byteArrayOf(1, 2, 3, 4), sc4, sps, sc4, pps, sc4, idr)
        val buffer = ByteBuffer.wrap(data)
        buffer.position(4)
        val result = filter.filter(buffer)
        assertContentEquals(bytes(sc4, idr), remainingBytes(result))
        assertEquals(4, buffer.position())
    }

    @Test
    fun filterReturnsEmptyWhenSampleIsOnlyParameterSets() {
        val filter = ParameterSetFilter()
        val result = filter.filter(ByteBuffer.wrap(bytes(sc4, sps, sc4, pps)))
        assertEquals(0, result.remaining())
        assertTrue(filter.lastInBand?.sps != null)
    }

    @Test
    fun filterResetsInBandBetweenCalls() {
        val filter = ParameterSetFilter()
        filter.filter(ByteBuffer.wrap(bytes(sc4, sps, sc4, pps, sc4, idr)))
        filter.filter(ByteBuffer.wrap(bytes(sc4, slice)))
        assertNull(filter.lastInBand)
    }

    @Test
    fun filterGrowsScratchForLargeKeyFrames() {
        val filter = ParameterSetFilter()
        val big = ByteArray(600 * 1024) { 0x55 }
        big[0] = 0x65
        val result = filter.filter(ByteBuffer.wrap(bytes(sc4, sps, sc4, pps, sc4, big)))
        assertEquals(4 + big.size, result.remaining())
    }
}
