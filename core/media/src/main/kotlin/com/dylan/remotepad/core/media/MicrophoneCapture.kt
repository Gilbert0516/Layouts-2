package com.dylan.remotepad.core.media

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 手機麥克風擷取（02 §5）：48kHz PCM16，每 10ms 一幀（480 樣本 × 聲道），
 * 直接餵給 core-session 的 opus encoder。呼叫端負責 RECORD_AUDIO 權限。
 */
class MicrophoneCapture {

    private val running = AtomicBoolean(false)
    private var thread: Thread? = null
    private var record: AudioRecord? = null

    val isRunning: Boolean get() = running.get()

    /**
     * @param channels 1 或 2。
     * @param onFrame 在擷取執行緒上呼叫，陣列每次重用，需要保留就自己拷貝。
     * @return 沒有權限或裝置不支援時回 false。
     */
    @SuppressLint("MissingPermission")
    fun start(channels: Int = 1, onFrame: (ShortArray) -> Unit): Boolean {
        if (running.get()) return true
        val channelMask = if (channels == 2) AudioFormat.CHANNEL_IN_STEREO else AudioFormat.CHANNEL_IN_MONO
        val minBuffer = AudioRecord.getMinBufferSize(SAMPLE_RATE, channelMask, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuffer <= 0) return false
        val frameSamples = FRAME_SAMPLES_PER_CHANNEL * channels
        val bufferBytes = maxOf(minBuffer, frameSamples * Short.SIZE_BYTES * BUFFER_FRAMES)
        val recorder = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                SAMPLE_RATE,
                channelMask,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferBytes,
            )
        } catch (e: Exception) {
            Log.w(TAG, "AudioRecord unavailable", e)
            return false
        }
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            return false
        }
        record = recorder
        running.set(true)
        thread = Thread({
            val frame = ShortArray(frameSamples)
            recorder.startRecording()
            while (running.get()) {
                var filled = 0
                while (filled < frameSamples && running.get()) {
                    val read = recorder.read(frame, filled, frameSamples - filled)
                    if (read < 0) {
                        running.set(false)
                        break
                    }
                    filled += read
                }
                if (filled == frameSamples) onFrame(frame)
            }
            runCatching { recorder.stop() }
        }, "remotepad-mic").apply { isDaemon = true }
        thread?.start()
        return true
    }

    fun stop() {
        if (!running.getAndSet(false)) return
        thread?.join(JOIN_TIMEOUT_MS)
        thread = null
        record?.release()
        record = null
    }

    companion object {
        const val SAMPLE_RATE: Int = 48_000
        const val FRAME_SAMPLES_PER_CHANNEL: Int = 480
        private const val BUFFER_FRAMES = 8
        private const val JOIN_TIMEOUT_MS = 500L
        private const val TAG = "MicrophoneCapture"
    }
}
