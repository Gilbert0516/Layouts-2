package com.dylan.remotepad.core.live.output.rtmp

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** 對方送了看不懂的東西，或是我們這邊收到不合規的位元組。 */
open class RtmpProtocolException(message: String) : IOException(message)

/** RTMP 訊息型別（message type id）。 */
object RtmpMessageType {
    const val SET_CHUNK_SIZE = 1
    const val ABORT = 2
    const val ACKNOWLEDGEMENT = 3
    const val USER_CONTROL = 4
    const val WINDOW_ACK_SIZE = 5
    const val SET_PEER_BANDWIDTH = 6
    const val AUDIO = 8
    const val VIDEO = 9
    const val DATA_AMF3 = 15
    const val COMMAND_AMF3 = 17
    const val DATA_AMF0 = 18
    const val COMMAND_AMF0 = 20
    const val AGGREGATE = 22
}

/** 一則完整（已重組）的訊息。[timestamp] 是 32 位元無號毫秒。 */
class RtmpMessage(
    val chunkStreamId: Int,
    val type: Int,
    val streamId: Int,
    val timestamp: Long,
    val payload: ByteArray,
)

/**
 * 寫訊息並切 chunk。
 *
 * 每則訊息的第一個 chunk 一律用 fmt 0（完整標頭、絕對時間戳），後續分片用 fmt 3。
 * 不做 fmt 1／2 的標頭壓縮：一則訊息多 4 到 8 個位元組，換來不用追蹤每條 chunk stream 的前一筆狀態，
 * 影音交錯、時間戳偶爾被夾住時也不會算錯 delta。
 *
 * 時間戳到 0xFFFFFF（約 4.6 小時）以上走 extended timestamp；fmt 3 的分片也要重複帶那 4 個位元組，
 * 這是 FMS／ffmpeg／librtmp 的實際行為（規格寫得含糊，各家讀取端都照這個做）。
 *
 * 不是執行緒安全的，呼叫端（[RtmpConnection]）自己加鎖。
 */
class RtmpChunkWriter(private val out: OutputStream) {

    /** 我們送出的 chunk 大小；送完 SetChunkSize 後要同步改這裡。 */
    var chunkSize: Int = DEFAULT_CHUNK_SIZE
        set(value) {
            require(value in 1..MAX_CHUNK_SIZE)
            field = value
        }

    private val header = ByteArray(MAX_HEADER)

    fun write(
        chunkStreamId: Int,
        type: Int,
        streamId: Int,
        timestamp: Long,
        payload: ByteArray,
        offset: Int = 0,
        length: Int = payload.size - offset,
    ) {
        require(chunkStreamId in 2..65599) { "chunk stream id 超出範圍" }
        require(length in 0..0xFFFFFF) { "訊息太長" }
        val ts = timestamp and 0xFFFFFFFFL
        val extended = ts >= 0xFFFFFF

        var n = writeBasicHeader(0, chunkStreamId, 0)
        n = put24(n, if (extended) 0xFFFFFF else ts.toInt())
        n = put24(n, length)
        header[n++] = type.toByte()
        // message stream id 是 little-endian，整個 RTMP 只有這裡是
        header[n++] = streamId.toByte()
        header[n++] = (streamId ushr 8).toByte()
        header[n++] = (streamId ushr 16).toByte()
        header[n++] = (streamId ushr 24).toByte()
        if (extended) n = put32(n, ts)
        out.write(header, 0, n)

        var written = 0
        while (true) {
            val count = minOf(chunkSize, length - written)
            out.write(payload, offset + written, count)
            written += count
            if (written >= length) break
            var m = writeBasicHeader(0, chunkStreamId, 3)
            if (extended) m = put32(m, ts)
            out.write(header, 0, m)
        }
    }

    fun flush() = out.flush()

    private fun writeBasicHeader(at: Int, csid: Int, fmt: Int): Int {
        var n = at
        when {
            csid < 64 -> header[n++] = (fmt shl 6 or csid).toByte()
            csid < 320 -> {
                header[n++] = (fmt shl 6).toByte()
                header[n++] = (csid - 64).toByte()
            }
            else -> {
                header[n++] = (fmt shl 6 or 1).toByte()
                val v = csid - 64
                header[n++] = (v and 0xFF).toByte()
                header[n++] = (v ushr 8).toByte()
            }
        }
        return n
    }

    private fun put24(at: Int, v: Int): Int {
        header[at] = (v ushr 16).toByte()
        header[at + 1] = (v ushr 8).toByte()
        header[at + 2] = v.toByte()
        return at + 3
    }

    private fun put32(at: Int, v: Long): Int {
        header[at] = (v ushr 24).toByte()
        header[at + 1] = (v ushr 16).toByte()
        header[at + 2] = (v ushr 8).toByte()
        header[at + 3] = v.toByte()
        return at + 4
    }

