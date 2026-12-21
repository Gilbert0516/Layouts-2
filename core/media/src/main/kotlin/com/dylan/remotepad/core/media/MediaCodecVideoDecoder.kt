package com.dylan.remotepad.core.media

import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import com.dylan.remotepad.core.session.VideoProfile
import com.dylan.remotepad.core.session.VideoSink
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.nio.ByteBuffer

/**
 * MediaCodec 視訊解碼器，直出到 Surface。
 *
 * 解碼器挑選規則在 [DecoderSelector]（純函式、可單測），候選清單來自 [DecoderCatalog]。
 * 輸出不做多幀緩衝，取到就 release 上屏。
 *
 * [onVideoSample] 由原生執行緒呼叫，必須短、必須在返回前把資料拷走。
 *
 * @param policy 使用者的解碼器偏好與 Remote Config 的黑白名單（02 §4）
 */
class MediaCodecVideoDecoder(
    private val profile: VideoProfile,
    private val policy: DecoderPolicy = DecoderPolicy(),
) : VideoSink {

    /**
     * 要不要量測渲染耗時（02 §4 的效能疊層）。
     *
     * 預設關，而且**可以在串流中開關**：量測要在每個影格往主執行緒丟一個 frame callback，
     * 60fps 就是每秒 60 次跨執行緒往返。使用者把疊層打開時才付這個成本，不必為此重連。
     */
    @Volatile
    var measureRenderTime: Boolean = false

    private val lock = Any()

    private var codec: MediaCodec? = null
    private var surface: Surface? = null
    private var outputThread: Thread? = null
    private var released = false
    private var lastTimestampUs = 0L

    @Volatile
    private var outputRunning = false

    /**
     * 最近一次收到的參數集（H.264 的 SPS／PPS，HEVC 另加 VPS），含起始碼。
     *
     * chiaki 只在串流開頭（切 profile 時）送一次參數集，之後主機的關鍵影格開頭直接是 slice，
     * 不帶參數集。解碼器中途重建（退到背景再回來、FSR 開關、GL 失敗退回直出）後要靠這份補送，
     * 否則新解碼器永遠解不出正確畫面。
     */
    private var parameterSets: ByteArray? = null

    /** 新解碼器還沒吃到參數集：下一個樣本之前要先補送 [parameterSets]。 */
    private var configPending = false

    /**
     * 中途重建的解碼器開始等關鍵影格的時間（elapsedRealtime），0 表示沒在等。
     *
     * 等的期間 P 幀參考的是舊解碼器裡的畫面，送進新解碼器只會花屏，而且要到下一張關鍵影格才恢復，
     * 所以先丟掉，同時定期要主機重送關鍵影格。
     */
    private var keyFrameWaitStartMs = 0L
    private var lastKeyFrameRequestMs = 0L

    /**
     * 需要主機重送關鍵影格時呼叫（串流頁接到 `RemoteSession.requestIdr`）。
     *
     * 在原生的影像回呼執行緒上呼叫、不持有解碼器的鎖；chiaki 自己 FEC 失敗時也是在這條執行緒送請求。
     */
    @Volatile
    var onKeyFrameNeeded: (() -> Unit)? = null

    @Volatile
    private var framesLostTotal = 0L

    @Volatile
    private var framesDecodedTotal = 0L

    /**
     * 渲染耗時的累加器。
     *
     * 用 [java.util.concurrent.atomic.AtomicLong] 而不是 `var`：寫入端是主執行緒的 frame
     * callback，讀取端是解碼器的輸出執行緒。
     */
    private val renderSumNs = java.util.concurrent.atomic.AtomicLong()
    private val renderSamples = java.util.concurrent.atomic.AtomicLong()

    /** 量渲染耗時用的主執行緒 handler；Choreographer 只能在有 Looper 的執行緒上建立。 */
    private val mainHandler by lazy { android.os.Handler(android.os.Looper.getMainLooper()) }

    private val _decoderName = MutableStateFlow<String?>(null)

    /** 實際選中的解碼器名稱，尚未建立時為 null。 */
    val decoderName: StateFlow<String?> = _decoderName.asStateFlow()

    private val _videoSize = MutableStateFlow<VideoSize?>(null)

    /**
     * 解碼器實際輸出的畫面尺寸（已套用 crop）；還沒拿到輸出格式前為 null。
     *
     * 畫面比例要以這個為準，不能拿「我們請求的」profile 去算：主機可以給不一樣的尺寸，
     * 編碼後對齊過的寬高（例如 1088）也得靠 crop 才還原得回 1080。
     */
    val videoSize: StateFlow<VideoSize?> = _videoSize.asStateFlow()

    private val _stats = MutableStateFlow(DecoderStats())

    /** 每秒更新一次的解碼統計。 */
    val stats: StateFlow<DecoderStats> = _stats.asStateFlow()

    /**
     * 綁定輸出 Surface。已在解碼中時直接換 Surface，不重建解碼器。
     */
    fun attach(surface: Surface) {
        synchronized(lock) {
            if (released) return
            this.surface = surface
            val running = codec
            if (running != null) {
                val swapped = runCatching { running.setOutputSurface(surface) }
                    .onFailure { Log.w(TAG, "setOutputSurface failed, recreating decoder", it) }
                    .isSuccess
                if (swapped) return
                killCodecLocked()
            }
            createCodecLocked(surface)
        }
    }

    /** 解除 Surface 並關閉解碼器；之後可以再 [attach]。 */
    fun detach() {
        synchronized(lock) {
            surface = null
            killCodecLocked()
        }
    }

    /** 徹底釋放，之後不可再用。 */
    fun release() {
        synchronized(lock) {
            if (released) return
            released = true
            surface = null
            killCodecLocked()
        }
    }

    override fun onVideoSample(buffer: ByteBuffer, framesLost: Int, frameRecovered: Boolean): Boolean {
        if (framesLost > 0) framesLostTotal += framesLost
        val base = buffer.position()
        val length = buffer.remaining()
        if (length <= 0) return false

        var requestKeyFrame = false
        val accepted = synchronized(lock) {
            val prefix = NalUnits.parameterSetPrefixLength(buffer, profile.codec.isH265)
            // 解碼器不在（背景中）也要記下參數集：主機切 profile 時送的那份可能剛好落在這段期間
            if (prefix > 0) {
                parameterSets = ByteArray(prefix).also { copy ->
                    buffer.duplicate().apply { position(base) }.get(copy)
                }
            }
            val running = codec ?: return@synchronized false
            try {
                val cached = parameterSets
                val configQueued = when {
                    prefix > 0 -> queueLocked(running, buffer, base, prefix, MediaCodec.BUFFER_FLAG_CODEC_CONFIG)
                    configPending && cached != null ->
                        queueLocked(running, ByteBuffer.wrap(cached), 0, cached.size, MediaCodec.BUFFER_FLAG_CODEC_CONFIG)
                    else -> true
                }
                if (!configQueued) return@synchronized false
                configPending = false

                val remaining = length - prefix
                if (remaining <= 0) return@synchronized true
                if (keyFrameWaitStartMs != 0L) {
                    val now = SystemClock.elapsedRealtime()
                    when {
                        NalUnits.isKeyFrame(buffer, base + prefix, base + length, profile.codec.isH265) ->
                            keyFrameWaitStartMs = 0L
                        now - keyFrameWaitStartMs > KEY_FRAME_WAIT_MAX_MS -> {
                            // 認不出關鍵影格或主機一直不給：寧可先花，也不要一直黑著
                            Log.w(TAG, "no key frame after decoder restart, resuming anyway")
                            keyFrameWaitStartMs = 0L
                        }
                        else -> {
                            if (now - lastKeyFrameRequestMs >= KEY_FRAME_REQUEST_INTERVAL_MS) {
                                lastKeyFrameRequestMs = now
                                requestKeyFrame = true
                            }
                            // 回 false：chiaki 不會把這張當成參考影格，與新解碼器的實際狀態一致
                            return@synchronized false
                        }
                    }
                }
                queueLocked(running, buffer, base + prefix, remaining, 0)
            } catch (e: IllegalStateException) {
                Log.w(TAG, "decoder rejected sample", e)
                false
            }
        }
        if (requestKeyFrame) onKeyFrameNeeded?.invoke()
        return accepted
    }

    override fun onStreamStopped() {
        synchronized(lock) { killCodecLocked() }
    }

    // ---- 內部 ----

    private fun createCodecLocked(surface: Surface) {
        val mime = profile.codec.mimeType
        val choice = DecoderSelector.choose(DecoderCatalog.available(mime), policy)
        val created = try {
            if (choice != null) MediaCodec.createByCodecName(choice.name) else MediaCodec.createDecoderByType(mime)
        } catch (e: Exception) {
            Log.e(TAG, "failed to create decoder for $mime", e)
            return
        }

        val format = MediaFormat.createVideoFormat(mime, profile.width, profile.height).apply {
            setInteger(MediaFormat.KEY_WIDTH, profile.width)
            setInteger(MediaFormat.KEY_HEIGHT, profile.height)
            // 存取單元最大長度：關鍵影格可能很大，給滿一張畫面的位元組數
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, profile.width * profile.height)
            applyLowLatency(choice)
        }

        try {
            created.configure(format, surface, null, 0)
            created.start()
        } catch (e: Exception) {
            Log.e(TAG, "failed to start decoder", e)
            runCatching { created.release() }
            return
        }

        codec = created
        lastTimestampUs = 0L
        // 已經收過參數集就是中途重建：補送參數集，並在關鍵影格到之前擋掉 P 幀（見 parameterSets）。
        // 串流剛開始時還沒有參數集，照常等主機送來的第一份 header 與第一張關鍵影格。
        val restarted = parameterSets != null
        configPending = restarted
        keyFrameWaitStartMs = if (restarted) SystemClock.elapsedRealtime() else 0L
        lastKeyFrameRequestMs = 0L
        _decoderName.value = runCatching { created.name }.getOrDefault(choice?.name)
        startOutputThreadLocked(created)
    }

    private fun startOutputThreadLocked(codec: MediaCodec) {
        outputRunning = true
        val thread = Thread({ outputLoop(codec) }, "remotepad-video-output").apply { isDaemon = true }
        outputThread = thread
        thread.start()
    }

    private fun killCodecLocked() {
        val running = codec ?: return
        codec = null
        outputRunning = false

        // 關閉順序照上游：先送 EOS 讓輸出執行緒收到結束旗標，再 stop、join、release
        try {
            val index = running.dequeueInputBuffer(EOS_TIMEOUT_US)
            if (index >= 0) {
                running.queueInputBuffer(index, 0, 0, nextTimestampUs(), MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            }
        } catch (e: IllegalStateException) {
            Log.w(TAG, "could not queue EOS", e)
        }
        runCatching { running.stop() }
        outputThread?.join(JOIN_TIMEOUT_MS)
        outputThread = null
        runCatching { running.release() }

        _decoderName.value = null
        _stats.value = DecoderStats(framesLost = framesLostTotal, framesDecoded = framesDecodedTotal)
    }

    private fun queueLocked(
        codec: MediaCodec,
        source: ByteBuffer,
        offset: Int,
        length: Int,
        flags: Int,
    ): Boolean {
        var position = offset
        var remaining = length
        while (remaining > 0) {
            val index = codec.dequeueInputBuffer(INPUT_TIMEOUT_US)
            if (index < 0) return false
            val destination = codec.getInputBuffer(index) ?: return false
            destination.clear()
            val chunk = minOf(remaining, destination.remaining())
            val view = source.duplicate()
            view.position(position)
            view.limit(position + chunk)
            destination.put(view)
            codec.queueInputBuffer(index, 0, chunk, nextTimestampUs(), flags)
            position += chunk
            remaining -= chunk
        }
        return true
    }

    /** 以微秒級單調時間當 presentation timestamp，順便讓輸出端可以直接算出解碼耗時。 */
    private fun nextTimestampUs(): Long {
        val now = System.nanoTime() / 1_000L
        val timestamp = if (now <= lastTimestampUs) lastTimestampUs + 1 else now
        lastTimestampUs = timestamp
        return timestamp
    }

    private fun outputLoop(codec: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        var windowStart = SystemClock.elapsedRealtime()
        var framesInWindow = 0
        var latencySumUs = 0L
        var latencySamples = 0

        while (outputRunning) {
            val index = try {
                codec.dequeueOutputBuffer(info, OUTPUT_TIMEOUT_US)
            } catch (e: IllegalStateException) {
                break
            }

            // 輸出格式一出來就更新真實畫面尺寸（含 crop），畫面比例靠它
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                runCatching { codec.outputFormat }.getOrNull()?.let { format ->
                    readVideoSize(format)?.let { _videoSize.value = it }
                }
            }

            if (index >= 0) {
                val latencyUs = System.nanoTime() / 1_000L - info.presentationTimeUs
                try {
                    codec.releaseOutputBuffer(index, info.size != 0)
                } catch (e: IllegalStateException) {
                    break
                }
                if (info.size != 0) {
                    framesInWindow++
                    framesDecodedTotal++
                    if (measureRenderTime) scheduleRenderMeasure()
                    if (latencyUs in 0..MAX_PLAUSIBLE_LATENCY_US) {
                        latencySumUs += latencyUs
                        latencySamples++
                    }
                }
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }

            val now = SystemClock.elapsedRealtime()
            val elapsed = now - windowStart
            if (elapsed >= STATS_WINDOW_MS) {
                val renderNanos = renderSumNs.getAndSet(0L)
                val renderCount = renderSamples.getAndSet(0L)
                _stats.value = DecoderStats(
                    outputFps = (framesInWindow * 1000L / elapsed).toInt(),
                    averageDecodeMs = if (latencySamples == 0) 0.0 else latencySumUs / latencySamples / 1000.0,
                    averageRenderMs = if (renderCount == 0L) 0.0 else renderNanos.toDouble() / renderCount / 1_000_000.0,
                    framesLost = framesLostTotal,
                    framesDecoded = framesDecodedTotal,
                )
                windowStart = now
                framesInWindow = 0
                latencySumUs = 0L
                latencySamples = 0
            }
        }
    }

    /**
     * GL 路徑自己量到的 render time（02 §4）。
     *
     * 直出時 [scheduleRenderMeasure] 只能用下一個 vsync 當代理，因為 SurfaceView 沒有
     * 「渲染完成」回呼；GL 路徑是我們自己畫的，量得到真正那一段，所以由它回報進來，
     * 兩者寫進同一個統計欄位（呼叫端要確保同一時間只有一邊在寫）。
     */
    fun reportRenderTimeNanos(nanos: Long) {
        if (nanos <= 0L || nanos > MAX_PLAUSIBLE_RENDER_NS) return
        renderSumNs.addAndGet(nanos)
        renderSamples.incrementAndGet()
    }

    /**
     * 量一次「交出影格到下一個 vsync」的時間（02 §4 的渲染耗時）。
     *
     * SurfaceView 直出沒有真正的「渲染完成」回呼，所以用下一個 vsync 當代理：它包含
     * 合成器排隊與顯示掃出的等待，是使用者感受到的那一段延遲裡我們唯一量得到的一部分。
     */
    private fun scheduleRenderMeasure() {
        val releasedAt = System.nanoTime()
        mainHandler.post {
            runCatching {
                android.view.Choreographer.getInstance().postFrameCallback { frameTimeNanos ->
                    val delta = frameTimeNanos - releasedAt
                    if (delta in 0..MAX_PLAUSIBLE_RENDER_NS) {
                        renderSumNs.addAndGet(delta)
                        renderSamples.incrementAndGet()
                    }
                }
            }
        }
    }

    /**
     * 從輸出格式取出真正要顯示的尺寸。
     *
     * 四個 crop 值齊全時用 crop 區（閉區間，所以要 +1）；缺任何一個就退回 KEY_WIDTH／KEY_HEIGHT。
     */
    private fun readVideoSize(format: MediaFormat): VideoSize? {
        val width = format.optInt(MediaFormat.KEY_WIDTH) ?: return null
        val height = format.optInt(MediaFormat.KEY_HEIGHT) ?: return null
        val left = format.optInt(KEY_CROP_LEFT)
        val right = format.optInt(KEY_CROP_RIGHT)
        val top = format.optInt(KEY_CROP_TOP)
        val bottom = format.optInt(KEY_CROP_BOTTOM)
        val size = if (left != null && right != null && top != null && bottom != null && right >= left && bottom >= top) {
            VideoSize(right - left + 1, bottom - top + 1)
        } else {
            VideoSize(width, height)
        }
        return size.takeIf { it.width > 0 && it.height > 0 }
    }

    private fun MediaFormat.optInt(key: String): Int? =
        runCatching { if (containsKey(key)) getInteger(key) else null }.getOrNull()

    /**
     * 低延遲設定（02 §4）。
     *
     * API 30 起有官方的 `KEY_LOW_LATENCY`；在那之前只能設廠商私有旗標，而那些 key 對不認得
     * 它們的編解碼器是無害的（會被忽略）。
     */
    private fun MediaFormat.applyLowLatency(choice: DecoderInfo?) {
        if (choice == null || !choice.lowLatency) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
        } else {
            VendorLowLatencyFlags.forDevice(choice.name, Build.VERSION.SDK_INT).forEach { key ->
                setInteger(key, 1)
            }
        }
    }

    private companion object {
        const val TAG = "RemotePadDecoder"
        const val INPUT_TIMEOUT_US = 10_000L
        const val OUTPUT_TIMEOUT_US = 10_000L

        // MediaFormat 的 crop key 到 API 33 才有公開常數，這裡用字串以相容舊版
        const val KEY_CROP_LEFT = "crop-left"
        const val KEY_CROP_RIGHT = "crop-right"
        const val KEY_CROP_TOP = "crop-top"
        const val KEY_CROP_BOTTOM = "crop-bottom"
        const val EOS_TIMEOUT_US = 1_000L
        const val JOIN_TIMEOUT_MS = 1_000L
        const val STATS_WINDOW_MS = 1_000L
        const val MAX_PLAUSIBLE_LATENCY_US = 2_000_000L

        /** 重建後等關鍵影格的上限；超過就放行，交給後續關鍵影格自然恢復。 */
        const val KEY_FRAME_WAIT_MAX_MS = 3_000L

        /** 等關鍵影格期間重送請求的間隔：UDP 請求可能掉，主機也可能忽略太密的請求。 */
        const val KEY_FRAME_REQUEST_INTERVAL_MS = 500L

        /** 超過一個影格週期太多的量測值不是渲染耗時，是排隊或暫停，丟掉不要污染平均。 */
        const val MAX_PLAUSIBLE_RENDER_NS = 100_000_000L
    }
}
