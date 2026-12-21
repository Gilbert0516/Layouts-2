package com.dylan.remotepad.core.live.output.mp4

import android.content.Context
import android.util.Log
import com.dylan.remotepad.core.live.output.AudioTrackConfig
import com.dylan.remotepad.core.live.output.RecordingResult
import com.dylan.remotepad.core.live.output.ReplayBuffer
import com.dylan.remotepad.core.live.output.ReplayBufferFactory
import com.dylan.remotepad.core.live.output.VideoTrackConfig
import com.dylan.remotepad.core.live.output.rtmp.AnnexB
import dagger.hilt.android.qualifiers.ApplicationContext
import java.nio.ByteBuffer
import javax.inject.Inject

/**
 * 精彩回放（docs/28 §7.6）：已編碼的影音留最近 [seconds] 秒在記憶體（[ReplayRing]），
 * [save] 時用跟錄影同一套 [Mp4FileWriter] 寫成 MP4，寫到 [RecordingStorage] 給的地方（API 29 起直接進相簿）。
 *
 * 記憶體上限：契約沒有傳碼率進來，所以照我們最高的檔位估（視訊 8 Mbps 加音訊與餘裕，約 10 Mbps），
 * 30 秒約 37.5 MB。實際碼率比這低時保留滿 [seconds] 秒；比這高（不該發生）就自動縮短保留時間。
 */
class ReplayBufferImpl internal constructor(
    private val storage: RecordingStorage,
    seconds: Int,
) : ReplayBuffer {

    private val lock = Any()
    private val ring = ReplayRing(
        windowUs = seconds.coerceAtLeast(1) * 1_000_000L,
        maxBytes = seconds.coerceAtLeast(1) * BYTES_PER_SECOND_CAP,
    )
    private var videoConfig: VideoTrackConfig? = null
    private var audioConfig: AudioTrackConfig? = null

    override fun onVideoConfig(config: VideoTrackConfig) {
        val c = VideoTrackConfig(
            config.width, config.height, config.fps,
            AnnexB.stripStartCode(config.sps), AnnexB.stripStartCode(config.pps),
        )
        synchronized(lock) {
            // 參數集換了，舊的畫面配不上新的 csd：從下一張關鍵影格重新累積
            val old = videoConfig
            if (old != null && !(old.sps.contentEquals(c.sps) && old.pps.contentEquals(c.pps))) ring.clear()
            videoConfig = c
        }
    }

    override fun onAudioConfig(config: AudioTrackConfig) {
        synchronized(lock) {
            audioConfig = AudioTrackConfig(config.sampleRate, config.channels, config.audioSpecificConfig.copyOf())
        }
    }

    override fun onVideoSample(data: ByteBuffer, ptsUs: Long, keyFrame: Boolean) {
        val bytes = copyOut(data)
        synchronized(lock) { ring.add(ReplayRing.Sample(true, bytes, ptsUs, keyFrame)) }
    }

    override fun onAudioSample(data: ByteBuffer, ptsUs: Long) {
        val bytes = copyOut(data)
        synchronized(lock) { ring.add(ReplayRing.Sample(false, bytes, ptsUs, false)) }
    }

    override fun save(baseName: String): RecordingResult? {
        // 鎖內只拿快照（樣本的位元組陣列排進來後就不會再改），寫檔在鎖外，直播照常往緩衝裡塞
        val (samples, v, a) = synchronized(lock) { Triple(ring.snapshot(), videoConfig, audioConfig) }
        if (samples.isNullOrEmpty() || v == null || a == null) return null

        val writer = try {
            Mp4FileWriter(storage.open(baseName))
        } catch (e: Exception) {
            Log.w(TAG, "開不了回放檔：${e.javaClass.simpleName}")
            return null
        }
        try {
            writer.begin(v, a)
            for (s in samples) {
                val buf = ByteBuffer.wrap(s.data)
                if (s.video) writer.writeVideo(buf, s.ptsUs, s.keyFrame) else writer.writeAudio(buf, s.ptsUs)
            }
        } catch (e: RuntimeException) {
            Log.w(TAG, "回放寫入失敗：${e.javaClass.simpleName}")
            // 寫到一半壞掉的檔不留：照「沒有樣本」的路徑刪掉
            writer.abandon()
            return null
        }
        val done = writer.finish() ?: return null
        return RecordingResult(done.path, done.contentUri, writer.timeline.durationUs / 1000, done.sizeBytes)
    }

    override fun clear() {
        synchronized(lock) { ring.clear() }
    }

    private fun copyOut(data: ByteBuffer): ByteArray {
        val dup = data.duplicate()
        val bytes = ByteArray(dup.remaining())
        dup.get(bytes)
        return bytes
    }

    companion object {
        private const val TAG = "RelaypadReplay"

        /** 10 Mbps：最高檔位的視訊上限（Kick 8 Mbps）加音訊與容器的餘裕。 */
        private const val BYTES_PER_SECOND_CAP = 10_000_000L / 8
    }
}

class ReplayBufferFactoryImpl @Inject constructor(
    @ApplicationContext private val context: Context,
) : ReplayBufferFactory {
    override fun create(seconds: Int): ReplayBuffer = ReplayBufferImpl(RecordingStorage(context), seconds)
}
