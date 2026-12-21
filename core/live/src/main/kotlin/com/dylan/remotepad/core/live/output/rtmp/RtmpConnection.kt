package com.dylan.remotepad.core.live.output.rtmp

import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.SocketTimeoutException
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** 伺服器明確拒絕了某一步（connect 的 `_error`、publish 的 BadName 等）。[code] 是 onStatus 的 code，沒有就 null。 */
class RtmpRejectedException(val code: String?, message: String) : RtmpProtocolException(message)

/** 推流中伺服器主動結束（`NetStream.Unpublish.*`、`NetConnection.Connect.Closed`、`close` 指令）。 */
class RtmpServerClosedException(val code: String?) : RtmpProtocolException("伺服器結束了推流：$code")

/** 伺服器送來、上層需要知道的事件；控制訊息（ack、ping、chunk size）在 [RtmpConnection] 裡自己處理掉。 */
sealed interface RtmpEvent {
    class Result(val transactionId: Double, val values: List<Any?>) : RtmpEvent
    class Error(val transactionId: Double, val values: List<Any?>) : RtmpEvent
    class Status(val code: String?, val level: String?, val description: String?) : RtmpEvent
    data object Close : RtmpEvent
    class OtherCommand(val name: String) : RtmpEvent
    data object Control : RtmpEvent
}

/**
 * 一條 RTMP 推流連線的協定層（docs/28 §7.6）。不碰 socket 的建立與執行緒，只吃一對 stream，
 * 所以可以在 JVM 上接假伺服器或 ffmpeg 測。
 *
 * 流程照 OBS 的順序：簡單握手 → SetChunkSize → connect → releaseStream、FCPublish、createStream →
 * publish → 等 `NetStream.Publish.Start`。結束時 FCUnpublish、deleteStream。
 *
 * 讀：同一時間只能有一條執行緒呼叫 [readEvent]（連線階段是發送執行緒，推流階段換成讀取執行緒）。
 * 寫：任何執行緒都可以，內部 [writeLock] 保證一則訊息的 chunk 不會被另一則插進來。
 *
 * @param input 建議包一層 [TimeoutTolerantInputStream]：socket 讀逾時不能把 chunk 讀到一半的狀態弄壞
 */
