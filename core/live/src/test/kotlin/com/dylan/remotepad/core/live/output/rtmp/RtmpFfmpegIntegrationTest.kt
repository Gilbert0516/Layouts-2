package com.dylan.remotepad.core.live.output.rtmp

import com.dylan.remotepad.core.live.api.PublishError
import com.dylan.remotepad.core.live.api.PublishPhase
import com.dylan.remotepad.core.live.output.AudioTrackConfig
import com.dylan.remotepad.core.live.output.StreamEndpoint
import com.dylan.remotepad.core.live.output.VideoTrackConfig
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assume.assumeTrue
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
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
import kotlin.test.fail

/**
 * 對本機 ffmpeg 的端到端測試（docs/28 §7.6、§15.2）：沒有真機時唯一能證明推流協定寫對的地方。
 *
 * 1. ffmpeg 產生 4 秒的 H.264（High、無 B 幀、GOP 2 秒）Annex-B 與 AAC ADTS。
 * 2. 測試裡把 .h264 切成存取單元、.aac 去掉 ADTS，取出 SPS／PPS 與 AudioSpecificConfig，
 *    照真實引擎的樣子（影音兩條執行緒、照 PTS 的牆上時間節拍、`System.nanoTime` 的時間軸）餵給 publisher。
 * 3. `ffmpeg -listen 1` 當 RTMP 伺服器收流並 `-c copy` 存成 FLV；結束後用 ffprobe 檢查兩軌、尺寸、幀數、時長，
 *    再完整解碼一遍確認沒有任何錯誤。
 *
 * 找不到 ffmpeg／ffprobe 就跳過（CI 或別人的機器不該因此失敗）。
 */
class RtmpFfmpegIntegrationTest {

    private lateinit var tmp: File
    private val processes = ArrayList<Process>()
    private val logs = CopyOnWriteArrayList<String>()
    private val streamKey = "testkey"

    private val ffmpeg: String? = findTool("ffmpeg")
    private val ffprobe: String? = findTool("ffprobe")

    @BeforeTest
    fun setUp() {
        assumeTrue("找不到 ffmpeg／ffprobe，略過整合測試", ffmpeg != null && ffprobe != null)
        tmp = Files.createTempDirectory("relaypad-rtmp-it").toFile()
    }

    @AfterTest
    fun tearDown() {
        processes.forEach { it.destroyForcibly() }
        if (::tmp.isInitialized) tmp.deleteRecursively()
    }

    @Test
    fun `publishes h264 and aac that ffmpeg accepts as a valid flv`() {
        // ---- 1. 素材
        val h264 = File(tmp, "v.h264")
        val aac = File(tmp, "a.aac")
        run(
            ffmpeg!!, "-hide_banner", "-loglevel", "error", "-y",
            "-f", "lavfi", "-i", "testsrc=size=640x360:rate=30", "-t", "4",
            "-c:v", "libx264", "-preset", "veryfast", "-bf", "0", "-g", "60", "-profile:v", "high", "-pix_fmt", "yuv420p",
            "-bsf:v", "h264_mp4toannexb", "-f", "h264", h264.path,
        )
        run(
            ffmpeg, "-hide_banner", "-loglevel", "error", "-y",
            "-f", "lavfi", "-i", "sine=frequency=440:sample_rate=48000", "-t", "4",
            "-ac", "2", "-c:a", "aac", "-b:a", "128k", "-f", "adts", aac.path,
        )
        val video = H264File.parse(h264.readBytes())
        val audio = AdtsFile.parse(aac.readBytes())
        assertEquals(120, video.accessUnits.size, "素材應該是 4 秒 30fps")
        assertEquals(100, video.sps[1].toInt() and 0xFF, "素材應該是 High profile")
        assertEquals(2, video.accessUnits.count { it.second })

        // ---- 2. ffmpeg 當伺服器
        val port = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }
        val out = File(tmp, "out.flv")
        val serverLog = File(tmp, "server.log")
        val server = ProcessBuilder(
            ffmpeg, "-hide_banner", "-loglevel", "warning", "-y",
            "-listen", "1", "-timeout", "20",
            "-i", "rtmp://127.0.0.1:$port/live/$streamKey",
            "-c", "copy", "-f", "flv", out.path,
        ).redirectErrorStream(true).redirectOutput(serverLog).start()
        processes += server

        // ---- 3. 連上（ffmpeg 還沒開始 listen 時會被拒，重試）
        val publisher = connectWithRetry(port)
        assertEquals(PublishPhase.PUBLISHING, publisher.status.value.phase, "連不上 ffmpeg：${serverLog.readText()}")

        // ---- 4. 照時間戳即時餵資料，影音各一條執行緒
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
        videoThread.join(15_000)
        audioThread.join(15_000)
        // 讓佇列裡的尾巴送完
        assertTrue(eventually(3_000) { publisher.stats.value.queuedMs < 400 })
        Thread.sleep(500)
        val stats = publisher.stats.value
        publisher.close()
        assertEquals(PublishPhase.CLOSED, publisher.status.value.phase)

