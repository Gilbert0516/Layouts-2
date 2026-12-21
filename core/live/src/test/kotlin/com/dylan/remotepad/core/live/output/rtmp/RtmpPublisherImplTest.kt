package com.dylan.remotepad.core.live.output.rtmp

import com.dylan.remotepad.core.live.api.PublishError
import com.dylan.remotepad.core.live.api.PublishPhase
import com.dylan.remotepad.core.live.output.AudioTrackConfig
import com.dylan.remotepad.core.live.output.PublishStatus
import com.dylan.remotepad.core.live.output.StreamEndpoint
import com.dylan.remotepad.core.live.output.VideoTrackConfig
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * publisher 對假伺服器的行為測試：完整流程、控制訊息、各種失敗對應到 [PublishError]、金鑰不進 log。
 */
class RtmpPublisherImplTest {

    private val key = "live_secret_KEY_123"
    private val logs = CopyOnWriteArrayList<String>()
    private val servers = ArrayList<FakeRtmpServer>()
    private val publishers = ArrayList<RtmpPublisherImpl>()

    private val sps = byteArrayOf(0x67, 0x64, 0x00, 0x1F, 0xAC.toByte(), 0xD9.toByte())
    private val pps = byteArrayOf(0x68, 0xEB.toByte(), 0xE3.toByte(), 0xCB.toByte())
    private val asc = byteArrayOf(0x11, 0x90.toByte())

    private fun server(b: FakeRtmpServer.Behavior = FakeRtmpServer.Behavior()) = FakeRtmpServer(b).also { servers += it }

    private fun publisher() = RtmpPublisherImpl(
        transport = RtmpSocketTransport(connectTimeoutMs = 3_000),
        log = { logs += it },
        responseTimeoutMs = 3_000,
    ).also { publishers += it }

    private fun endpoint(port: Int) = StreamEndpoint("rtmp://127.0.0.1:$port/live/sub?x=1", key)

    private fun frame(key: Boolean, i: Int): ByteBuffer {
        val nal = byteArrayOf(if (key) 0x65 else 0x41, 0x88.toByte(), i.toByte(), 0x10)
        // 4 位元組起始碼＋AUD＋slice，確認 AUD 被去掉
        return ByteBuffer.wrap(byteArrayOf(0, 0, 0, 1, 0x09, 0xF0.toByte(), 0, 0, 0, 1) + nal)
    }

    @AfterTest
    fun tearDown() {
        publishers.forEach { it.close() }
        servers.forEach { it.close() }
        val leaked = logs.filter { it.contains(key) }
        assertTrue(leaked.isEmpty(), "金鑰跑進 log：$leaked")
    }

