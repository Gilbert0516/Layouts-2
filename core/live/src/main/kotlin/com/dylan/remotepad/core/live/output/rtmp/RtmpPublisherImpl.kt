package com.dylan.remotepad.core.live.output.rtmp

import com.dylan.remotepad.core.live.api.PublishError
import com.dylan.remotepad.core.live.api.PublishPhase
import com.dylan.remotepad.core.live.output.AudioTrackConfig
import com.dylan.remotepad.core.live.output.PublishStats
import com.dylan.remotepad.core.live.output.PublishStatus
import com.dylan.remotepad.core.live.output.RtmpPublisher
import com.dylan.remotepad.core.live.output.StreamEndpoint
import com.dylan.remotepad.core.live.output.VideoTrackConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * 純 Kotlin 的 RTMP／RTMPS publisher（docs/28 §7.6、§15.2）。不依賴 Android，JVM 上可以直接推給 ffmpeg 測。
 *
 * 兩條執行緒：
 * - 發送執行緒：建連線、握手、connect、publish，之後從 [RtmpSendQueue] 取樣本轉 FLV 送出。
 * - 讀取執行緒（PUBLISHING 之後才起）：回 ack 與 pong、聽伺服器的 onStatus，順便偵測上行卡死。
 *
 * [MediaSink] 的四個方法只拷資料進佇列，不碰 socket。拷的時候用 `duplicate()`：引擎把同一個 ByteBuffer
 * 依序餵給每個 sink（推流、錄影、回放），動到 position 下一個 sink 就讀到空的。
 *
 * 開始送的條件：PUBLISHING、兩軌設定都到、而且從一張關鍵影格起。時間戳以第一張送出的關鍵影格當零點，
 * 影音同一個零點，早於零點的音訊丟掉；之後**每一軌各自**單調不減（佇列已依 PTS 交錯，這裡只防呆夾住）。
 * 不能兩軌共用一個「上一個時間戳」來夾：一軌晚到時（音訊停了一下、佇列先放行視訊），晚到的那一整串
 * 都會被夾成同一個值，播放端會把那段聲音擠成一團或整段丟掉。
 *
 * 關閉：[close] 之後發送執行緒送 FCUnpublish／deleteStream 再關；上行卡住送不出去時 [FORCE_CLOSE_MS] 後硬關
 * 底層 socket（[RtmpLink.abort]）。這段期間讀取執行緒不可以自己把連線關掉。
 *
 * 金鑰只出現在 publish／FCPublish 的 payload 裡，log 只印 host。
 *
 * @param log Android 上接 `Log.i`，JVM 測試接 println；呼叫端不可以把它導去任何會上傳的地方
 */