        assertTrue(server.waitFor(20, TimeUnit.SECONDS), "ffmpeg 沒有結束：${serverLog.readText()}")
        val serverOutput = serverLog.readText()
        println("---- ffmpeg 伺服器輸出 ----\n$serverOutput")
        println("---- publisher stats ---- $stats")
        assertTrue(out.length() > 50_000, "out.flv 太小：${out.length()}")

        // ---- 5. ffprobe
        val probeJson = run(
            ffprobe!!, "-v", "error", "-count_frames",
            "-show_entries",
            "stream=index,codec_type,codec_name,profile,width,height,pix_fmt,sample_rate,channels,nb_read_frames:format=format_name,duration,size",
            "-of", "json", out.path,
        )
        println("---- ffprobe out.flv ----\n$probeJson")
        val probe = Json.parseToJsonElement(probeJson).jsonObject
        val streams = probe["streams"]!!.jsonArray.map { it.jsonObject }
        val v = streams.single { it.str("codec_type") == "video" }
        val a = streams.single { it.str("codec_type") == "audio" }
        assertEquals("h264", v.str("codec_name"))
        assertEquals("High", v.str("profile"))
        assertEquals("640", v.str("width"))
        assertEquals("360", v.str("height"))
        assertEquals("aac", a.str("codec_name"))
        assertEquals("48000", a.str("sample_rate"))
        assertEquals("2", a.str("channels"))
        val videoFrames = v.str("nb_read_frames").toInt()
        val audioFrames = a.str("nb_read_frames").toInt()
        val duration = probe["format"]!!.jsonObject.str("duration").toDouble()
        // 收尾時佇列裡最多卡著交錯等待的 300ms，加上 close 時丟掉的尾巴
        assertTrue(videoFrames in 105..120, "視訊幀數 $videoFrames")
        assertTrue(audioFrames in audio.frames.size - 25..audio.frames.size, "音訊幀數 $audioFrames / ${audio.frames.size}")
        assertTrue(duration in 3.5..4.3, "時長 $duration")

        // ---- 6. 封包：第一個視訊封包是關鍵影格、兩軌 DTS 各自單調遞增、影音起點對齊
        val packets = run(ffprobe, "-v", "error", "-show_entries", "packet=stream_index,codec_type,dts_time,flags", "-of", "csv=p=0", out.path)
            .lines().filter { it.isNotBlank() }.map { it.split(",") }
        val vPackets = packets.filter { it[0] == "video" }
        val aPackets = packets.filter { it[0] == "audio" }
        assertTrue(vPackets.first()[3].startsWith("K"), "第一個視訊封包要是關鍵影格：${vPackets.first()}")
        assertEquals(2, vPackets.count { it[3].startsWith("K") }, "GOP 2 秒、4 秒素材應該剛好兩張關鍵影格")
        for (list in listOf(vPackets, aPackets)) {
            val dts = list.map { it[2].toDouble() }
            assertTrue(dts.zipWithNext().all { (x, y) -> y > x }, "DTS 要嚴格遞增")
        }
        assertEquals(0.0, vPackets.first()[2].toDouble(), 0.001)
        assertTrue(aPackets.first()[2].toDouble() < 0.05, "音訊起點 ${aPackets.first()[2]}")
        println("---- packets ---- video=${vPackets.size} audio=${aPackets.size} firstVideo=${vPackets.first()} firstAudio=${aPackets.first()} lastVideo=${vPackets.last()}")

        // ---- 7. 完整解碼一遍，ffmpeg 不能報任何錯
        val decodeErrors = run(ffmpeg, "-hide_banner", "-v", "error", "-i", out.path, "-f", "null", "-")
        assertEquals("", decodeErrors.trim(), "解碼有錯")