class RtmpConnection(
    input: InputStream,
    output: OutputStream,
    private val log: (String) -> Unit = {},
) {
    private val counting = CountingInputStream(input)
    private val rawIn = DataInputStream(counting)
    private val reader = RtmpChunkReader(counting)
    private val out = BufferedOutputStream(output, 64 * 1024)
    private val writer = RtmpChunkWriter(out)
    private val writeLock = ReentrantLock()

    /** createStream 拿到的 message stream id。 */
    var streamId: Int = 0
        private set

    private var nextTransactionId = 1.0

    /** 對方要求的確認窗口；收到這麼多位元組要回一次 Acknowledgement。 */
    private var peerWindowAckSize = 0L
    private var lastAckedBytes = 0L
    private var lastWindowSentToPeer = -1L

    /** 正在寫的那一則從什麼時候開始（nanoTime），0 表示沒在寫。卡住的上行靠這個偵測（Java socket 沒有寫逾時）。 */
    @Volatile
    var writeStartedAtNs: Long = 0L
        private set

    /** 送出的位元組（含 chunk 標頭），統計用。 */
    @Volatile
    var bytesSent: Long = 0L
        private set

    // ---------------------------------------------------------------- 握手

    /**
     * 簡單握手（不帶 digest）。C2 原樣回 S1，ffmpeg 的伺服器模式會比對 C2 的 epoch 與亂數是不是 S1 的；
     * 各家 ingest 對簡單握手都接受（OBS 也是送簡單握手）。S2 不嚴格比對，有的伺服器不照規格回。
     */
    fun handshake() {
        val c1 = ByteArray(HANDSHAKE_SIZE)
        // time 填 0、zero 填 0，其餘亂數
        SecureRandom().nextBytes(c1)
        for (i in 0 until 8) c1[i] = 0
        writeRaw { o ->
            o.write(RTMP_VERSION)
            o.write(c1)
        }
        val s0 = rawIn.readUnsignedByte()
        if (s0 != RTMP_VERSION) throw RtmpProtocolException("伺服器回的 RTMP 版本是 $s0")
        val s1 = ByteArray(HANDSHAKE_SIZE)
        rawIn.readFully(s1)
        writeRaw { o -> o.write(s1) }
        val s2 = ByteArray(HANDSHAKE_SIZE)
        rawIn.readFully(s2)
        // 握手的位元組不算進 Acknowledgement 的計數
        counting.resetCount()
    }

    // ---------------------------------------------------------------- 指令

    fun setChunkSize(size: Int) {
        val payload = u32(size.toLong() and 0x7FFFFFFF)
        writeLock.withLock {
            writeMessage(CSID_CONTROL, RtmpMessageType.SET_CHUNK_SIZE, 0, 0, payload)
            writer.chunkSize = size
            flushLocked()
        }
    }

    /**
     * connect 並等 `_result`。被拒丟 [RtmpRejectedException]。
     *
     * flashVer 用 FMLE 開頭：部分 ingest（Wowza 系、舊的 FMS）看到 FMLE 才走「編碼器推流」的路徑。
     */
    fun connect(url: RtmpUrl) {
        val tx = nextTransactionId++
        val obj = linkedMapOf<String, Any?>(
            "app" to url.app,
            "type" to "nonprivate",
            "flashVer" to FLASH_VER,
            "swfUrl" to url.tcUrl,
            "tcUrl" to url.tcUrl,
        )
        sendCommand(0, CSID_COMMAND, "connect", tx, obj)
        when (val ev = awaitResponse(tx)) {
            is RtmpEvent.Result -> {
                val code = infoCode(ev.values)
                if (code != null && code != "NetConnection.Connect.Success") throw RtmpRejectedException(code, "connect 沒有成功：$code")
            }
            is RtmpEvent.Error -> {
                val code = infoCode(ev.values)
                throw RtmpRejectedException(code, "connect 被拒：$code")
            }
            else -> throw RtmpProtocolException("connect 沒有回應")
        }
    }

    /**
     * releaseStream、FCPublish、createStream。前兩個的回應不等（Twitch 回 `_result`、YouTube 回 `onFCPublish`、
     * 有的根本不回），只等 createStream 的 `_result` 拿 stream id。
     */
    fun createStream(streamKey: String) {
        sendCommand(0, CSID_COMMAND, "releaseStream", nextTransactionId++, null, streamKey)
        sendCommand(0, CSID_COMMAND, "FCPublish", nextTransactionId++, null, streamKey)
        val tx = nextTransactionId++
        sendCommand(0, CSID_COMMAND, "createStream", tx, null)
        when (val ev = awaitResponse(tx)) {
            is RtmpEvent.Result -> {
                val id = ev.values.drop(3).firstOrNull { it is Double } as Double?
                    ?: throw RtmpProtocolException("createStream 沒有回 stream id")
                streamId = id.toInt()
            }
            is RtmpEvent.Error -> throw RtmpRejectedException(infoCode(ev.values), "createStream 被拒")
            else -> throw RtmpProtocolException("createStream 沒有回應")
        }
    }

    /**
     * publish 並等 `onStatus NetStream.Publish.Start`。BadName、Rejected、或任何 level 是 error 的狀態都丟
     * [RtmpRejectedException]；伺服器直接斷線（Twitch 金鑰錯就是這樣）由呼叫端依所在階段判成 REJECTED。
     */
    fun publish(streamKey: String) {
        val tx = nextTransactionId++
        sendCommand(streamId, CSID_STREAM, "publish", tx, null, streamKey, "live")
        while (true) {
            when (val ev = readEvent()) {
                is RtmpEvent.Status -> {
                    if (ev.code == "NetStream.Publish.Start") return
                    if (ev.level == "error" || ev.code in PUBLISH_REJECT_CODES) {
                        throw RtmpRejectedException(ev.code, "publish 被拒：${ev.code}")
                    }
                    log("publish 等待中收到狀態 ${ev.code}")
                }
                is RtmpEvent.Error -> if (ev.transactionId == tx || ev.transactionId == 0.0) {
                    throw RtmpRejectedException(infoCode(ev.values), "publish 被拒")
                }
                RtmpEvent.Close -> throw RtmpRejectedException(null, "publish 時伺服器要求關閉")
                else -> Unit
            }
        }
    }

    /** FCUnpublish＋deleteStream，不等回應。 */
    fun unpublish(streamKey: String) {
        sendCommand(streamId, CSID_STREAM, "FCUnpublish", nextTransactionId++, null, streamKey)
        sendCommand(0, CSID_COMMAND, "deleteStream", nextTransactionId++, null, streamId.toDouble())
        flush()
    }

    // ---------------------------------------------------------------- 影音

    fun sendMetadata(metadata: Map<String, Any?>) {
        val payload = Amf0.encode("@setDataFrame", "onMetaData", Amf0.EcmaArray(metadata))
        writeLock.withLock { writeMessage(CSID_STREAM, RtmpMessageType.DATA_AMF0, streamId, 0, payload) }
    }

    fun sendVideo(timestampMs: Long, payload: ByteArray) = writeLock.withLock {
        writeMessage(CSID_VIDEO, RtmpMessageType.VIDEO, streamId, timestampMs, payload)
    }

    fun sendAudio(timestampMs: Long, payload: ByteArray) = writeLock.withLock {
        writeMessage(CSID_AUDIO, RtmpMessageType.AUDIO, streamId, timestampMs, payload)
    }

    fun flush() = writeLock.withLock { flushLocked() }

    // ---------------------------------------------------------------- 讀

    /**
     * 讀一則訊息並處理掉控制訊息；回傳上層關心的事件。控制訊息回 [RtmpEvent.Control]。
     */
    fun readEvent(): RtmpEvent {
        val msg = reader.readMessage()
        val event = handle(msg)
        maybeAck()
        return event
    }

    private fun handle(msg: RtmpMessage): RtmpEvent {
        val p = msg.payload
        when (msg.type) {
            RtmpMessageType.SET_CHUNK_SIZE -> {
                if (p.size < 4) throw RtmpProtocolException("SetChunkSize 太短")
                reader.chunkSize = (readU32(p, 0) and 0x7FFFFFFF).toInt()
            }
            RtmpMessageType.ABORT -> if (p.size >= 4) reader.abort(readU32(p, 0).toInt())
            RtmpMessageType.WINDOW_ACK_SIZE -> if (p.size >= 4) peerWindowAckSize = readU32(p, 0)
            RtmpMessageType.SET_PEER_BANDWIDTH -> if (p.size >= 4) {
                // 規格：收到的窗口跟上次送給對方的不同時，回一則 Window Ack Size
                val size = readU32(p, 0)
                if (size != lastWindowSentToPeer) {
                    lastWindowSentToPeer = size
                    sendControlIfIdle(RtmpMessageType.WINDOW_ACK_SIZE, u32(size))
                }
            }
            RtmpMessageType.USER_CONTROL -> if (p.size >= 2) {
                val event = (p[0].toInt() and 0xFF shl 8) or (p[1].toInt() and 0xFF)
                if (event == UC_PING_REQUEST && p.size >= 6) {
                    val pong = ByteArray(6)
                    pong[1] = UC_PING_RESPONSE.toByte()
                    System.arraycopy(p, 2, pong, 2, 4)
                    sendControlIfIdle(RtmpMessageType.USER_CONTROL, pong)
                }
            }
            RtmpMessageType.COMMAND_AMF0 -> return parseCommand(p, 0)
            // AMF3 command 的第一個位元組是 0（format selector），後面其實是 AMF0
            RtmpMessageType.COMMAND_AMF3 -> return parseCommand(p, if (p.isNotEmpty() && p[0].toInt() == 0) 1 else 0)
            else -> Unit
        }
        return RtmpEvent.Control
    }

    private fun parseCommand(p: ByteArray, offset: Int): RtmpEvent {
        val values = try {
            Amf0.decodeAll(p, offset, p.size - offset)
        } catch (e: RtmpProtocolException) {
            // 看不懂的指令不該讓整條推流斷掉
            log("忽略無法解析的指令：${e.message}")
            return RtmpEvent.Control
        }
        val name = values.getOrNull(0) as? String ?: return RtmpEvent.Control
        val tx = values.getOrNull(1) as? Double ?: 0.0
        return when (name) {
            "_result" -> RtmpEvent.Result(tx, values)
            "_error" -> RtmpEvent.Error(tx, values)
            "onStatus" -> {
                val info = values.drop(2).firstOrNull { it is Map<*, *> } as Map<*, *>?
                RtmpEvent.Status(info?.get("code") as? String, info?.get("level") as? String, info?.get("description") as? String)
            }
            "close" -> RtmpEvent.Close
            else -> RtmpEvent.OtherCommand(name)
        }
    }

    private fun awaitResponse(tx: Double): RtmpEvent {
        while (true) {
            when (val ev = readEvent()) {
                is RtmpEvent.Result -> if (ev.transactionId == tx) return ev
                is RtmpEvent.Error -> if (ev.transactionId == tx) return ev
                is RtmpEvent.Status -> if (ev.level == "error") throw RtmpRejectedException(ev.code, "連線被拒：${ev.code}")
                RtmpEvent.Close -> throw RtmpRejectedException(null, "伺服器要求關閉")
                else -> Unit
            }
        }
    }

    private fun maybeAck() {
        val window = peerWindowAckSize
        if (window <= 0) return
        val received = counting.count
        if (received - lastAckedBytes >= window) {
            lastAckedBytes = received
            sendControlIfIdle(RtmpMessageType.ACKNOWLEDGEMENT, u32(received and 0xFFFFFFFFL))
        }
    }

    /**
     * 讀取執行緒回控制訊息用。發送執行緒正卡在寫大畫面時拿不到鎖：最多等一下就放棄這一則
     * （ack、pong 晚一點或漏一則都無妨），讀取執行緒不能被寫入卡死，否則卡住偵測也跟著停。
     */
    private fun sendControlIfIdle(type: Int, payload: ByteArray) {
        if (!writeLock.tryLock(CONTROL_LOCK_WAIT_MS, TimeUnit.MILLISECONDS)) {
            log("上行忙，略過一則控制訊息 type=$type")
            return
        }
        try {
            writeMessage(CSID_CONTROL, type, 0, 0, payload)
            flushLocked()
        } finally {
            writeLock.unlock()
        }
    }

    private fun sendCommand(streamId: Int, csid: Int, name: String, tx: Double, vararg args: Any?) {
        val payload = Amf0.encode(name, tx, *args)
        writeLock.withLock {
            writeMessage(csid, RtmpMessageType.COMMAND_AMF0, streamId, 0, payload)
            flushLocked()
        }
    }

    // ---------------------------------------------------------------- 寫

    private fun writeMessage(csid: Int, type: Int, streamId: Int, timestamp: Long, payload: ByteArray) {
        writeStartedAtNs = System.nanoTime()
        try {
            writer.write(csid, type, streamId, timestamp, payload)
            // 標頭大約：11 位元組＋每個分片 1 位元組
            bytesSent += payload.size + 12 + payload.size / writer.chunkSize
        } finally {
            writeStartedAtNs = 0L
        }
    }

    private fun flushLocked() {
        writeStartedAtNs = System.nanoTime()
        try {
            writer.flush()
        } finally {
            writeStartedAtNs = 0L
        }
    }

    private inline fun writeRaw(block: (OutputStream) -> Unit) = writeLock.withLock {
        block(out)
        flushLocked()
    }

    companion object {
        const val HANDSHAKE_SIZE = 1536
        const val RTMP_VERSION = 3
        const val FLASH_VER = "FMLE/3.0 (compatible; Relaypad)"

        const val CSID_CONTROL = 2
        const val CSID_COMMAND = 3
        const val CSID_AUDIO = 4
        const val CSID_STREAM = 5
        const val CSID_VIDEO = 6

        private const val UC_PING_REQUEST = 6
        private const val UC_PING_RESPONSE = 7
        private const val CONTROL_LOCK_WAIT_MS = 200L

        private val PUBLISH_REJECT_CODES = setOf(
            "NetStream.Publish.BadName",
            "NetStream.Publish.Rejected",
            "NetStream.Publish.Denied",
            "NetStream.Publish.Failed",
            "NetConnection.Connect.Rejected",
            "NetConnection.Connect.Closed",
        )

        /** 推流中收到這些就算伺服器主動結束（CLOSED_BY_SERVER）。 */
        fun isTerminalStatus(code: String?, level: String?): Boolean {
            if (level == "error") return true
            if (code == null) return false
            return code.startsWith("NetStream.Unpublish") ||
                code == "NetConnection.Connect.Closed" ||
                code == "NetConnection.Connect.AppShutdown" ||
                code == "NetConnection.Connect.IdleTimeOut" ||
                code == "NetConnection.Connect.Rejected" ||
                code == "NetStream.Publish.BadName" ||
                code == "NetStream.Publish.Rejected"
        }

        /** `_result`／`_error` 的第四個值通常是 info object，取它的 code。 */
        fun infoCode(values: List<Any?>): String? =
            values.drop(2).firstNotNullOfOrNull { (it as? Map<*, *>)?.get("code") as? String }

        private fun u32(v: Long): ByteArray = byteArrayOf(
            (v ushr 24).toByte(),
            (v ushr 16).toByte(),
            (v ushr 8).toByte(),
            v.toByte(),
        )

        private fun readU32(p: ByteArray, at: Int): Long =
            (p[at].toLong() and 0xFF shl 24) or (p[at + 1].toLong() and 0xFF shl 16) or
                (p[at + 2].toLong() and 0xFF shl 8) or (p[at + 3].toLong() and 0xFF)
    }
}

