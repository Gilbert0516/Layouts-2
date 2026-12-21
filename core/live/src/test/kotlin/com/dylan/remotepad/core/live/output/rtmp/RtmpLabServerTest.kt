package com.dylan.remotepad.core.live.output.rtmp

import com.dylan.remotepad.core.live.api.PublishError
import com.dylan.remotepad.core.live.api.PublishPhase
import com.dylan.remotepad.core.live.output.AudioTrackConfig
import com.dylan.remotepad.core.live.output.StreamEndpoint
import com.dylan.remotepad.core.live.output.VideoTrackConfig
import org.junit.Assume.assumeTrue
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 對區網測試伺服器（`tools/live-lab`，MediaMTX）的端到端測試：真機回歸前先確認我們的 publisher 跟它講得通。
 * [RtmpFfmpegIntegrationTest] 的對面是 ffmpeg，這裡換一套獨立實作的伺服器再驗一次。
 *
 * 平常跳過。`tools/live-lab/lab.sh selftest` 會先起伺服器、設好 `RELAYPAD_LAB_RTMP`（例如 `rtmp://127.0.0.1:1935`）
 * 再跑這一支；收到的流對不對由 `verify.py` 看伺服器錄下來的檔。
 */
class RtmpLabServerTest {

    private val base: String? = System.getenv("RELAYPAD_LAB_RTMP")?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() }
    private val ffmpeg: String? =
        listOf("/opt/homebrew/bin/ffmpeg", "/usr/local/bin/ffmpeg", "/usr/bin/ffmpeg").firstOrNull { File(it).canExecute() }

    private lateinit var tmp: File
    private val logs = CopyOnWriteArrayList<String>()

    @BeforeTest
    fun setUp() {
        assumeTrue("沒設 RELAYPAD_LAB_RTMP 或找不到 ffmpeg，略過", base != null && ffmpeg != null)
        tmp = Files.createTempDirectory("relaypad-rtmp-lab").toFile()
    }

    @AfterTest
    fun tearDown() {
        if (::tmp.isInitialized) tmp.deleteRecursively()
    }

    @Test
    fun `lab server accepts a key that starts with live_`() {
        val h264 = File(tmp, "v.h264")
        val aac = File(tmp, "a.aac")
        run(
            ffmpeg!!, "-hide_banner", "-loglevel", "error", "-y",
            "-f", "lavfi", "-i", "testsrc=size=640x360:rate=30", "-t", SECONDS.toString(),
            "-c:v", "libx264", "-preset", "veryfast", "-bf", "0", "-g", "60", "-profile:v", "high", "-pix_fmt", "yuv420p",
            "-bsf:v", "h264_mp4toannexb", "-f", "h264", h264.path,
        )
        run(
            ffmpeg, "-hide_banner", "-loglevel", "error", "-y",
            "-f", "lavfi", "-i", "sine=frequency=440:sample_rate=48000", "-t", SECONDS.toString(),
            "-ac", "2", "-c:a", "aac", "-b:a", "128k", "-f", "adts", aac.path,
        )
        val video = H264File.parse(h264.readBytes())
        val audio = AdtsFile.parse(aac.readBytes())

        val publisher = publisher()
        publisher.connect(StreamEndpoint("$base/$APP", GOOD_KEY))
        val status = publisher.awaitStatus { it.phase != PublishPhase.CONNECTING && it.phase != PublishPhase.IDLE }
        assertEquals(PublishPhase.PUBLISHING, status.phase, "伺服器沒接受：$status $logs")

        // 照時間戳即時餵，影音各一條執行緒，跟引擎一樣
        val startNs = System.nanoTime()
        val baseUs = startNs / 1000
        val videoThread = thread(name = "feed-video") {
            publisher.onVideoConfig(VideoTrackConfig(640, 360, 30, video.sps, video.pps, bitrateKbps = 1000))
            video.accessUnits.forEachIndexed { i, (au, key) ->
                val ptsUs = baseUs + i * 1_000_000L / 30
                sleepUntil(startNs, ptsUs - baseUs)
                publisher.onVideoSample(ByteBuffer.wrap(au), ptsUs, key)
            }
        }
        val audioThread = thread(name = "feed-audio") {
            publisher.onAudioConfig(AudioTrackConfig(audio.sampleRate, audio.channels, audio.audioSpecificConfig, bitrateKbps = 128))
            audio.frames.forEachIndexed { i, frame ->
                val ptsUs = baseUs + i * 1024L * 1_000_000L / audio.sampleRate
                sleepUntil(startNs, ptsUs - baseUs)
                publisher.onAudioSample(ByteBuffer.wrap(frame), ptsUs)
            }
        }
        videoThread.join(30_000)
        audioThread.join(30_000)
        assertTrue(eventually(3_000) { publisher.stats.value.queuedMs < 400 })
        Thread.sleep(500)
        val stats = publisher.stats.value
        val last = publisher.status.value
        publisher.close()

        println("---- lab publisher stats ---- $stats")
        assertEquals(PublishPhase.PUBLISHING, last.phase, "推到一半斷了：$last $logs")
        assertTrue(stats.sentBytes > 100_000, "送出的量太少：$stats")
        assertEquals(0, stats.droppedFrames, "區網不該丟幀：$stats")
        assertTrue(logs.none { it.contains(GOOD_KEY) }, "金鑰跑進 log：$logs")
    }

    @Test
    fun `lab server rejects any other key and we report REJECTED`() {
        val publisher = publisher()
        publisher.connect(StreamEndpoint("$base/$APP", BAD_KEY))
        val status = publisher.awaitStatus { it.phase != PublishPhase.CONNECTING && it.phase != PublishPhase.IDLE }
        publisher.close()
        println("---- lab wrong key ---- $status")
        assertEquals(PublishPhase.FAILED, status.phase, "$logs")
        assertEquals(PublishError.REJECTED, status.error, "$logs")
    }

    private fun publisher() = RtmpPublisherImpl(
        transport = RtmpSocketTransport(connectTimeoutMs = 3_000),
        log = { logs += it; println("[rtmp] $it") },
    )

    private fun sleepUntil(startNs: Long, offsetUs: Long) {
        val targetNs = startNs + offsetUs * 1000
        while (true) {
            val wait = targetNs - System.nanoTime()
            if (wait <= 0) return
            Thread.sleep(wait / 1_000_000, (wait % 1_000_000).toInt())
        }
    }

    private fun run(vararg cmd: String) {
        val p = ProcessBuilder(*cmd).redirectErrorStream(true).start()
        val output = p.inputStream.bufferedReader().readText()
        assertTrue(p.waitFor(60, TimeUnit.SECONDS), "逾時：${cmd.joinToString(" ")}")
        assertEquals(0, p.exitValue(), "${cmd.first()} 失敗：$output")
    }

    private companion object {
        const val SECONDS = 6
        const val APP = "selftest"
        const val GOOD_KEY = "live_900001_SelfTest"
        const val BAD_KEY = "wrong_900001_SelfTest"
    }
}
