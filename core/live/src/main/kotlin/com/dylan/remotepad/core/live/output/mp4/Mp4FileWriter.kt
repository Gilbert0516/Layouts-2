package com.dylan.remotepad.core.live.output.mp4

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import com.dylan.remotepad.core.live.output.AudioTrackConfig
import com.dylan.remotepad.core.live.output.VideoTrackConfig
import java.nio.ByteBuffer

/**
 * 錄影與精彩回放共用的寫檔邏輯：包一個 `MediaMuxer`（MPEG_4，由 [RecordingTarget] 開好），加上 [MuxTimeline]。
 *
 * [begin] 時才 addTrack＋start，因為兩軌設定可能晚到。樣本直接寫 Annex-B：MediaMuxer 本來就吃
 * MediaCodec 的 Annex-B 輸出，它自己轉成 MP4 的長度前綴格式。
 *
 * 不是執行緒安全的，呼叫端持鎖（[finish] 除外：呼叫端先把 writer 摘下來，之後只有一條執行緒碰它）。
 */
internal class Mp4FileWriter(private val target: RecordingTarget) {

    private val muxer = target.muxer
    private val info = MediaCodec.BufferInfo()
    private var videoTrack = -1
    private var audioTrack = -1

    val timeline = MuxTimeline()

    var began = false
        private set

    var videoSamples = 0L
        private set

    var audioSamples = 0L
        private set

    /** 寫進去的樣本位元組總和（不含容器開銷），4GB 上限看這個（[RecordingRules.overSizeLimit]）。 */
    var bytesWritten = 0L
        private set

    val samplesWritten: Long get() = videoSamples + audioSamples

    fun begin(video: VideoTrackConfig, audio: AudioTrackConfig) {
        videoTrack = muxer.addTrack(videoFormat(video))
        audioTrack = muxer.addTrack(audioFormat(audio))
        muxer.start()
        began = true
    }

    /** @return false 表示這筆被時間軸丟掉（起點前的非關鍵影格） */
    fun writeVideo(data: ByteBuffer, ptsUs: Long, keyFrame: Boolean): Boolean {
        val t = timeline.video(ptsUs, keyFrame)
        if (t < 0) return false
        val size = data.remaining()
        info.set(data.position(), size, t, if (keyFrame) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
        muxer.writeSampleData(videoTrack, data, info)
        videoSamples++
        bytesWritten += size
        return true
    }

    fun writeAudio(data: ByteBuffer, ptsUs: Long): Boolean {
        val t = timeline.audio(ptsUs)
        if (t < 0) return false
        val size = data.remaining()
        info.set(data.position(), size, t, 0)
        muxer.writeSampleData(audioTrack, data, info)
        audioSamples++
        bytesWritten += size
        return true
    }

    /**
     * 收尾並交給 [RecordingTarget]：成功回檔案資訊；檔案不能用時刪掉（MediaStore 項目一起刪）回 null。
     *
     * 任一軌一個樣本都沒有（很短的錄影：關鍵影格剛到就停，音訊還沒來得及進一幀）時不當成功的收尾：
     * MPEG4Writer 遇到空軌多半在 stop() 丟例外，就算不丟，檔案也少一軌，不值得留。
     */
    fun finish(): CommittedRecording? {
        val playable = RecordingRules.hasPlayableTracks(began, videoSamples, audioSamples)
        val stopped = if (playable) {
            // 丟例外多半是空間不夠寫 moov
            runCatching { muxer.stop() }.isSuccess
        } else {
            stopQuietly()
            false
        }
        runCatching { muxer.release() }
        if (!stopped) {
            target.discard()
            return null
        }
        return target.commit()
    }

    /** 不收尾、直接丟掉（寫入中途出錯的回放）：release 後刪檔。 */
    fun abandon() {
        stopQuietly()
        runCatching { muxer.release() }
        target.discard()
    }

    /**
     * 要丟掉的檔也得先 stop 一次：`MediaMuxer.release()` 在 STARTED 狀態會自己呼叫 stop()，而那個 stop()
     * 丟例外時 release 的後半段（nativeRelease，連帶關掉它 dup 的 FD）不會跑。自己先呼叫（不管成不成功，
     * 狀態都會變成 STOPPED），之後的 release 才會完整釋放。
     */
    private fun stopQuietly() {
        if (began) runCatching { muxer.stop() }
    }

    private fun videoFormat(c: VideoTrackConfig): MediaFormat =
        MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, c.width, c.height).apply {
            setByteBuffer("csd-0", ByteBuffer.wrap(START_CODE + c.sps))
            setByteBuffer("csd-1", ByteBuffer.wrap(START_CODE + c.pps))
            if (c.fps > 0) setInteger(MediaFormat.KEY_FRAME_RATE, c.fps)
        }

    private fun audioFormat(c: AudioTrackConfig): MediaFormat =
        MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, c.sampleRate, c.channels).apply {
            setByteBuffer("csd-0", ByteBuffer.wrap(c.audioSpecificConfig))
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
        }

    companion object {
        private val START_CODE = byteArrayOf(0, 0, 0, 1)
    }
}

/** 錄影的純規則（JVM 測試用）。 */
internal object RecordingRules {

    /**
     * API 30 以下的 MediaMuxer（MPEG4Writer）用 32 位元的 chunk offset，檔案過 4 GiB 會寫壞或在 stop() 丟例外。
     * 留 3.8 GB（距 4 GiB 還有約 490 MB 給 moov 與容器開銷）：一小時 8 Mbps 的 moov 也才幾 MB。
     */
    const val LEGACY_SIZE_LIMIT_BYTES = 3_800_000_000L

    /** 最後一個有 4GB 限制的 API 等級（Android 11）。 */
    const val LAST_LIMITED_SDK = 30

    fun overSizeLimit(sdkInt: Int, bytesWritten: Long): Boolean =
        sdkInt <= LAST_LIMITED_SDK && bytesWritten >= LEGACY_SIZE_LIMIT_BYTES

    /** 影音兩軌都至少有一個樣本才呼叫 `stop()` 並留檔。 */
    fun hasPlayableTracks(began: Boolean, videoSamples: Long, audioSamples: Long): Boolean =
        began && videoSamples > 0 && audioSamples > 0
}