/** 數讀了多少位元組（Acknowledgement 用）。 */
internal class CountingInputStream(input: InputStream) : FilterInputStream(input) {
    @Volatile
    var count: Long = 0
        private set

    fun resetCount() {
        count = 0
    }

    override fun read(): Int {
        val v = super.read()
        if (v >= 0) count++
        return v
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        val n = super.read(b, off, len)
        if (n > 0) count += n
        return n
    }
}

/**
 * socket 設短的 soTimeout，逾時時不往外丟，而是問 [onTimeout] 要不要繼續等。
 *
 * 這樣讀取執行緒可以定期醒來檢查「要關了沒、上行是不是卡死了」，又不會把 chunk 讀到一半的狀態弄壞：
 * 逾時的那次 read 沒有讀到任何位元組，重試就是從同一個位置接著讀。[onTimeout] 要放棄時自己丟例外。
 */
class TimeoutTolerantInputStream(
    input: InputStream,
    @Volatile var onTimeout: () -> Unit,
) : FilterInputStream(input) {

    override fun read(): Int {
        while (true) {
            try {
                return super.read()
            } catch (e: SocketTimeoutException) {
                onTimeout()
            }
        }
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        while (true) {
            try {
                return super.read(b, off, len)
            } catch (e: SocketTimeoutException) {
                onTimeout()
            }
        }
    }
}

/** 給 [TimeoutTolerantInputStream.onTimeout] 用：超過期限就丟真的逾時。 */
class RtmpDeadline(private val timeoutMs: Long) {
    @Volatile
    private var startNs = System.nanoTime()

    fun restart() {
        startNs = System.nanoTime()
    }

    fun check() {
        if (System.nanoTime() - startNs > TimeUnit.MILLISECONDS.toNanos(timeoutMs)) {
            throw SocketTimeoutException("RTMP 回應逾時")
        }
    }
}
