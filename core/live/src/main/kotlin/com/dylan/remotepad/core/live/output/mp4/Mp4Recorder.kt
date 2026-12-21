package com.dylan.remotepad.core.live.output.mp4

import android.content.Context
import android.os.Build
import android.util.Log
import com.dylan.remotepad.core.live.output.AudioTrackConfig
import com.dylan.remotepad.core.live.output.LiveRecorder
import com.dylan.remotepad.core.live.output.LiveRecorderFactory
import com.dylan.remotepad.core.live.output.RecordingResult
import com.dylan.remotepad.core.live.output.VideoTrackConfig
import com.dylan.remotepad.core.live.output.rtmp.AnnexB
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import java.nio.ByteBuffer
import javax.inject.Inject

/**
 * MP4 錄影（docs/28 §7.6）。
 *
 * 等兩軌設定都到，再從下一張關鍵影格起寫（契約 `MediaSink`）。樣本在呼叫端的執行緒上直接交給
 * `MediaMuxer.writeSampleData`：它只把資料拷進 MPEG4Writer 自己的佇列，真正寫檔在它的執行緒上，
 * 不會長時間阻塞編碼器回呼。
 *
 * 寫到哪：見 [RecordingStorage]（API 29 起直接寫進 MediaStore 的 pending 項目，只有一份、結束不用複製）。
 *
 * 空間：開始時至少要 [MIN_FREE_TO_START]；錄影中每 2 秒看一次，低於 [MIN_FREE_WHILE_RECORDING]
 * 就停止寫入並走 [onError]，留下的空間給 [stop] 寫 moov，已錄的部分還能用。
 *
 * 大小：API 30 以下的 MediaMuxer 過 4 GiB 會把檔弄壞（[RecordingRules.overSizeLimit]）。快到時同樣停止寫入，
 * 經 [onError] 回報 [LiveRecorder.ERROR_SIZE_LIMIT]，引擎呼叫 [stop] 把這個檔乾淨地收尾，再另開一個新檔續錄。
 *
 * 中途換參數集（改碼率後有的編碼器會重給 SPS／PPS）MediaMuxer 改不了 csd，沿用第一份；
 * H.264 的關鍵影格通常會帶參數集，實際播放沒問題，但這點要真機確認（docs/28 §15.3）。
 */
class Mp4Recorder internal constructor(private val storage: RecordingStorage) : LiveRecorder {

    @Volatile
    override var onError: ((String) -> Unit)? = null

    private val lock = Any()
    private var writer: Mp4FileWriter? = null
    private var videoConfig: VideoTrackConfig? = null
    private var audioConfig: AudioTrackConfig? = null
    private var failed = false
    private var lastSpaceCheckNs = 0L

    override fun start(baseName: String): Boolean {
        synchronized(lock) {
            if (writer != null) return false
            if (storage.usableSpace() < MIN_FREE_TO_START) {
                Log.w(TAG, "空間不足，不開始錄影")
                return false
            }
            writer = try {
                Mp4FileWriter(storage.open(baseName))
            } catch (e: IOException) {
                Log.w(TAG, "開不了錄影檔：${e.javaClass.simpleName}")
                return false
            } catch (e: RuntimeException) {
                Log.w(TAG, "開不了錄影檔：${e.javaClass.simpleName}")
                return false
            }
            failed = false
            lastSpaceCheckNs = System.nanoTime()
            return true
        }
    }

    override fun stop(): RecordingResult? {
        // 鎖內只把 writer 摘下來；收尾（寫 moov、清 MediaStore 的 pending）可能要一下子，不能卡住編碼器回呼
        val w = synchronized(lock) { writer.also { writer = null } } ?: return null
        val done = w.finish() ?: return null
        return RecordingResult(done.path, done.contentUri, w.timeline.durationUs / 1000, done.sizeBytes)
    }

    override fun onVideoConfig(config: VideoTrackConfig) {
        synchronized(lock) {
            // MediaMuxer 的 csd 在 start 之後改不了；還沒 begin 時才換成新的
            if (writer?.began == true) return
            videoConfig = VideoTrackConfig(
                config.width, config.height, config.fps,
                AnnexB.stripStartCode(config.sps), AnnexB.stripStartCode(config.pps),
            )
        }
    }

    override fun onAudioConfig(config: AudioTrackConfig) {
        synchronized(lock) {
            if (writer?.began != true) {
                audioConfig = AudioTrackConfig(config.sampleRate, config.channels, config.audioSpecificConfig.copyOf())
            }
        }
    }

    override fun onVideoSample(data: ByteBuffer, ptsUs: Long, keyFrame: Boolean) {
        val err = synchronized(lock) {
            val w = writer ?: return
            if (failed) return
            try {
                if (!w.began) {
                    val v = videoConfig
                    val a = audioConfig
                    if (!keyFrame || v == null || a == null) return
                    w.begin(v, a)
                }
                w.writeVideo(data.duplicate(), ptsUs, keyFrame)
                checkSizeLocked(w) ?: checkSpaceLocked()
            } catch (e: RuntimeException) {
                failLocked("錄影寫入失敗：${e.javaClass.simpleName}")
            }
        }
        err?.let { onError?.invoke(it) }
    }

    override fun onAudioSample(data: ByteBuffer, ptsUs: Long) {
        val err = synchronized(lock) {
            val w = writer ?: return
            if (failed || !w.began) return
            try {
                w.writeAudio(data.duplicate(), ptsUs)
                checkSizeLocked(w)
            } catch (e: RuntimeException) {
                failLocked("錄影寫入失敗：${e.javaClass.simpleName}")
            }
        }
        err?.let { onError?.invoke(it) }
    }

    /** @return [LiveRecorder.ERROR_SIZE_LIMIT]（要交給 [onError]）；沒事回 null */
    private fun checkSizeLocked(w: Mp4FileWriter): String? {
        if (!RecordingRules.overSizeLimit(Build.VERSION.SDK_INT, w.bytesWritten)) return null
        failed = true
        Log.w(TAG, "錄影快到 4GB（API ${Build.VERSION.SDK_INT} 的 MediaMuxer 上限），停止寫入")
        return LiveRecorder.ERROR_SIZE_LIMIT
    }

    /** @return 要交給 [onError] 的訊息；沒事回 null */
    private fun checkSpaceLocked(): String? {
        val now = System.nanoTime()
        if (now - lastSpaceCheckNs < SPACE_CHECK_INTERVAL_NS) return null
        lastSpaceCheckNs = now
        if (storage.usableSpace() >= MIN_FREE_WHILE_RECORDING) return null
        return failLocked("儲存空間不足，錄影已停止")
    }

    private fun failLocked(message: String): String {
        failed = true
        Log.w(TAG, message)
        return message
    }

    companion object {
        private const val TAG = "RelaypadRecorder"
        private const val MIN_FREE_TO_START = 200L * 1024 * 1024
        private const val MIN_FREE_WHILE_RECORDING = 48L * 1024 * 1024
        private const val SPACE_CHECK_INTERVAL_NS = 2_000_000_000L
    }
}

class Mp4RecorderFactory @Inject constructor(
    @ApplicationContext private val context: Context,
) : LiveRecorderFactory {
    override fun create(): LiveRecorder = Mp4Recorder(RecordingStorage(context))
}
