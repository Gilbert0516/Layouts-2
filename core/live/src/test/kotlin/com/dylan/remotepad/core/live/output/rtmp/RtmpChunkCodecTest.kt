package com.dylan.remotepad.core.live.output.rtmp

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class RtmpChunkCodecTest {

    private fun hex(s: String): ByteArray = s.replace(" ", "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test
    fun `fmt0 header layout with little endian stream id`() {
        val out = ByteArrayOutputStream()
        RtmpChunkWriter(out).write(3, RtmpMessageType.COMMAND_AMF0, 0x01020304, 0x0A0B0C, byteArrayOf(7, 8))
        assertContentEquals(hex("03 0A0B0C 000002 14 04030201 0708"), out.toByteArray())
    }

    @Test
    fun `splits into fmt3 continuation chunks`() {
        val out = ByteArrayOutputStream()
        val payload = ByteArray(300) { it.toByte() }
        RtmpChunkWriter(out).write(6, RtmpMessageType.VIDEO, 1, 40, payload)
        val b = out.toByteArray()
        assertEquals(12 + 128 + 1 + 128 + 1 + 44, b.size)
        assertEquals(0xC6, b[12 + 128].toInt() and 0xFF)
        assertEquals(0xC6, b[12 + 128 + 1 + 128].toInt() and 0xFF)
    }

    @Test
    fun `extended timestamp is repeated on continuation chunks`() {
        val out = ByteArrayOutputStream()
        val w = RtmpChunkWriter(out)
        w.chunkSize = 4
        w.write(4, RtmpMessageType.AUDIO, 1, 0x01000000, byteArrayOf(1, 2, 3, 4, 5, 6))
        assertContentEquals(
            hex("04 FFFFFF 000006 08 01000000 01000000 01020304 C4 01000000 0506"),
            out.toByteArray(),
        )
        val msg = RtmpChunkReader(ByteArrayInputStream(out.toByteArray())).apply { chunkSize = 4 }.readMessage()
        assertEquals(0x01000000L, msg.timestamp)
        assertContentEquals(byteArrayOf(1, 2, 3, 4, 5, 6), msg.payload)
    }

    @Test
    fun `two and three byte basic headers round trip`() {
        for (csid in listOf(2, 63, 64, 100, 319, 320, 1000, 65599)) {
            val out = ByteArrayOutputStream()
            RtmpChunkWriter(out).write(csid, RtmpMessageType.DATA_AMF0, 1, 5, ByteArray(200) { 9 })
            val msg = RtmpChunkReader(ByteArrayInputStream(out.toByteArray())).readMessage()
            assertEquals(csid, msg.chunkStreamId)
            assertEquals(200, msg.payload.size)
        }
    }

    @Test
    fun `reassembles interleaved chunk streams`() {
        // A（csid 4，200 位元組）的第一片 → 完整的 B（csid 2）→ A 的第二片
        val a = ByteArray(200) { (it + 1).toByte() }
        val bytes = ByteArrayOutputStream().apply {
            write(hex("04 000010 0000C8 08 01000000"))
            write(a, 0, 128)
            write(hex("02 000000 000004 05 00000000 00001000"))
            write(0xC4)
            write(a, 128, 72)
        }.toByteArray()
        val r = RtmpChunkReader(ByteArrayInputStream(bytes))
        val first = r.readMessage()
        assertEquals(RtmpMessageType.WINDOW_ACK_SIZE, first.type)
        val second = r.readMessage()
        assertEquals(4, second.chunkStreamId)
        assertEquals(16L, second.timestamp)
        assertContentEquals(a, second.payload)
    }

    @Test
    fun `fmt1 fmt2 fmt3 timestamp deltas`() {
        val bytes = hex(
            "04 0003E8 000001 08 01000000 AA" + // fmt0 ts=1000
                "84 000014 BB" + // fmt2 delta 20 → 1020
                "C4 CC" + // fmt3 新訊息，沿用 delta 20 → 1040
                "44 000005 000002 09 DDEE", // fmt1 delta 5、長度 2、type 9 → 1045
        )
        val r = RtmpChunkReader(ByteArrayInputStream(bytes))
        val ts = List(4) { r.readMessage() }
        assertEquals(listOf(1000L, 1020L, 1040L, 1045L), ts.map { it.timestamp })
        assertEquals(listOf(8, 8, 8, 9), ts.map { it.type })
        assertEquals(1, ts[3].streamId)
        assertContentEquals(hex("DDEE"), ts[3].payload)
    }

    @Test
    fun `random round trip across chunk sizes`() {
        val rnd = Random(42)
        for (chunkSize in listOf(1, 7, 128, 4096, 60_000)) {
            val out = ByteArrayOutputStream()
            val w = RtmpChunkWriter(out).apply { this.chunkSize = chunkSize }
            val sent = List(30) {
                val p = ByteArray(rnd.nextInt(0, 20_000)).also { rnd.nextBytes(it) }
                val ts = if (rnd.nextInt(5) == 0) 0xFFFFFFL + rnd.nextInt(1000) else rnd.nextLong(0, 0xFFFFFF)
                val csid = rnd.nextInt(2, 10)
                w.write(csid, RtmpMessageType.VIDEO, 1, ts, p)
                Triple(csid, ts, p)
            }
            val r = RtmpChunkReader(ByteArrayInputStream(out.toByteArray()), maxMessageSize = 1 shl 20)
            r.chunkSize = chunkSize
            for ((csid, ts, p) in sent) {
                val m = r.readMessage()
                assertEquals(csid, m.chunkStreamId)
                assertEquals(ts, m.timestamp)
                assertContentEquals(p, m.payload)
            }
            assertFailsWith<EOFException> { r.readMessage() }
        }
    }

    @Test
    fun `abort drops partial message`() {
        val bytes = ByteArrayOutputStream().apply {
            write(hex("04 000000 0000C8 08 01000000"))
            write(ByteArray(128))
            // 新的完整訊息從 fmt0 開始
            write(hex("04 000000 000001 08 01000000 55"))
        }.toByteArray()
        val r = RtmpChunkReader(ByteArrayInputStream(bytes))
        val m = r.readMessage()
        assertContentEquals(byteArrayOf(0x55), m.payload)
    }

    @Test
    fun `rejects garbage`() {
        assertFailsWith<RtmpProtocolException> { RtmpChunkReader(ByteArrayInputStream(hex("C4 00"))).readMessage() }
        assertFailsWith<RtmpProtocolException> {
            RtmpChunkReader(ByteArrayInputStream(hex("04 000000 FFFFFF 08 01000000")), maxMessageSize = 1000).readMessage()
        }
        assertFailsWith<RtmpProtocolException> { RtmpChunkReader(ByteArrayInputStream(ByteArray(0))).chunkSize = 0 }
    }
}
