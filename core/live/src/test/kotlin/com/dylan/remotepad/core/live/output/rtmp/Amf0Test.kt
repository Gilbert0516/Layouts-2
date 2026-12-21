package com.dylan.remotepad.core.live.output.rtmp

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class Amf0Test {

    private fun hex(s: String): ByteArray = s.replace(" ", "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test
    fun `encodes primitives byte for byte`() {
        assertContentEquals(hex("00 3FF0000000000000"), Amf0.encode(1.0))
        assertContentEquals(hex("00 4014000000000000"), Amf0.encode(5))
        assertContentEquals(hex("01 01"), Amf0.encode(true))
        assertContentEquals(hex("02 0002 6162"), Amf0.encode("ab"))
        assertContentEquals(hex("05"), Amf0.encode(null))
        assertContentEquals(hex("06"), Amf0.encode(Amf0.Undefined))
        assertContentEquals(hex("03 0001 61 00 3FF0000000000000 0000 09"), Amf0.encode(mapOf("a" to 1.0)))
        assertContentEquals(hex("08 00000001 0001 61 01 00 0000 09"), Amf0.encode(Amf0.EcmaArray(mapOf("a" to false))))
        assertContentEquals(hex("0A 00000002 05 02 0001 78"), Amf0.encode(listOf(null, "x")))
    }

    @Test
    fun `round trips a connect command`() {
        val obj = linkedMapOf<String, Any?>(
            "app" to "live/sub",
            "type" to "nonprivate",
            "flashVer" to "FMLE/3.0 (compatible; Relaypad)",
            "tcUrl" to "rtmp://h/live/sub",
            "nested" to mapOf("k" to listOf(1.0, true, null)),
            "中文" to "直播",
        )
        val bytes = Amf0.encode("connect", 1.0, obj, null, Amf0.EcmaArray(mapOf("w" to 1280.0)))
        val values = Amf0.decodeAll(bytes)
        assertEquals(listOf("connect", 1.0, obj, null, Amf0.EcmaArray(mapOf("w" to 1280.0))), values)
    }

    @Test
    fun `long string switches marker`() {
        val s = "x".repeat(70_000)
        val bytes = Amf0.encode(s)
        assertEquals(Amf0.LONG_STRING, bytes[0].toInt())
        assertEquals(listOf<Any?>(s), Amf0.decodeAll(bytes))
    }

    @Test
    fun `reads types servers send that we never write`() {
        // typed object、date、xml、reference、unsupported、ECMA array 的 count 填 0
        val bytes = hex(
            "10 0003 466F6F 0001 61 02 0001 62 0000 09" +
                "0B 3FF0000000000000 0000" +
                "0F 00000002 3C61" +
                "07 0001" +
                "0D" +
                "08 00000000 0001 6B 00 4000000000000000 0000 09",
        )
        val v = Amf0.decodeAll(bytes)
        assertEquals(mapOf("a" to "b"), v[0])
        assertEquals(1.0, v[1])
        assertEquals("<a", v[2])
        assertEquals(null, v[3])
        assertEquals(null, v[4])
        assertEquals(Amf0.EcmaArray(mapOf("k" to 2.0)), v[5])
    }

    @Test
    fun `truncated or unknown data throws protocol exception`() {
        assertFailsWith<RtmpProtocolException> { Amf0.decodeAll(hex("00 3FF0")) }
        assertFailsWith<RtmpProtocolException> { Amf0.decodeAll(hex("02 0005 6162")) }
        assertFailsWith<RtmpProtocolException> { Amf0.decodeAll(hex("03 0001 61")) }
        assertFailsWith<RtmpProtocolException> { Amf0.decodeAll(hex("11 01")) }
        assertFailsWith<RtmpProtocolException> { Amf0.decodeAll(hex("42")) }
    }
}
