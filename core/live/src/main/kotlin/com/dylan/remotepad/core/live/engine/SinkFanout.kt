package com.dylan.remotepad.core.live.engine

import com.dylan.remotepad.core.live.output.AudioTrackConfig
import com.dylan.remotepad.core.live.output.MediaSink
import com.dylan.remotepad.core.live.output.VideoTrackConfig
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

/**
 * 一張畫布的編碼輸出分給多個 sink（publisher、錄影、回放，docs/28 §7.6）。
 *
 * 熱路徑：視訊在編碼器執行緒、音訊在混音執行緒上直接呼叫進來，不經引擎執行緒。所以
 * - sink 清單用 [CopyOnWriteArrayList]：引擎執行緒增刪（重連換 publisher）時不擋發送端；
 * - 每個 sink 各自 try/catch，任何一個丟例外都不能讓其他 sink 少收一幀；
 * - 每餵完一個 sink 就把 `data` 的 position／limit 還原：sink 讀資料會推進 position，
 *   不還原的話下一個 sink 收到的是空 buffer。不用 `duplicate()` 是因為 60 fps × 三個 sink
 *   每秒會多出幾百個暫時物件。
 *
 * 中途加入的 sink（重連後的新 publisher、中途打開的回放）收不到開頭那一次參數集，所以這裡留著
 * 最近一份，[add] 時先補給它。sink 自己會等到兩軌設定都到、再從關鍵影格開始寫（MediaSink 的約定），
 * 引擎加完 sink 會再向編碼器要一張關鍵影格。
 */
internal class SinkFanout(
    private val onSinkError: (sink: MediaSink, error: Exception) -> Unit = { _, _ -> },
) : MediaSink {

    private val sinks = CopyOnWriteArrayList<MediaSink>()

    /** 設定與加入 sink 互斥：避免「新 sink 剛補完舊設定，新設定就從另一條執行緒進來而漏掉」。 */
    private val configLock = Any()
    private var videoConfig: VideoTrackConfig? = null
    private var audioConfig: AudioTrackConfig? = null

    /** 累計編碼輸出（統計與總結頁用）：視訊與音訊位元組、視訊幀數。 */
    val videoBytes = AtomicLong()
    val audioBytes = AtomicLong()
    val videoFrames = AtomicLong()

    val hasVideoConfig: Boolean get() = synchronized(configLock) { videoConfig != null }

    fun add(sink: MediaSink) {
        synchronized(configLock) {
            videoConfig?.let { config -> guard(sink) { sink.onVideoConfig(config) } }
            audioConfig?.let { config -> guard(sink) { sink.onAudioConfig(config) } }
            sinks.addIfAbsent(sink)
        }
    }

    fun remove(sink: MediaSink) {
        sinks.remove(sink)
    }

    /** 拿掉全部 sink 並回傳它們（結束時先斷資料、再逐一收尾）。 */
    fun clear(): List<MediaSink> {
        val snapshot = sinks.toList()
        sinks.clear()
        return snapshot
    }

    override fun onVideoConfig(config: VideoTrackConfig) {
        synchronized(configLock) {
            videoConfig = config
            for (sink in sinks) guard(sink) { sink.onVideoConfig(config) }
        }
    }

    override fun onAudioConfig(config: AudioTrackConfig) {
        synchronized(configLock) {
            audioConfig = config
            for (sink in sinks) guard(sink) { sink.onAudioConfig(config) }
        }
    }

    override fun onVideoSample(data: ByteBuffer, ptsUs: Long, keyFrame: Boolean) {
        val position = data.position()
        val limit = data.limit()
        videoBytes.addAndGet((limit - position).toLong())
        videoFrames.incrementAndGet()
        for (sink in sinks) {
            try {
                sink.onVideoSample(data, ptsUs, keyFrame)
            } catch (t: Exception) {
                onSinkError(sink, t)
            } finally {
                data.limit(limit)
                data.position(position)
            }
        }
    }

    override fun onAudioSample(data: ByteBuffer, ptsUs: Long) {
        val position = data.position()
        val limit = data.limit()
        audioBytes.addAndGet((limit - position).toLong())
        for (sink in sinks) {
            try {
                sink.onAudioSample(data, ptsUs)
            } catch (t: Exception) {
                onSinkError(sink, t)
            } finally {
                data.limit(limit)
                data.position(position)
            }
        }
    }

    private inline fun guard(sink: MediaSink, block: () -> Unit) {
        try {
            block()
        } catch (t: Exception) {
            onSinkError(sink, t)
        }
    }
}
