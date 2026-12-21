package com.dylan.remotepad.core.live.output.rtmp

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

class FlvPayloadsTest {

    private fun hex(s: String): ByteArray = s.replace(" ", "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private fun nals(b: ByteArray): List<String> {
        val out = ArrayList<String>()
        AnnexB.forEachNal(b, 0, b.size) { s, e -> out += b.copyOfRange(s, e).joinToString("") { "%02X".format(it) } }
        return out
    }

    @Test
    fun `splits 3 and 4 byte start codes and trims trailing zeros`() {
        val b = hex("00000001 0910 00000001 65AABB 000001 41CC 00 000001 06DD0000")
        assertEquals(listOf("0910", "65AABB", "41CC", "06DD"), nals(b))
    }

    @Test
    fun `data without start code is a single nal`() {
        assertEquals(listOf("65AABB"), nals(hex("65AABB")))
        assertEquals(emptyList(), nals(ByteArray(0)))
    }

    @Test
    fun `video nalus become avcc with aud dropped`() {
        val p = FlvPayloads.videoNalus(hex("00000001 09F0 00000001 0601FF 00000001 65AABBCC"), keyFrame = true)!!
        assertContentEquals(hex("17 01 000000" + "00000003 0601FF" + "00000004 65AABBCC"), p)
        val inter = FlvPayloads.videoNalus(hex("000001 41DD"), keyFrame = false)!!
        assertContentEquals(hex("27 01 000000 00000002 41DD"), inter)
        assertNull(FlvPayloads.videoNalus(hex("00000001 09F0"), keyFrame = false))
    }

    @Test
    fun `avc decoder configuration record`() {
        val sps = hex("6764001FACD9405005BB011000000300100000030300F1831960")
        val pps = hex("68EBE3CB22C0")
        val rec = FlvPayloads.avcDecoderConfigurationRecord(sps, pps)
        val expected = hex("01 64 00 1F FF E1") + byteArrayOf(0, sps.size.toByte()) + sps + hex("01 0006") + pps
        assertContentEquals(expected, rec)
        val header = FlvPayloads.videoSequenceHeader(sps, pps)
        assertContentEquals(hex("17 00 000000"), header.copyOfRange(0, 5))
        assertContentEquals(rec, header.copyOfRange(5, header.size))
    }

    @Test
    fun `aac payloads`() {
        assertContentEquals(hex("AF00 1190"), FlvPayloads.audioSequenceHeader(hex("1190")))
        assertContentEquals(hex("AF01 2110AB"), FlvPayloads.audioRaw(hex("2110AB")))
        assertContentEquals(hex("AF01 10AB"), FlvPayloads.audioRaw(hex("2110AB"), 1, 2))
    }

    @Test
    fun `strip start code from parameter sets`() {
        assertContentEquals(hex("6764"), AnnexB.stripStartCode(hex("00000001 6764")))
        assertContentEquals(hex("68EB"), AnnexB.stripStartCode(hex("000001 68EB")))
        val raw = hex("6764")
        assertSame(raw, AnnexB.stripStartCode(raw))
    }

    @Test
    fun `adts header detection`() {
        // ADTS：FFF1 = 無 CRC（7 位元組），FFF0 = 有 CRC（9 位元組）
        assertEquals(7, RtmpPublisherImpl.adtsHeaderLength(hex("FFF1 5080 2E7F FC 2110")))
        assertEquals(9, RtmpPublisherImpl.adtsHeaderLength(hex("FFF0 5080 2E7F FC 0000 2110")))
        assertEquals(0, RtmpPublisherImpl.adtsHeaderLength(hex("2110 0000 0000 00")))
        assertEquals(0, RtmpPublisherImpl.adtsHeaderLength(hex("FFF1")))
    }
}