    @Test
    fun `full publish flow with control messages`() {
        val srv = server(FakeRtmpServer.Behavior(windowAckSize = 100, afterPublish = { it.sendPing(4242) }))
        val pub = publisher()
        pub.connect(endpoint(srv.port))
        assertEquals(PublishPhase.PUBLISHING, pub.awaitStatus { it.phase != PublishPhase.CONNECTING }.phase)

        val t0 = 1_000_000_000L
        // 音訊設定先到、視訊後到；第一張視訊不是關鍵影格要被略過。
        // 樣本照 PTS 交錯送（跟真的編碼器一樣）：先把 30 幀音訊一口氣塞進去的話，發送執行緒可能在視訊設定
        // 到了、第一張視訊還沒進來之間就開始取，佇列的 300ms 交錯等待會先放行一批還沒有零點的音訊（照設計丟掉），
        // 音訊數就對不上——那是測試的時序，不是 publisher 的行為
        pub.onAudioConfig(AudioTrackConfig(48_000, 2, asc))
        var ai = 0
        for (i in 0..30) {
            val vPts = t0 + i * 33_333L
            while (ai < 30 && t0 + ai * 21_333L <= vPts) {
                pub.onAudioSample(ByteBuffer.wrap(byteArrayOf(0x21, 0x10, ai.toByte())), t0 + ai * 21_333L)
                ai++
            }
            if (i == 0) pub.onVideoConfig(VideoTrackConfig(1280, 720, 30, sps, pps, bitrateKbps = 3000))
            pub.onVideoSample(frame(i == 1, i), vPts, keyFrame = i == 1)
        }

        val media = { srv.messages.filter { it.type == RtmpMessageType.VIDEO || it.type == RtmpMessageType.AUDIO } }
        assertTrue(eventually { media().count { it.type == RtmpMessageType.AUDIO } >= 29 }, "音訊沒送完")
        pub.close()
        assertTrue(eventually { srv.commands.any { it.name == "deleteStream" } }, "沒收到 deleteStream")
        assertEquals(PublishPhase.CLOSED, pub.status.value.phase)
        assertNull(srv.failure)

        // connect 的欄位
        val connect = srv.commands.first { it.name == "connect" }
        val obj = connect.values[2] as Map<*, *>
        assertEquals("live/sub?x=1", obj["app"])
        assertEquals("rtmp://127.0.0.1:${srv.port}/live/sub?x=1", obj["tcUrl"])
        assertEquals("FMLE/3.0 (compatible; Relaypad)", obj["flashVer"])
        assertEquals("nonprivate", obj["type"])
        // 指令順序
        val names = srv.commands.map { it.name }
        assertEquals(listOf("connect", "releaseStream", "FCPublish", "createStream", "publish"), names.take(5))
        val publish = srv.commands.first { it.name == "publish" }
        assertEquals(listOf<Any?>(null, key, "live"), publish.values.drop(2))
        assertEquals(1, publish.streamId)
        assertTrue(names.indexOf("FCUnpublish") < names.indexOf("deleteStream"))

        // 控制訊息：SetChunkSize 4096、ack（窗口 100）、pong 4242、回 Window Ack Size
        val ctrl = srv.messages
        assertEquals(4096L, FakeRtmpServer.readU32(ctrl.first { it.type == RtmpMessageType.SET_CHUNK_SIZE }.payload))
        assertTrue(ctrl.any { it.type == RtmpMessageType.ACKNOWLEDGEMENT }, "沒有回 Acknowledgement")
        assertTrue(ctrl.any { it.type == RtmpMessageType.WINDOW_ACK_SIZE && FakeRtmpServer.readU32(it.payload) == 2_500_000L })
        val pong = ctrl.first { it.type == RtmpMessageType.USER_CONTROL && it.payload[1].toInt() == 7 }
        assertEquals(4242L, FakeRtmpServer.readU32(pong.payload, 2))

        // metadata 在任何影音之前
        val firstData = ctrl.indexOfFirst { it.type == RtmpMessageType.DATA_AMF0 }
        val firstMedia = ctrl.indexOfFirst { it.type == RtmpMessageType.VIDEO || it.type == RtmpMessageType.AUDIO }
        assertTrue(firstData in 0 until firstMedia)
        val meta = Amf0.decodeAll(ctrl[firstData].payload)
        assertEquals("@setDataFrame", meta[0])
        assertEquals("onMetaData", meta[1])
        val m = (meta[2] as Amf0.EcmaArray).entries
        assertEquals(1280.0, m["width"])
        assertEquals(720.0, m["height"])
        assertEquals(30.0, m["framerate"])
        assertEquals(7.0, m["videocodecid"])
        assertEquals(10.0, m["audiocodecid"])
        assertEquals(48_000.0, m["audiosamplerate"])
        assertEquals(true, m["stereo"])
        assertEquals(3000.0, m["videodatarate"])
        // 音訊設定沒帶碼率：不寫這個欄位（寫 0 會讓有些平台的健康檢查報警）
        assertFalse("audiodatarate" in m)

        // sequence header、第一張是關鍵影格、AUD 去掉、時間戳從 0 起單調不減
        val all = media()
        val v = all.filter { it.type == RtmpMessageType.VIDEO }
        val a = all.filter { it.type == RtmpMessageType.AUDIO }
        assertEquals(0x17, v[0].payload[0].toInt() and 0xFF)
        assertEquals(0, v[0].payload[1].toInt())
        assertEquals(0xAF, a[0].payload[0].toInt() and 0xFF)
        assertEquals(0, a[0].payload[1].toInt())
        assertEquals(0x17, v[1].payload[0].toInt() and 0xFF)
        assertEquals(1, v[1].payload[1].toInt())
        assertEquals(0L, v[1].timestamp)
        // AVCC：4 位元組長度 4，接 slice
        assertEquals(listOf<Byte>(0, 0, 0, 4, 0x65), v[1].payload.toList().subList(5, 10))
        assertEquals(9 + 4, v[1].payload.size)
        assertTrue(v.drop(2).all { it.payload[0].toInt() and 0xFF == 0x27 })
        // 第 0 張被略過，其餘 30 張裡最後幾張可能還卡在交錯等待
        assertTrue(v.size - 1 in 15..30, "視訊幀數 ${v.size - 1}")
        // 關鍵影格在 33.3ms，早於它的音訊（第 0、1 幀）丟掉
        assertEquals(28, a.size - 1)
        val ts = all.drop(2).map { it.timestamp }
        assertEquals(ts.sorted(), ts, "時間戳要單調不減")
        assertEquals(33L, v[2].timestamp)
        assertTrue(all.all { it.streamId == 1 })
        assertTrue(logs.any { it.contains("127.0.0.1") })
    }