class RtmpPublisherImpl(
    private val transport: RtmpTransport = RtmpSocketTransport(),
    private val log: (String) -> Unit = {},
    maxQueueMs: Long = 3_000,
    private val responseTimeoutMs: Long = 10_000,
    private val writeStallTimeoutMs: Long = 20_000,
) : RtmpPublisher {

    private val _status = MutableStateFlow(PublishStatus())
    override val status: StateFlow<PublishStatus> = _status.asStateFlow()

    private val _stats = MutableStateFlow(PublishStats())
    override val stats: StateFlow<PublishStats> = _stats.asStateFlow()

    /** 佇列丟光視訊、需要一張新的關鍵影格時呼叫（在編碼器的回呼執行緒上），見契約。 */
    @Volatile
    override var onKeyFrameWanted: (() -> Unit)? = null

    private val queue = RtmpSendQueue(
        maxSpanUs = maxQueueMs * 1000,
        onKeyFrameWanted = { onKeyFrameWanted?.invoke() },
    )

    // 設定依版本號保存：樣本排進來時記下當時的版本，發送端送到版本變了的那筆才補 sequence header，
    // 這樣中途換參數集（改碼率後有的編碼器會重給）也不會讓還在佇列裡的舊畫面配到新的 SPS。
    private val configLock = Object()
    private val videoConfigs = HashMap<Int, VideoTrackConfig>()
    private val audioConfigs = HashMap<Int, AudioTrackConfig>()

    @Volatile
    private var videoVersion = 0

    @Volatile
    private var audioVersion = 0

    private val connectCalled = AtomicBoolean(false)
    private val closeRequested = AtomicBoolean(false)
    private val finished = AtomicBoolean(false)

    @Volatile
    private var link: RtmpLink? = null

    @Volatile
    private var stage = RtmpStage.IDLE

    @Volatile
    private var host = "?"

    // 只在發送執行緒上用
    private var baseUs = Long.MIN_VALUE
    private var lastVideoTsMs = 0L
    private var lastAudioTsMs = 0L
    private var sentVideoVersion = 0
    private var sentAudioVersion = 0
    private var lastTickNs = 0L
    private var lastTickBytes = 0L

    override fun connect(endpoint: StreamEndpoint) {
        if (closeRequested.get() || !connectCalled.compareAndSet(false, true)) return
        val url = RtmpUrl.parse(endpoint.url)
        if (url == null || endpoint.streamKey.isBlank()) {
            log("推流位址格式不對")
            finish(PublishPhase.FAILED, PublishError.BAD_URL)
            return
        }
        host = url.host
        // close() 可能剛好插在上面的檢查與這裡之間、已經把狀態設成 CLOSED：只允許從 IDLE 轉過去，
        // 不然 CLOSED 會被 CONNECTING 蓋掉，引擎永遠等不到這條連線結束
        if (!_status.compareAndSet(PublishStatus(), PublishStatus(PublishPhase.CONNECTING))) return
        val key = endpoint.streamKey.trim()
        thread(name = "rtmp-send", isDaemon = true) { runSender(url, key) }
    }

    override fun close() {
        if (!closeRequested.compareAndSet(false, true)) return
        finish(PublishPhase.CLOSED, null)
        synchronized(configLock) { configLock.notifyAll() }
        queue.wake()
        if (stage == RtmpStage.STREAMING) {
            // 發送執行緒會送 FCUnpublish／deleteStream 再關；上行卡住送不出去時，3 秒後硬關
            thread(name = "rtmp-close", isDaemon = true) {
                try {
                    Thread.sleep(FORCE_CLOSE_MS)
                } catch (_: InterruptedException) {
                }
                link?.abort()
            }
        } else {
            // 還在連線或握手：直接關 socket 讓卡住的 connect／read 醒來
            link?.abort()
        }
    }

    // ---------------------------------------------------------------- MediaSink

    override fun onVideoConfig(config: VideoTrackConfig) {
        val sps = AnnexB.stripStartCode(config.sps)
        val pps = AnnexB.stripStartCode(config.pps)
        synchronized(configLock) {
            val cur = videoConfigs[videoVersion]
            if (cur != null && cur.sps.contentEquals(sps) && cur.pps.contentEquals(pps) &&
                cur.width == config.width && cur.height == config.height
            ) return
            val v = videoVersion + 1
            videoConfigs[v] = VideoTrackConfig(config.width, config.height, config.fps, sps, pps, config.bitrateKbps)
            videoConfigs.keys.removeAll { it < v - KEEP_CONFIG_VERSIONS }
            videoVersion = v
            configLock.notifyAll()
        }
    }

    override fun onAudioConfig(config: AudioTrackConfig) {
        synchronized(configLock) {
            val cur = audioConfigs[audioVersion]
            if (cur != null && cur.audioSpecificConfig.contentEquals(config.audioSpecificConfig)) return
            val v = audioVersion + 1
            audioConfigs[v] = AudioTrackConfig(config.sampleRate, config.channels, config.audioSpecificConfig.copyOf(), config.bitrateKbps)
            audioConfigs.keys.removeAll { it < v - KEEP_CONFIG_VERSIONS }
            audioVersion = v
            configLock.notifyAll()
        }
    }

    override fun onVideoSample(data: ByteBuffer, ptsUs: Long, keyFrame: Boolean) {
        if (finished.get()) return
        queue.offer(MediaPacket(true, copyOut(data), ptsUs, keyFrame, videoVersion))
    }

    override fun onAudioSample(data: ByteBuffer, ptsUs: Long) {
        if (finished.get()) return
        queue.offer(MediaPacket(false, copyOut(data), ptsUs, false, audioVersion))
    }

    private fun copyOut(data: ByteBuffer): ByteArray {
        val dup = data.duplicate()
        val bytes = ByteArray(dup.remaining())
        dup.get(bytes)
        return bytes
    }

    // ---------------------------------------------------------------- 發送執行緒

    private fun runSender(url: RtmpUrl, key: String) {
        // 正常送完收尾指令才走 close_notify 的正常關法；其餘（失敗、被要求中止）一律硬關
        var graceful = false
        try {
            if (closeRequested.get()) return
            stage = RtmpStage.TCP
            val opened = transport.open(url)
            link = opened
            // close() 在 open 期間被呼叫時 link 還是 null，它關不到；這裡補關（finally）
            if (closeRequested.get()) return
            val s = opened.socket
            s.soTimeout = POLL_MS
            val deadline = RtmpDeadline(responseTimeoutMs)
            val input = TimeoutTolerantInputStream(s.getInputStream()) {
                if (closeRequested.get()) throw IOException("closed")
                deadline.check()
            }
            val conn = RtmpConnection(input, s.getOutputStream(), log)

            stage = RtmpStage.SETUP
            conn.handshake()
            deadline.restart()
            conn.setChunkSize(OUT_CHUNK_SIZE)
            conn.connect(url)
            deadline.restart()
            conn.createStream(key)
            deadline.restart()

            stage = RtmpStage.PUBLISH
            conn.publish(key)

            stage = RtmpStage.STREAMING
            // 同 connect()：close() 可能剛把狀態設成 CLOSED，不能用 PUBLISHING 蓋回去
            if (closeRequested.get() || !_status.compareAndSet(PublishStatus(PublishPhase.CONNECTING), PublishStatus(PublishPhase.PUBLISHING))) {
                graceful = closeRequested.get() && runCatching { conn.unpublish(key) }.isSuccess
                return
            }
            log("推流已開始 host=$host")
            // 推流階段伺服器可以很久不說話，讀逾時只用來檢查上行有沒有卡死
            input.onTimeout = { checkWriteStall(conn) }
            startReader(conn)
            graceful = sendLoop(conn, key)
        } catch (t: Throwable) {
            if (!closeRequested.get()) {
                val error = RtmpErrorClassifier.classify(t, stage)
                log("推流失敗 host=$host stage=$stage error=$error (${t.javaClass.simpleName})")
                finish(PublishPhase.FAILED, error)
            }
        } finally {
            val l = link
            if (graceful) l?.close() else l?.abort()
        }
    }

    /** @return true 表示是被要求關閉、而且收尾指令已經送出去（可以正常關 TLS） */
    private fun sendLoop(conn: RtmpConnection, key: String): Boolean {
        // 兩軌設定都到才開始；等的期間樣本照樣進佇列（受 3 秒上限約束）
        while (!hasBothConfigs()) {
            if (closeRequested.get()) return runCatching { conn.unpublish(key) }.isSuccess
            if (finished.get()) return false
            synchronized(configLock) {
                if (videoVersion == 0 || audioVersion == 0) configLock.wait(CONFIG_WAIT_MS)
            }
            tickStats(conn)
        }
        queue.trimToLatestKeyFrame()
        conn.sendMetadata(buildMetadata())

        while (true) {
            if (closeRequested.get()) return runCatching { conn.unpublish(key) }.isSuccess
            if (finished.get()) return false
            val pkt = queue.take(POLL_MS.toLong())
            if (pkt == null) {
                conn.flush()
                tickStats(conn)
                continue
            }
            send(conn, pkt)
            if (queue.size == 0) conn.flush()
            tickStats(conn)
        }
    }

    private fun send(conn: RtmpConnection, pkt: MediaPacket) {
        if (pkt.configVersion == 0) return
        if (pkt.video) {
            if (baseUs == Long.MIN_VALUE) {
                if (!pkt.keyFrame) return
                baseUs = pkt.ptsUs
                // 第一張關鍵影格前先把兩軌的 sequence header 都送掉（時間戳 0）
                sendVideoHeader(conn, pkt.configVersion)
                sendAudioHeader(conn, audioVersion)
            }
            if (pkt.configVersion != sentVideoVersion) sendVideoHeader(conn, pkt.configVersion)
            val payload = FlvPayloads.videoNalus(pkt.data, keyFrame = pkt.keyFrame) ?: return
            val ts = maxOf(lastVideoTsMs, (pkt.ptsUs - baseUs) / 1000)
            lastVideoTsMs = ts
            conn.sendVideo(ts, payload)
        } else {
            if (baseUs == Long.MIN_VALUE || pkt.ptsUs < baseUs) return
            if (pkt.configVersion != sentAudioVersion) sendAudioHeader(conn, pkt.configVersion)
            val skip = adtsHeaderLength(pkt.data)
            if (pkt.data.size <= skip) return
            val ts = maxOf(lastAudioTsMs, (pkt.ptsUs - baseUs) / 1000)
            lastAudioTsMs = ts
            conn.sendAudio(ts, FlvPayloads.audioRaw(pkt.data, skip, pkt.data.size - skip))
        }
    }

    private fun sendVideoHeader(conn: RtmpConnection, version: Int) {
        val cfg = synchronized(configLock) { videoConfigs[version] } ?: return
        // sequence header 用這一軌自己的時間戳：用另一軌的可能讓這一軌的時間倒退
        conn.sendVideo(lastVideoTsMs, FlvPayloads.videoSequenceHeader(cfg.sps, cfg.pps))
        sentVideoVersion = version
    }

    private fun sendAudioHeader(conn: RtmpConnection, version: Int) {
        val cfg = synchronized(configLock) { audioConfigs[version] } ?: return
        conn.sendAudio(lastAudioTsMs, FlvPayloads.audioSequenceHeader(cfg.audioSpecificConfig))
        sentAudioVersion = version
    }

    private fun hasBothConfigs(): Boolean = videoVersion != 0 && audioVersion != 0

    private fun buildMetadata(): Map<String, Any?> {
        val (v, a) = synchronized(configLock) { videoConfigs[videoVersion] to audioConfigs[audioVersion] }
        val m = LinkedHashMap<String, Any?>()
        m["duration"] = 0.0
        if (v != null) {
            m["width"] = v.width.toDouble()
            m["height"] = v.height.toDouble()
            m["framerate"] = v.fps.toDouble()
        }
        // 碼率是編碼端開播時的標稱值（契約 VideoTrackConfig.bitrateKbps）；沒給就不寫，平台自己量
        if (v != null && v.bitrateKbps > 0) m["videodatarate"] = v.bitrateKbps.toDouble()
        m["videocodecid"] = 7.0
        if (a != null) {
            m["audiosamplerate"] = a.sampleRate.toDouble()
            m["audiosamplesize"] = 16.0
            m["audiochannels"] = a.channels.toDouble()
            m["stereo"] = a.channels >= 2
        }
        if (a != null && a.bitrateKbps > 0) m["audiodatarate"] = a.bitrateKbps.toDouble()
        m["audiocodecid"] = 10.0
        m["encoder"] = "Relaypad"
        m["filesize"] = 0.0
        return m
    }

    private fun tickStats(conn: RtmpConnection) {
        val now = System.nanoTime()
        if (lastTickNs == 0L) {
            lastTickNs = now
            lastTickBytes = conn.bytesSent
            return
        }
        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(now - lastTickNs)
        if (elapsedMs < STATS_INTERVAL_MS) return
        val sent = conn.bytesSent
        val kbps = ((sent - lastTickBytes) * 8 / elapsedMs).toInt()
        lastTickNs = now
        lastTickBytes = sent
        _stats.value = PublishStats(
            sentKbps = kbps,
            queuedMs = (queue.spanUs / 1000).toInt(),
            droppedFrames = queue.droppedVideoFrames,
            sentBytes = sent,
        )
    }

    // ---------------------------------------------------------------- 讀取執行緒

    private fun startReader(conn: RtmpConnection) {
        thread(name = "rtmp-read", isDaemon = true) {
            try {
                while (!finished.get()) {
                    when (val ev = conn.readEvent()) {
                        is RtmpEvent.Status -> {
                            if (RtmpConnection.isTerminalStatus(ev.code, ev.level)) {
                                if (!closeRequested.get()) throw RtmpServerClosedException(ev.code)
                            } else {
                                log("伺服器狀態 ${ev.code}")
                            }
                        }
                        RtmpEvent.Close -> if (!closeRequested.get()) throw RtmpServerClosedException("close")
                        else -> Unit
                    }
                }
            } catch (t: Throwable) {
                // 被要求關閉時不碰連線：發送執行緒正在送收尾指令，關掉的事交給它或 3 秒硬關
                if (!closeRequested.get()) {
                    val error = RtmpErrorClassifier.classify(t, RtmpStage.STREAMING)
                    log("推流中斷 host=$host error=$error (${t.javaClass.simpleName})")
                    finish(PublishPhase.FAILED, error)
                    // 發送執行緒可能卡在寫入（上行卡死就是從這裡偵測到的）：硬關才叫得醒它
                    link?.abort()
                }
                queue.wake()
            }
        }
    }

    private fun checkWriteStall(conn: RtmpConnection) {
        // close() 之後 finished 已經是 true，但這時不能丟例外：讀取執行緒一丟就會關 socket，
        // 原本給收尾留的 3 秒只剩下一次讀逾時（不到 500ms），FCUnpublish／deleteStream 常常送不出去。
        // 收尾期間上行卡住由 close() 的 3 秒硬關處理。
        if (closeRequested.get()) return
        if (finished.get()) throw IOException("finished")
        val started = conn.writeStartedAtNs
        if (started != 0L && System.nanoTime() - started > TimeUnit.MILLISECONDS.toNanos(writeStallTimeoutMs)) {
            throw IOException("上行卡住超過 ${writeStallTimeoutMs}ms")
        }
    }

    // ---------------------------------------------------------------- 收尾

    private fun finish(phase: PublishPhase, error: PublishError?) {
        if (!finished.compareAndSet(false, true)) return
        _status.value = PublishStatus(phase, error)
        queue.clear()
        queue.wake()
    }

    companion object {
        /** 送出的 chunk 大小。大一點標頭少；OBS 也用 4096。 */
        const val OUT_CHUNK_SIZE = 4096

        private const val POLL_MS = 500
        private const val CONFIG_WAIT_MS = 200L
        private const val STATS_INTERVAL_MS = 1000L
        private const val FORCE_CLOSE_MS = 3000L
        private const val KEEP_CONFIG_VERSIONS = 4

        /** 契約說音訊是 raw AAC；萬一給了 ADTS（同步字 0xFFF）就跳過標頭。raw AAC 第一個位元組不可能是 0xFF。 */
        internal fun adtsHeaderLength(data: ByteArray): Int {
            if (data.size < 7) return 0
            if (data[0].toInt() and 0xFF != 0xFF || data[1].toInt() and 0xF0 != 0xF0) return 0
            val protectionAbsent = data[1].toInt() and 0x01
            return if (protectionAbsent == 1) 7 else 9
        }
    }
}