    companion object {
        const val DEFAULT_CHUNK_SIZE = 128
        const val MAX_CHUNK_SIZE = 0xFFFFFF
        private const val MAX_HEADER = 3 + 11 + 4
    }
}

/**
 * 讀 chunk 並重組成訊息。四種 fmt、三種 basic header 長度、extended timestamp、分片交錯都要處理：
 * 伺服器可以在一則長訊息的分片之間插入別條 chunk stream 的 chunk（例如 command 中間插一個 ping）。
 */
class RtmpChunkReader(
    private val input: InputStream,
    /** 單則訊息的上限。伺服器送給推流端的都是控制與指令，很小；擋掉亂碼造成的巨大配置。 */
    private val maxMessageSize: Int = 4 * 1024 * 1024,
) {

    var chunkSize: Int = RtmpChunkWriter.DEFAULT_CHUNK_SIZE
        set(value) {
            if (value !in 1..RtmpChunkWriter.MAX_CHUNK_SIZE) throw RtmpProtocolException("對方的 chunk size 不合理：$value")
            field = value
        }

    private class StreamState {
        var hasHeader = false
        var timestamp = 0L

        /** fmt 3 開新訊息時要再加一次的時間差（fmt 0 時就是絕對時間戳，跟 ffmpeg 的讀法一致）。 */
        var lastTsField = 0L
        var extended = false
        var length = 0
        var type = 0
        var streamId = 0
        var buffer: ByteArray? = null
        var filled = 0
    }

    private val streams = HashMap<Int, StreamState>()

    /** 丟掉某條 chunk stream 讀到一半的訊息（Abort 訊息）。 */
    fun abort(chunkStreamId: Int) {
        streams[chunkStreamId]?.let {
            it.buffer = null
            it.filled = 0
        }
    }

    /** 阻塞到讀完一則訊息。串流結束丟 [EOFException]。 */
    fun readMessage(): RtmpMessage {
        while (true) {
            val msg = readChunk()
            if (msg != null) return msg
        }
    }

    private fun readChunk(): RtmpMessage? {
        val b0 = u8()
        val fmt = b0 ushr 6
        val csid = when (val low = b0 and 0x3F) {
            0 -> u8() + 64
            1 -> {
                val a = u8()
                val b = u8()
                a + b * 256 + 64
            }
            else -> low
        }
        val st = streams.getOrPut(csid) { StreamState() }
        if (fmt != 0 && !st.hasHeader) throw RtmpProtocolException("chunk stream $csid 第一個 chunk 不是 fmt 0")

        var newMessage = st.buffer == null
        when (fmt) {
            0, 1, 2 -> {
                val tsField = u24().toLong()
                if (fmt <= 1) {
                    st.length = u24()
                    st.type = u8()
                }
                if (fmt == 0) st.streamId = le32()
                st.extended = tsField == 0xFFFFFFL
                val value = if (st.extended) u32() else tsField
                st.lastTsField = value
                st.timestamp = if (fmt == 0) value else (st.timestamp + value) and 0xFFFFFFFFL
                st.hasHeader = true
                if (!newMessage) {
                    // 前一則還沒收完就來新標頭：照 ffmpeg 的做法丟掉殘缺的那則
                    st.buffer = null
                    st.filled = 0
                    newMessage = true
                }
            }
            else -> {
                if (st.extended) u32()
                if (newMessage) st.timestamp = (st.timestamp + st.lastTsField) and 0xFFFFFFFFL
            }
        }

        if (newMessage) {
            if (st.length > maxMessageSize) throw RtmpProtocolException("訊息太大：${st.length}")
            st.buffer = ByteArray(st.length)
            st.filled = 0
        }
        val buf = st.buffer!!
        val count = minOf(chunkSize, buf.size - st.filled)
        readFully(buf, st.filled, count)
        st.filled += count
        if (st.filled < buf.size) return null
        st.buffer = null
        st.filled = 0
        return RtmpMessage(csid, st.type, st.streamId, st.timestamp, buf)
    }

    private fun u8(): Int {
        val v = input.read()
        if (v < 0) throw EOFException("RTMP 連線被對方關閉")
        return v
    }

    private fun u24(): Int = (u8() shl 16) or (u8() shl 8) or u8()

    private fun u32(): Long = (u8().toLong() shl 24) or (u8().toLong() shl 16) or (u8().toLong() shl 8) or u8().toLong()

    private fun le32(): Int = u8() or (u8() shl 8) or (u8() shl 16) or (u8() shl 24)

    private fun readFully(dst: ByteArray, off: Int, len: Int) {
        var done = 0
        while (done < len) {
            val n = input.read(dst, off + done, len - done)
            if (n < 0) throw EOFException("RTMP 連線被對方關閉")
            done += n
        }
    }
}