    @Test
    fun `publish bad name maps to rejected`() {
        val srv = server(FakeRtmpServer.Behavior(publishStatus = "NetStream.Publish.BadName", publishLevel = "error"))
        val pub = publisher()
        pub.connect(endpoint(srv.port))
        val s = pub.awaitTerminal()
        assertEquals(PublishPhase.FAILED, s.phase)
        assertEquals(PublishError.REJECTED, s.error)
    }

    @Test
    fun `server dropping the connection on publish maps to rejected`() {
        val srv = server(FakeRtmpServer.Behavior(publishStatus = null))
        val pub = publisher()
        pub.connect(endpoint(srv.port))
        assertEquals(PublishError.REJECTED, pub.awaitTerminal().error)
    }

    @Test
    fun `connect error maps to handshake`() {
        val srv = server(FakeRtmpServer.Behavior(connectError = true))
        val pub = publisher()
        pub.connect(endpoint(srv.port))
        assertEquals(PublishError.HANDSHAKE, pub.awaitTerminal().error)
    }

    @Test
    fun `wrong rtmp version maps to handshake`() {
        val srv = server(FakeRtmpServer.Behavior(sendVersion = 6))
        val pub = publisher()
        pub.connect(endpoint(srv.port))
        assertEquals(PublishError.HANDSHAKE, pub.awaitTerminal().error)
    }

    @Test
    fun `unpublish status from server maps to closed by server`() {
        val srv = server(
            FakeRtmpServer.Behavior(afterPublish = {
                it.sendCommand(1, "onStatus", 0.0, null, mapOf("level" to "status", "code" to "NetStream.Unpublish.Success"))
            }),
        )
        val pub = publisher()
        pub.connect(endpoint(srv.port))
        val s = pub.awaitStatus { it.phase == PublishPhase.FAILED }
        assertEquals(PublishError.CLOSED_BY_SERVER, s.error)
    }

    @Test
    fun `socket dropped while publishing maps to network lost`() {
        val srv = server(FakeRtmpServer.Behavior(afterPublish = {
            Thread.sleep(200)
            it.socket.close()
        }))
        val pub = publisher()
        pub.connect(endpoint(srv.port))
        val s = pub.awaitStatus { it.phase == PublishPhase.FAILED }
        assertEquals(PublishError.NETWORK_LOST, s.error)
    }

    @Test
    fun `bad url and blank key`() {
        val a = publisher()
        a.connect(StreamEndpoint("http://example.com/app", key))
        assertEquals(PublishStatus(PublishPhase.FAILED, PublishError.BAD_URL), a.status.value)
        val b = publisher()
        b.connect(StreamEndpoint("rtmp://example.com/app", "  "))
        assertEquals(PublishError.BAD_URL, b.status.value.error)
    }

