package com.dylan.remotepad.core.live.output.rtmp

import com.dylan.remotepad.core.live.api.PublishPhase
import com.dylan.remotepad.core.live.output.PublishStatus
import com.dylan.remotepad.core.live.output.RtmpPublisher
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import kotlin.random.Random

/**
 * 測試用的最小 RTMP 伺服器：只接一條連線，握手後依 [Behavior] 回應指令，並記下收到的每則訊息。
 * 協定層用正式程式碼的 [RtmpChunkReader]／[RtmpChunkWriter]，等於兩端互相驗。
 */
class FakeRtmpServer(private val behavior: Behavior = Behavior()) : AutoCloseable {

    class Behavior(
        val windowAckSize: Long? = null,
        val sendVersion: Int = 3,
        val connectError: Boolean = false,
        /** null：收到 publish 直接斷線（Twitch 金鑰錯的行為）。 */
        val publishStatus: String? = "NetStream.Publish.Start",
        val publishLevel: String = "status",
        val afterPublish: (Session) -> Unit = {},
    )

    class Command(val name: String, val values: List<Any?>, val streamId: Int) {
        val tx: Double get() = values[1] as Double
    }

    private val server = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
    val port: Int get() = server.localPort

    // 伺服器執行緒在寫、測試執行緒在 filter／map：synchronizedList 走訪時不拿鎖會丟 ConcurrentModificationException，
    // 換成走訪時看快照的 CopyOnWriteArrayList
    val messages: MutableList<RtmpMessage> = CopyOnWriteArrayList()
    val commands: MutableList<Command> = CopyOnWriteArrayList()

    @Volatile
    var failure: Throwable? = null

    @Volatile
    var session: Session? = null

    private val worker = thread(isDaemon = true, name = "fake-rtmp") {
        try {
            server.accept().use { s ->
                s.soTimeout = 15_000
                val sess = Session(s)
                session = sess
                sess.handshake(behavior.sendVersion)
                if (behavior.sendVersion != 3) return@use
                behavior.windowAckSize?.let { sess.sendControl(RtmpMessageType.WINDOW_ACK_SIZE, u32(it)) }
                sess.sendControl(RtmpMessageType.SET_PEER_BANDWIDTH, u32(2_500_000) + byteArrayOf(2))
                sess.setChunkSize(4096)
                loop(sess)
            }
        } catch (_: EOFException) {
        } catch (_: SocketException) {
        } catch (t: Throwable) {
            failure = t
        }
    }

    private fun loop(sess: Session) {
        while (true) {
            val msg = sess.read()
            messages += msg
            if (msg.type != RtmpMessageType.COMMAND_AMF0) continue
            val values = Amf0.decodeAll(msg.payload)
            val cmd = Command(values[0] as String, values, msg.streamId)
            commands += cmd
            when (cmd.name) {
                "connect" -> if (behavior.connectError) {
                    sess.sendCommand(0, "_error", cmd.tx, null, mapOf("level" to "error", "code" to "NetConnection.Connect.Rejected"))
                } else {
                    sess.sendCommand(0, "_result", cmd.tx, mapOf("fmsVer" to "FMS/3,5,7,7009"), mapOf("level" to "status", "code" to "NetConnection.Connect.Success"))
                    sess.sendCommand(0, "onBWDone", 0.0, null)
                }
                "releaseStream", "FCPublish" -> sess.sendCommand(0, "onFCPublish", 0.0, null, mapOf("code" to "NetStream.Publish.Start"))
                "createStream" -> sess.sendCommand(0, "_result", cmd.tx, null, 1.0)
                "publish" -> {
                    val code = behavior.publishStatus ?: run {
                        sess.socket.close()
                        return
                    }
                    sess.sendControl(RtmpMessageType.USER_CONTROL, byteArrayOf(0, 0, 0, 0, 0, 1))
                    sess.sendCommand(1, "onStatus", 0.0, null, mapOf("level" to behavior.publishLevel, "code" to code, "description" to "x"))
                    if (behavior.publishLevel == "status") behavior.afterPublish(sess)
                }
            }
        }
    }

    fun join(ms: Long = 10_000) = worker.join(ms)

    override fun close() {
        runCatching { session?.socket?.close() }
        runCatching { server.close() }
        worker.join(5_000)
    }

    class Session(val socket: Socket) {
        private val input = DataInputStream(socket.getInputStream())
        private val out = BufferedOutputStream(socket.getOutputStream())
        private val reader = RtmpChunkReader(input, maxMessageSize = 16 shl 20)
        private val writer = RtmpChunkWriter(out)
        private val lock = Any()

        fun handshake(version: Int) {
            require(input.readUnsignedByte() == 3)
            val c1 = ByteArray(1536)
            input.readFully(c1)
            val s1 = ByteArray(1536).also { Random.nextBytes(it) }
            synchronized(lock) {
                out.write(version)
                out.write(s1)
                out.write(c1)
                out.flush()
            }
            if (version != 3) return
            val c2 = ByteArray(1536)
            input.readFully(c2)
            check(c2.contentEquals(s1)) { "C2 應該原樣回 S1" }
        }

        fun read(): RtmpMessage {
            val m = reader.readMessage()
            if (m.type == RtmpMessageType.SET_CHUNK_SIZE) reader.chunkSize = (readU32(m.payload) and 0x7FFFFFFF).toInt()
            return m
        }

        fun setChunkSize(size: Int) = synchronized(lock) {
            writer.write(2, RtmpMessageType.SET_CHUNK_SIZE, 0, 0, u32(size.toLong()))
            writer.chunkSize = size
            out.flush()
        }

        fun sendControl(type: Int, payload: ByteArray) = synchronized(lock) {
            writer.write(2, type, 0, 0, payload)
            out.flush()
        }

        fun sendCommand(streamId: Int, vararg values: Any?) = synchronized(lock) {
            writer.write(3, RtmpMessageType.COMMAND_AMF0, streamId, 0, Amf0.encode(*values))
            out.flush()
        }

        fun sendPing(value: Int) = sendControl(RtmpMessageType.USER_CONTROL, byteArrayOf(0, 6) + u32(value.toLong()))
    }

    companion object {
        fun u32(v: Long) = byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte())
        fun readU32(p: ByteArray, at: Int = 0): Long =
            (p[at].toLong() and 0xFF shl 24) or (p[at + 1].toLong() and 0xFF shl 16) or
                (p[at + 2].toLong() and 0xFF shl 8) or (p[at + 3].toLong() and 0xFF)
    }
}

/** 等 publisher 進到某個狀態（或任何終止狀態）。 */
fun RtmpPublisher.awaitStatus(timeoutMs: Long = 10_000, predicate: (PublishStatus) -> Boolean): PublishStatus {
    val deadline = System.currentTimeMillis() + timeoutMs
    while (System.currentTimeMillis() < deadline) {
        val s = status.value
        if (predicate(s)) return s
        Thread.sleep(10)
    }
    return status.value
}

fun RtmpPublisher.awaitTerminal(timeoutMs: Long = 10_000): PublishStatus =
    awaitStatus(timeoutMs) { it.phase == PublishPhase.FAILED || it.phase == PublishPhase.CLOSED }

fun eventually(timeoutMs: Long = 10_000, condition: () -> Boolean): Boolean {
    val deadline = System.currentTimeMillis() + timeoutMs
    while (System.currentTimeMillis() < deadline) {
        if (condition()) return true
        Thread.sleep(10)
    }
    return condition()
}
