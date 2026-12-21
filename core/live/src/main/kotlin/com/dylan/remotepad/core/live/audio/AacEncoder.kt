package com.dylan.remotepad.core.live.audio

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.util.Log
import com.dylan.remotepad.core.live.output.AudioTrackConfig
import java.nio.ByteOrder

/**
 * `MediaCodec` 的 AAC-LC 編碼器（docs/28 §7.4 第 3 點），同步模式，全部在混音執行緒上呼叫。
 *
 * 輸出的 PTS 不用 MediaCodec 回報的 `presentationTimeUs`，而是由 [clock] 依輸出幀序號推算
 * （[AudioPtsClock.outputPtsUs]）：AAC 一個存取單元固定 1024 取樣，序號就是時間；各家編碼器
 * 回報的時間戳怎麼處理 priming 不一致，混著用會讓音軌忽前忽後。
 */
internal class AacEncoder private constructor(
    private val codec: MediaCodec,
    private val clock: AudioPtsClock,
    private val channels: Int,
    /** 目標碼率，放進 [AudioTrackConfig] 給 publisher 寫 onMetaData（契約 AudioTrackConfig.bitrateKbps）。 */
    private val bitrateKbps: Int,
) {
    private val info = MediaCodec.BufferInfo()
    private var configSent = false
    private var outputIndex = 0L
    private var primingSamples = DEFAULT_PRIMING_SAMPLES
    private var lastInputPtsUs = 0L

    /** 已交出去的 AAC 幀數。 */
    val framesOut: Long get() = outputIndex

    /**
     * 送一幀 PCM（[pcm] 前 [samples] 個 short，聲道交錯）。拿不到輸入緩衝就先把輸出沖掉再等，
     * 最多等到 [deadlineNanos]；回傳 false 表示這段時間內編碼器都沒有空位（通常是編碼器卡死）。
     *
     * 不丟幀：輸出 PTS 是按輸出幀序號推的，少送一幀整條時間軸就差一幀。
     */
    fun queue(pcm: ShortArray, samples: Int, inputPtsUs: Long, callback: AudioEncoderCallback, deadlineNanos: Long): Boolean {
        while (true) {
            val index = codec.dequeueInputBuffer(INPUT_WAIT_US)
            if (index >= 0) {
                val buffer = codec.getInputBuffer(index) ?: return false
                buffer.clear()
                buffer.order(ByteOrder.LITTLE_ENDIAN)
                val bytes = samples * 2
                if (buffer.capacity() < bytes) {
                    Log.e(TAG, "AAC input buffer too small: ${buffer.capacity()} < $bytes")
                    codec.queueInputBuffer(index, 0, 0, inputPtsUs, 0)
                    return false
                }
                for (i in 0 until samples) buffer.putShort(i * 2, pcm[i])
                codec.queueInputBuffer(index, 0, bytes, inputPtsUs, 0)
                lastInputPtsUs = inputPtsUs
                return true
            }
            drain(callback, 0L)
            if (System.nanoTime() > deadlineNanos) return false
        }
    }

    /**
     * 把現有的輸出全部交出去。[timeoutUs] 只用在第一次 dequeue。
     * 回傳 true 表示看到了 end of stream。
     */
    fun drain(callback: AudioEncoderCallback, timeoutUs: Long): Boolean {
        var wait = timeoutUs
        while (true) {
            val index = codec.dequeueOutputBuffer(info, wait)
            wait = 0L
            when {
                index == MediaCodec.INFO_TRY_AGAIN_LATER -> return false
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> onFormat(codec.outputFormat, callback)
                index < 0 -> Unit // INFO_OUTPUT_BUFFERS_CHANGED（舊 API），getOutputBuffer 不需要處理
                else -> {
                    val eos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                    val buffer = codec.getOutputBuffer(index)
                    if (buffer != null && info.size > 0) {
                        buffer.position(info.offset)
                        buffer.limit(info.offset + info.size)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                            // 有些編碼器不在 output format 帶 csd-0，而是先吐一個 config buffer
                            if (!configSent) {
                                val asc = ByteArray(info.size)
                                buffer.get(asc)
                                sendConfig(asc, callback)
                            }
                        } else {
                            if (!configSent) sendConfig(FALLBACK_ASC_48K_STEREO, callback)
                            val pts = clock.outputPtsUs(outputIndex, primingSamples)
                            outputIndex++
                            callback.onSample(buffer, pts)
                        }
                    }
                    codec.releaseOutputBuffer(index, false)
                    if (eos) return true
                }
            }
        }
    }

    /** 送 end of stream 並把剩下的輸出沖完（最多等 [FINISH_TIMEOUT_MS]）。 */
    fun finish(callback: AudioEncoderCallback) {
        val deadline = System.nanoTime() + FINISH_TIMEOUT_MS * 1_000_000L
        var queued = false
        while (!queued && System.nanoTime() < deadline) {
            val index = codec.dequeueInputBuffer(INPUT_WAIT_US)
            if (index >= 0) {
                codec.queueInputBuffer(index, 0, 0, lastInputPtsUs + clock.frameDurationUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                queued = true
            } else {
                drain(callback, 0L)
            }
        }
        while (queued && System.nanoTime() < deadline) {
            if (drain(callback, OUTPUT_WAIT_US)) return
        }
        if (queued) Log.w(TAG, "AAC encoder did not reach end of stream in ${FINISH_TIMEOUT_MS}ms")
    }

    fun release() {
        runCatching { codec.stop() }
        runCatching { codec.release() }
    }

    private fun onFormat(format: MediaFormat, callback: AudioEncoderCallback) {
        if (format.containsKey(KEY_ENCODER_DELAY)) {
            primingSamples = format.getInteger(KEY_ENCODER_DELAY)
            Log.i(TAG, "AAC encoder delay from output format: $primingSamples samples")
        }
        if (configSent) return
        val csd = format.getByteBuffer("csd-0") ?: return
        val asc = ByteArray(csd.remaining())
        csd.duplicate().get(asc)
        sendConfig(asc, callback)
    }

    private fun sendConfig(asc: ByteArray, callback: AudioEncoderCallback) {
        configSent = true
        callback.onConfig(AudioTrackConfig(clock.sampleRate, channels, asc, bitrateKbps))
    }

    companion object {
        private const val TAG = "LiveAac"
        private const val MIME = MediaFormat.MIMETYPE_AUDIO_AAC
        private const val INPUT_WAIT_US = 5_000L
        private const val OUTPUT_WAIT_US = 10_000L
        private const val FINISH_TIMEOUT_MS = 300L

        // MediaFormat.KEY_ENCODER_DELAY（API 30 才有常數，字串本身更早的系統也可能帶）
        private const val KEY_ENCODER_DELAY = "encoder-delay"

        /**
         * 編碼器沒在 output format 報 encoder-delay 時用的 priming。Android 內建的
         * c2.android.aac.encoder 是 FDK，AAC-LC 的 nDelay 一般是 2048 取樣（約 43ms）。
         * 廠商的硬體編碼器可能不同，L0 第 3 項的拍手點對時會量出來（docs/28 §12.1）。
         */
        const val DEFAULT_PRIMING_SAMPLES = 2048

        /** AAC-LC（object type 2）、48 kHz（index 3）、雙聲道：編碼器什麼都沒給時的保底 csd-0。 */
        private val FALLBACK_ASC_48K_STEREO = byteArrayOf(0x11, 0x90.toByte())

        /** 建不起來（沒有 AAC 編碼器、設定被拒）回 null。 */
        fun create(sampleRate: Int, channels: Int, bitrateKbps: Int, clock: AudioPtsClock): AacEncoder? {
            val format = MediaFormat.createAudioFormat(MIME, sampleRate, channels).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, bitrateKbps * 1000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, LiveAudioPipelineImpl.FRAME_SAMPLES * channels * 2 * 2)
            }
            var codec: MediaCodec? = null
            return try {
                codec = MediaCodec.createEncoderByType(MIME)
                codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                codec.start()
                Log.i(TAG, "AAC encoder ${codec.name}: $sampleRate Hz, $channels ch, $bitrateKbps kbps")
                AacEncoder(codec, clock, channels, bitrateKbps)
            } catch (e: Exception) {
                Log.e(TAG, "AAC encoder unavailable", e)
                runCatching { codec?.release() }
                null
            }
        }
    }
}