    @Test
    fun `nothing listening maps to connect timeout`() {
        val port = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }
        val pub = publisher()
        pub.connect(endpoint(port))
        assertEquals(PublishError.CONNECT_TIMEOUT, pub.awaitTerminal().error)
    }

    @Test
    fun `unknown host maps to dns`() {
        val pub = RtmpPublisherImpl(transport = { throw java.net.UnknownHostException("x") }, log = { logs += it })
        publishers += pub
        pub.connect(StreamEndpoint("rtmp://nowhere.invalid/app", key))
        assertEquals(PublishError.DNS, pub.awaitTerminal().error)
    }

    @Test
    fun `certificate failure maps to tls`() {
        val cause = java.security.cert.CertificateException("Trust anchor for certification path not found.")
        val pub = RtmpPublisherImpl(
            transport = { throw javax.net.ssl.SSLHandshakeException("bad cert").apply { initCause(cause) } },
            log = { logs += it },
        )
        publishers += pub
        pub.connect(StreamEndpoint("rtmps://example.com/app", key))
        assertEquals(PublishError.TLS, pub.awaitTerminal().error)
    }

    @Test
    fun `tls handshake reset maps to network lost so the engine reconnects`() {
        // Conscrypt 的樣子：沒有 cause，只有訊息
        val pub = RtmpPublisherImpl(
            transport = { throw javax.net.ssl.SSLHandshakeException("Read error: ssl=0x7a: I/O error during system call, Connection reset by peer") },
            log = { logs += it },
        )
        publishers += pub
        pub.connect(StreamEndpoint("rtmps://example.com/app", key))
        assertEquals(PublishError.NETWORK_LOST, pub.awaitTerminal().error)
    }

    @Test
    fun `unknown host from the resolver maps to dns`() {
        val pub = RtmpPublisherImpl(
            transport = RtmpSocketTransport(resolver = { throw java.net.UnknownHostException("nowhere") }),
            log = { logs += it },
        )
        publishers += pub
        pub.connect(StreamEndpoint("rtmp://nowhere.invalid/app", key))
        assertEquals(PublishError.DNS, pub.awaitTerminal().error)
    }

    @Test
    fun `falls back to the next resolved address when the first one refuses`() {
        val srv = server()
        val good = InetAddress.getLoopbackAddress()
        // 另一族的 loopback 上沒有人聽（伺服器只綁在 good 上）：第一個位址被拒，要換第二個
        val bad = if (good is java.net.Inet4Address) InetAddress.getByName("::1") else InetAddress.getByName("127.0.0.1")
        val pub = RtmpPublisherImpl(
            transport = RtmpSocketTransport(connectTimeoutMs = 3_000, resolver = { listOf(bad, good) }),
            log = { logs += it },
            responseTimeoutMs = 3_000,
        ).also { publishers += it }
        pub.connect(StreamEndpoint("rtmp://ingest.example:${srv.port}/live", key))
        assertEquals(PublishPhase.PUBLISHING, pub.awaitStatus { it.phase != PublishPhase.CONNECTING }.phase)
    }

    @Test
    fun `each track keeps its own monotonic timestamps when one track arrives late`() {
        val srv = server()
        val pub = publisher()
        pub.connect(endpoint(srv.port))
        assertEquals(PublishPhase.PUBLISHING, pub.awaitStatus { it.phase != PublishPhase.CONNECTING }.phase)
        pub.onAudioConfig(AudioTrackConfig(48_000, 2, asc))
        pub.onVideoConfig(VideoTrackConfig(1280, 720, 30, sps, pps))
        val t0 = 1_000_000_000L
        val audioStepUs = 21_333L
        // 音訊送到 500ms 就停；視訊一路送到 1500ms。佇列等音訊 300ms 後先放行視訊（另一軌停了）
        var a = 0
        while (a * audioStepUs <= 500_000) {
            pub.onAudioSample(ByteBuffer.wrap(byteArrayOf(0x21, 0x10, a.toByte())), t0 + a * audioStepUs)
            a++
        }
        for (i in 0..45) pub.onVideoSample(frame(i == 0, i), t0 + i * 33_333L, keyFrame = i == 0)
        val videoTs = { srv.messages.filter { it.type == RtmpMessageType.VIDEO }.drop(1).map { it.timestamp } }
        assertTrue(eventually { videoTs().any { it >= 1_100 } }, "視訊沒有先放行")
        // 停了 400ms 以上的音訊這時才補送（PTS 照原本的時間軸），之後接著送到 1500ms
        while (a * audioStepUs <= 1_500_000) {
            pub.onAudioSample(ByteBuffer.wrap(byteArrayOf(0x21, 0x10, a.toByte())), t0 + a * audioStepUs)
            a++
        }
        val audioTs = { srv.messages.filter { it.type == RtmpMessageType.AUDIO }.drop(1).map { it.timestamp } }
        // 發送執行緒可能在視訊到之前就開始送：關鍵影格之前的音訊照設計丟掉，所以不要求從第 0 幀起
        assertTrue(eventually { audioTs().lastOrNull()?.let { it >= 1_450L } == true }, "音訊沒送完：${audioTs().size}")
        val at = audioTs()
        val vt = videoTs()
        assertEquals(at.sorted(), at, "音訊時間戳要單調")
        assertEquals(vt.sorted(), vt, "視訊時間戳要單調")
        // 晚到那一段的間距保留（21.3ms 一幀），不會被夾成同一個值
        val gaps = at.zipWithNext { x, y -> y - x }
        assertTrue(gaps.all { it in 20L..22L }, "音訊間距：$gaps")
        // 晚到的那一段確實早於已送出的視訊（不然這個測試沒測到東西）
        assertTrue(at.any { it in 520L..1_000L } && vt.max() >= 1_100L)
        pub.close()
    }

    @Test
    fun `close racing connect never leaves the publisher stuck in connecting`() {
        repeat(300) {
            // 連線卡到 close() 之後才失敗：舊寫法在 close() 插進 connect() 中間時，CLOSED 會被 CONNECTING 蓋掉，
            // 而失敗時 closeRequested 已經是 true、不會再回報，狀態就永遠停在 CONNECTING
            val release = java.util.concurrent.CountDownLatch(1)
            val pub = RtmpPublisherImpl(
                transport = {
                    release.await()
                    throw java.net.ConnectException("refused")
                },
                log = { logs += it },
            )
            val barrier = java.util.concurrent.CyclicBarrier(2)
            val t = Thread {
                barrier.await()
                pub.connect(StreamEndpoint("rtmp://127.0.0.1:1/app", key))
            }.apply { start() }
            barrier.await()
            pub.close()
            t.join()
            release.countDown()
            val s = pub.awaitTerminal(2_000)
            assertEquals(PublishPhase.CLOSED, s.phase, "第 $it 次：$s")
        }
    }

    @Test
    fun `close while the uplink is stuck still sends FCUnpublish and deleteStream`() {
        // 伺服器在 publish 之後停止讀（上行塞住），close() 之後 1.2 秒才恢復：
        // 發送執行緒卡在寫一張大畫面，讀取執行緒不能在 500ms 讀逾時就把 socket 關掉（docs/28 第四輪 F1 第 3 點）
        val closed = java.util.concurrent.CountDownLatch(1)
        val srv = server(FakeRtmpServer.Behavior(afterPublish = {
            closed.await(10, java.util.concurrent.TimeUnit.SECONDS)
            Thread.sleep(1_200)
        }))
        val pub = publisher()
        pub.connect(endpoint(srv.port))
        assertEquals(PublishPhase.PUBLISHING, pub.awaitStatus { it.phase != PublishPhase.CONNECTING }.phase)
        pub.onAudioConfig(AudioTrackConfig(48_000, 2, asc))
        pub.onVideoConfig(VideoTrackConfig(1280, 720, 30, sps, pps))
        val t0 = 1_000_000_000L
        val big = ByteArray(300_000) { 0x41 }.also { it[0] = 0; it[1] = 0; it[2] = 0; it[3] = 1; it[4] = 0x65 }
        for (i in 0 until 60) {
            pub.onVideoSample(ByteBuffer.wrap(big), t0 + i * 33_333L, keyFrame = i == 0)
            pub.onAudioSample(ByteBuffer.wrap(byteArrayOf(0x21, 0x10, i.toByte())), t0 + i * 33_333L)
        }
        Thread.sleep(800)
        pub.close()
        closed.countDown()
        assertTrue(eventually(6_000) { srv.commands.any { it.name == "deleteStream" } }, "上行卡住時 close 沒送出收尾指令")
        val names = srv.commands.map { it.name }
        assertTrue("FCUnpublish" in names)
        assertEquals(PublishPhase.CLOSED, pub.status.value.phase)
    }

    @Test
    fun `close is idempotent and close before connect does not connect`() {
        val pub = publisher()
        pub.close()
        pub.close()
        assertEquals(PublishPhase.CLOSED, pub.status.value.phase)
        pub.connect(endpoint(1))
        assertEquals(PublishPhase.CLOSED, pub.status.value.phase)
        assertNotNull(pub.stats.value)
    }
}