        // ---- 8. 金鑰不進 log
        assertTrue(logs.none { it.contains(streamKey) }, "金鑰跑進 log：$logs")
        assertTrue(stats.sentBytes > 100_000)
    }

    private fun connectWithRetry(port: Int): RtmpPublisherImpl {
        val deadline = System.currentTimeMillis() + 15_000
        while (true) {
            val p = RtmpPublisherImpl(transport = RtmpSocketTransport(connectTimeoutMs = 2_000), log = { logs += it; println("[rtmp] $it") })
            p.connect(StreamEndpoint("rtmp://127.0.0.1:$port/live", streamKey))
            val s = p.awaitStatus(10_000) { it.phase != PublishPhase.CONNECTING && it.phase != PublishPhase.IDLE }
            if (s.phase == PublishPhase.PUBLISHING) return p
            p.close()
            if (s.error != PublishError.CONNECT_TIMEOUT || System.currentTimeMillis() > deadline) {
                fail("推流連線失敗：$s")
            }
            Thread.sleep(100)
        }
    }

    private fun sleepUntil(startNs: Long, offsetUs: Long) {
        val targetNs = startNs + offsetUs * 1000
        while (true) {
            val wait = targetNs - System.nanoTime()
            if (wait <= 0) return
            Thread.sleep(wait / 1_000_000, (wait % 1_000_000).toInt())
        }
    }

    private fun run(vararg cmd: String): String {
        val p = ProcessBuilder(*cmd).redirectErrorStream(true).start()
        processes += p
        val output = p.inputStream.bufferedReader().readText()
        assertTrue(p.waitFor(60, TimeUnit.SECONDS), "逾時：${cmd.joinToString(" ")}")
        assertEquals(0, p.exitValue(), "${cmd.first()} 失敗：$output")
        return output
    }

    private fun JsonObject.str(key: String): String = this[key]!!.jsonPrimitive.content

    private fun findTool(name: String): String? {
        val candidates = listOf("/opt/homebrew/bin/$name", "/usr/local/bin/$name", "/usr/bin/$name") +
            (System.getenv("PATH") ?: "").split(File.pathSeparator).map { "$it/$name" }
        return candidates.firstOrNull { File(it).canExecute() }
    }
}

/** 把 Annex-B 檔切成存取單元（不含參數集），順便取第一組 SPS／PPS。 */
internal class H264File(val sps: ByteArray, val pps: ByteArray, val accessUnits: List<Pair<ByteArray, Boolean>>) {
    companion object {
        fun parse(bytes: ByteArray): H264File {
            var sps: ByteArray? = null
            var pps: ByteArray? = null
            val units = ArrayList<Pair<ByteArray, Boolean>>()
            var current = ByteArrayOutputStream()
            var currentHasSlice = false
            var currentKey = false
            fun flush() {
                if (currentHasSlice) units += current.toByteArray() to currentKey
                current = ByteArrayOutputStream()
                currentHasSlice = false
                currentKey = false
            }
            AnnexB.forEachNal(bytes, 0, bytes.size) { s, e ->
                val type = AnnexB.nalType(bytes, s)
                when (type) {
                    AnnexB.NAL_SPS -> {
                        if (currentHasSlice) flush()
                        if (sps == null) sps = bytes.copyOfRange(s, e)
                    }
                    AnnexB.NAL_PPS -> {
                        if (currentHasSlice) flush()
                        if (pps == null) pps = bytes.copyOfRange(s, e)
                    }
                    AnnexB.NAL_AUD -> if (currentHasSlice) flush()
                    AnnexB.NAL_SEI -> {
                        if (currentHasSlice) flush()
                        current.write(byteArrayOf(0, 0, 0, 1))
                        current.write(bytes, s, e - s)
                    }
                    1, AnnexB.NAL_IDR -> {
                        // first_mb_in_slice == 0（ue(v) 的第一個位元是 1）表示新的一張
                        val firstMbZero = e - s > 1 && (bytes[s + 1].toInt() and 0x80) != 0
                        if (currentHasSlice && firstMbZero) flush()
                        current.write(byteArrayOf(0, 0, 0, 1))
                        current.write(bytes, s, e - s)
                        currentHasSlice = true
                        if (type == AnnexB.NAL_IDR) currentKey = true
                    }
                    else -> Unit
                }
            }
            flush()
            return H264File(sps!!, pps!!, units)
        }
    }
}

/** ADTS 檔拆成 raw AAC 幀，並組出 AudioSpecificConfig。 */
internal class AdtsFile(val sampleRate: Int, val channels: Int, val audioSpecificConfig: ByteArray, val frames: List<ByteArray>) {
    companion object {
        private val RATES = intArrayOf(96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350)

        fun parse(bytes: ByteArray): AdtsFile {
            val frames = ArrayList<ByteArray>()
            var i = 0
            var objectType = 0
            var freqIndex = 0
            var channelConfig = 0
            while (i + 7 <= bytes.size) {
                val b = { k: Int -> bytes[i + k].toInt() and 0xFF }
                require(b(0) == 0xFF && (b(1) and 0xF0) == 0xF0) { "ADTS 同步字錯在 $i" }
                val protectionAbsent = b(1) and 1
                objectType = (b(2) ushr 6) + 1
                freqIndex = (b(2) ushr 2) and 0x0F
                channelConfig = ((b(2) and 1) shl 2) or (b(3) ushr 6)
                val frameLength = ((b(3) and 3) shl 11) or (b(4) shl 3) or (b(5) ushr 5)
                val header = if (protectionAbsent == 1) 7 else 9
                frames += bytes.copyOfRange(i + header, i + frameLength)
                i += frameLength
            }
            val asc = (objectType shl 11) or (freqIndex shl 7) or (channelConfig shl 3)
            return AdtsFile(RATES[freqIndex], channelConfig, byteArrayOf((asc ushr 8).toByte(), asc.toByte()), frames)
        }
    }
}
