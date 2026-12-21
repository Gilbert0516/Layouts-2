package com.dylan.remotepad.core.live.video

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.util.Log
import android.view.Surface
import com.dylan.remotepad.core.live.output.VideoTrackConfig
import java.nio.ByteBuffer
import javax.inject.Inject

/**
 * H.264 硬體編碼器（docs/28 §7.3）：Surface 輸入、CBR、關鍵影格間隔 2 秒、不用 B 幀。
 *
 * 輸出迴圈在自己的執行緒上用同步模式 `dequeueOutputBuffer`：
 * - `BUFFER_FLAG_CODEC_CONFIG` 或 `INFO_OUTPUT_FORMAT_CHANGED` 的 csd-0／csd-1 → 解析成裸 SPS／PPS → `onConfig`
 * - 一般樣本 → 濾掉樣本內帶的參數集（[ParameterSetFilter]）→ `onSample`，Annex-B 原樣
 *
 * **時間戳**：合成器用 `eglPresentationTimeANDROID` 標 `System.nanoTime()`，Surface 輸入的編碼器
 * 把它換成微秒放在 `presentationTimeUs`，所以這裡直接用，跟音訊（同樣是 nanoTime / 1000）同一把尺。
 *
 * **不用 B 幀**：RTMP（FLV）要的是 DTS 單調、PTS＝DTS 最簡單；有 B 幀時輸出順序與顯示順序不同，
 * 而 MediaCodec 不給 DTS，sink 那邊要自己推算，很多 ingest 也直接拒收。
 */
class MediaCodecLiveVideoEncoder internal constructor(
    private val codec: MediaCodec,
    override val inputSurface: Surface,
    override val spec: VideoEncodeSpec,
    private val callback: VideoEncoderCallback,
) : LiveVideoEncoder {

    private val lock = Any()

    /** 0 = 已設定、1 = 已開始、2 = 已停止。只在 [lock] 內改。 */
    private var state = STATE_CONFIGURED

    @Volatile
    private var running = false

    private var outputThread: Thread? = null

    // 以下只在輸出執行緒上讀寫
    private var lastSps: ByteArray? = null
    private var lastPps: ByteArray? = null
    private var emittedSps: ByteArray? = null
    private var emittedPps: ByteArray? = null

    override fun start() {
        synchronized(lock) {
            if (state != STATE_CONFIGURED) return
            val startError = try {
                codec.start()
                null
            } catch (e: IllegalStateException) {
                // CodecException 也是 IllegalStateException
                e.message ?: e::class.java.simpleName
            }
            state = STATE_STARTED
            running = startError == null
            // 錯誤也從輸出執行緒報：契約說回呼都在編碼器自己的執行緒上
            outputThread = Thread({
                // 跟合成器的 GL 執行緒同級：輸出慢了 MediaCodec 的輸出佇列會滿，回頭擋住編碼
                Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY)
                if (startError != null) {
                    callback.onError("encoder start failed: $startError")
                } else {
                    drainLoop()
                }
            }, "RemotePadLiveVideoEnc").apply { start() }
        }
    }

    override fun setBitrateKbps(kbps: Int) {
        if (kbps <= 0) return
        synchronized(lock) {
            if (state != STATE_STARTED || !running) return
            runCatching {
                codec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, kbps * 1000) })
            }.onFailure { Log.w(TAG, "setBitrate failed", it) }
        }
    }

    override fun requestKeyFrame() {
        synchronized(lock) {
            if (state != STATE_STARTED || !running) return
            runCatching {
                codec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) })
            }.onFailure { Log.w(TAG, "requestKeyFrame failed", it) }
        }
    }

    override fun stop() {
        val wasStarted: Boolean
        val thread: Thread?
        synchronized(lock) {
            if (state == STATE_STOPPED) return
            wasStarted = state == STATE_STARTED
            state = STATE_STOPPED
            running = false
            thread = outputThread
            outputThread = null
        }
        // 輸出迴圈每 10ms 醒一次看 running；從回呼裡呼叫 stop 時不能等自己
        if (thread != null && thread !== Thread.currentThread()) {
            runCatching { thread.join(STOP_JOIN_MS) }
        }
        if (wasStarted) runCatching { codec.stop() }.onFailure { Log.w(TAG, "codec stop failed", it) }
        runCatching { codec.release() }
        runCatching { inputSurface.release() }
    }

    private fun drainLoop() {
        val info = MediaCodec.BufferInfo()
        val filter = ParameterSetFilter()
        val ptsGuard = PtsOrderGuard()
        try {
            while (running) {
                val index = codec.dequeueOutputBuffer(info, DEQUEUE_TIMEOUT_US)
                when {
                    index == MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
                    index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> onFormatChanged(codec.outputFormat)
                    index >= 0 -> {
                        val endOfStream = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                        try {
                            handleOutput(index, info, filter, ptsGuard)
                        } finally {
                            codec.releaseOutputBuffer(index, false)
                        }
                        if (endOfStream) break
                    }
                    // INFO_OUTPUT_BUFFERS_CHANGED：API 21 起用 getOutputBuffer(index) 就不用管
                    else -> Unit
                }
            }
        } catch (e: RuntimeException) {
            // stop() 與 dequeue 撞在一起時會丟 IllegalStateException；只有還在跑的時候才算錯。
            // sink 在 onSample 裡丟的例外也接在這裡，否則這條執行緒會無聲無息地死掉、直播停在最後一張
            if (running) {
                Log.w(TAG, "encoder output failed", e)
                running = false
                callback.onError("encoder failed: ${e.message ?: e::class.java.simpleName}")
            }
        }
    }

    private fun handleOutput(index: Int, info: MediaCodec.BufferInfo, filter: ParameterSetFilter, ptsGuard: PtsOrderGuard) {
        if (info.size <= 0) return
        val buffer = codec.getOutputBuffer(index) ?: return
        buffer.limit(info.offset + info.size)
        buffer.position(info.offset)
        if ((info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
            offerParameterSets(AnnexB.extractParameterSets(buffer))
            return
        }
        if (!ptsGuard.accept(info.presentationTimeUs)) {
            // 設定上已經壓掉 B 幀，還是出現重排：停下來回報，不要把亂序的樣本送進 FLV（docs/28 §7.3）。
            // running 先設 false，迴圈外的 catch 就不會再報第二次
            running = false
            Log.w(TAG, ERROR_REORDERED_OUTPUT)
            callback.onError(ERROR_REORDERED_OUTPUT)
            return
        }
        val keyFrame = (info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0
        val sample = filter.filter(buffer)
        // 樣本裡帶的參數集若跟之前的不一樣（改碼率後有的編碼器會換），先補一次 onConfig 再送這張
        filter.lastInBand?.let { offerParameterSets(it) }
        if (sample.remaining() <= 0) return
        callback.onSample(sample, info.presentationTimeUs, keyFrame)
    }

    private fun onFormatChanged(format: MediaFormat) {
        var sets = ParameterSets(null, null)
        format.getByteBuffer(CSD0)?.let { sets = sets.merge(AnnexB.extractParameterSets(it)) }
        format.getByteBuffer(CSD1)?.let { sets = sets.merge(AnnexB.extractParameterSets(it)) }
        offerParameterSets(sets)
    }

    /** SPS 與 PPS 湊齊、而且跟上次送出去的不一樣才呼叫 onConfig（csd 與 CODEC_CONFIG 常常各來一次）。 */
    private fun offerParameterSets(sets: ParameterSets) {
        sets.sps?.let { lastSps = it }
        sets.pps?.let { lastPps = it }
        val sps = lastSps ?: return
        val pps = lastPps ?: return
        if (emittedSps?.contentEquals(sps) == true && emittedPps?.contentEquals(pps) == true) return
        emittedSps = sps
        emittedPps = pps
        callback.onConfig(
            VideoTrackConfig(
                width = spec.size.width,
                height = spec.size.height,
                fps = spec.fps,
                sps = sps,
                pps = pps,
                // 開播時的目標碼率；自適應碼率中途改的不重發設定（publisher 只拿來寫 onMetaData）
                bitrateKbps = spec.bitrateKbps,
            ),
        )
    }

    internal companion object {
        private const val TAG = "RemotePadLiveVideoEnc"
        const val MIME = MediaFormat.MIMETYPE_VIDEO_AVC

        /**
         * 輸出的 PTS 倒退（編碼器自己開了 B 幀）時經 [VideoEncoderCallback.onError] 報的訊息，
         * 引擎可以用它跟一般的編碼器錯誤分開（例如換一台裝置的預設檔位或記進診斷）。
         */
        const val ERROR_REORDERED_OUTPUT = "encoder output reordered (B-frames)"
        private const val CSD0 = "csd-0"
        private const val CSD1 = "csd-1"
        private const val DEQUEUE_TIMEOUT_US = 10_000L
        private const val STOP_JOIN_MS = 1_000L
        private const val STATE_CONFIGURED = 0
        private const val STATE_STARTED = 1
        private const val STATE_STOPPED = 2
    }
}

/**
 * 編碼器工廠：挑硬體編碼器、設定格式、建 input surface（docs/28 §7.3、§8.1 第 5 點）。
 */
class MediaCodecLiveVideoEncoderFactory @Inject constructor() : LiveVideoEncoderFactory {

    override fun create(spec: VideoEncodeSpec, callback: VideoEncoderCallback): LiveVideoEncoder? {
        if (spec.size.width <= 0 || spec.size.height <= 0 || spec.fps <= 0 || spec.bitrateKbps <= 0) return null
        val selected = selectEncoder(spec)
        val codec = try {
            if (selected != null) {
                MediaCodec.createByCodecName(selected.name)
            } else {
                // 沒有硬體編碼器宣告支援這個規格：交給系統挑，configure 不過就回 null
                MediaCodec.createEncoderByType(MediaCodecLiveVideoEncoder.MIME)
            }
        } catch (e: Exception) {
            Log.w(TAG, "create encoder failed", e)
            return null
        }
        val codecName = runCatching { codec.name }.getOrNull()
        val capabilities = runCatching { codec.codecInfo.getCapabilitiesForType(MediaCodecLiveVideoEncoder.MIME) }.getOrNull()
        val declared = capabilities?.profileLevels.orEmpty().map { AvcFormatPlan.Declared(it.profile, it.level) }

        // 順序與理由見 AvcFormatPlan：High／Main（API 29+）或 Baseline（26–28）都配 level，
        // 宣告支援、實際 configure 卻丟例外的編碼器一路退到不指定 profile、最後是最小格式
        val attempts = AvcFormatPlan.attempts(
            sdkInt = Build.VERSION.SDK_INT,
            declared = declared,
            width = spec.size.width,
            height = spec.size.height,
            fps = spec.fps,
            bitrateKbps = spec.bitrateKbps,
        )
        var current: MediaCodec = codec
        for ((index, attempt) in attempts.withIndex()) {
            val format = buildFormat(spec, capabilities, attempt)
            try {
                current.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                val surface = current.createInputSurface()
                Log.i(
                    TAG,
                    "encoder ${current.name} ${spec.size.width}x${spec.size.height}@${spec.fps} " +
                        "using ${attempt.kind} level=0x${Integer.toHexString(attempt.level)} (attempt ${index + 1}/${attempts.size})",
                )
                return MediaCodecLiveVideoEncoder(current, surface, spec, callback)
            } catch (e: Exception) {
                Log.w(TAG, "configure failed (${attempt.kind} level=0x${Integer.toHexString(attempt.level)})", e)
                if (index == attempts.lastIndex) break
                current = resetOrRecreate(current, codecName, selected != null) ?: return null
            }
        }
        runCatching { current.release() }
        return null
    }

    /**
     * configure 失敗後要回到 Uninitialized 才能再 configure：先 `reset()`；reset 本身也失敗（codec 進了
     * Released 或 error 狀態，有的 OMX 實作會這樣）就整個放掉、用同一個名字重建。重建不了回 null。
     */
    private fun resetOrRecreate(codec: MediaCodec, name: String?, byName: Boolean): MediaCodec? {
        if (runCatching { codec.reset() }.isSuccess) return codec
        runCatching { codec.release() }
        return runCatching {
            if (byName && name != null) {
                MediaCodec.createByCodecName(name)
            } else {
                MediaCodec.createEncoderByType(MediaCodecLiveVideoEncoder.MIME)
            }
        }.onFailure { Log.w(TAG, "recreate encoder failed", it) }.getOrNull()
    }

    /**
     * 保守判斷兩路同時編碼撐不撐得住（docs/28 §8.1 第 5 點）。判斷不了一律 false，
     * 雙格式寧可不給，也不要開播後才掉幀、發燙。
     *
     * 1. 同一顆硬體要能開兩個實例（`maxSupportedInstances`）
     * 2. 兩路各自的尺寸與幀率要支援
     * 3. 合起來的 macroblock rate：API 29 起優先看 `PerformancePoint`（廠商實測的保證值）；
     *    沒有就看 `getAchievableFrameRatesFor`（CTS 量過的實際值），兩個都沒有就不判
     */
    override fun supportsConcurrent(first: VideoEncodeSpec, second: VideoEncodeSpec): Boolean {
        val firstFrame = EncoderLoad.macroblocksPerFrame(first.size.width, first.size.height)
        val secondFrame = EncoderLoad.macroblocksPerFrame(second.size.width, second.size.height)
        val larger = if (firstFrame >= secondFrame) first else second
        // 不同名字的硬體編碼器（OMX 與 c2 的別名）多半是同一顆，所以只拿負責大的那路的那一顆算總負載
        val info = selectEncoder(larger) ?: return false
        return runCatching {
            val capabilities = info.getCapabilitiesForType(MediaCodecLiveVideoEncoder.MIME)
            if (capabilities.maxSupportedInstances < 2) return false
            val video = capabilities.videoCapabilities ?: return false
            if (!video.areSizeAndRateSupported(first.size.width, first.size.height, first.fps.toDouble())) return false
            if (!video.areSizeAndRateSupported(second.size.width, second.size.height, second.fps.toDouble())) return false
            val (width, height, combinedFps) = EncoderLoad.combinedAsLargest(first, second)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val points = video.supportedPerformancePoints
                if (!points.isNullOrEmpty()) {
                    val needed = MediaCodecInfo.VideoCapabilities.PerformancePoint(width, height, combinedFps)
                    return points.any { it.covers(needed) }
                }
            }
            val achievable = runCatching { video.getAchievableFrameRatesFor(width, height) }.getOrNull() ?: return false
            achievable.upper >= combinedFps && video.areSizeAndRateSupported(width, height, combinedFps.toDouble())
        }.getOrDefault(false)
    }

    private fun buildFormat(
        spec: VideoEncodeSpec,
        capabilities: MediaCodecInfo.CodecCapabilities?,
        attempt: AvcFormatPlan.Attempt,
    ): MediaFormat = MediaFormat.createVideoFormat(MediaCodecLiveVideoEncoder.MIME, spec.size.width, spec.size.height).apply {
        setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
        setInteger(MediaFormat.KEY_BIT_RATE, spec.bitrateKbps * 1000)
        setInteger(MediaFormat.KEY_FRAME_RATE, spec.fps)
        setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, spec.keyFrameIntervalSec.coerceAtLeast(1))

        // B 幀上限連最小格式也帶：不認得的 key 編碼器會忽略，不會因為它 configure 失敗，
        // 而沒了它，API 29+ 的 c2 編碼器在不指定 profile 時可能用自己的預設 GOP（含 B 幀）
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)

        if (attempt.kind == AvcFormatPlan.Kind.MINIMAL) return@apply

        if (attempt.hasProfile) {
            // OMX 的 ACodec 讀到 profile 就要求同時有 level，兩個一定成對設（AvcFormatPlan 的 KDoc）
            setInteger(MediaFormat.KEY_PROFILE, attempt.profile)
            setInteger(MediaFormat.KEY_LEVEL, attempt.level)
        }

        // 平台都要 CBR（Twitch、YouTube 的建議設定）；編碼器不支援就退 VBR，兩個都沒宣告就不指定
        val encoder = capabilities?.encoderCapabilities
        when {
            encoder?.isBitrateModeSupported(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR) == true ->
                setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR)
            encoder?.isBitrateModeSupported(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR) == true ->
                setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)
        }

        // 0 = realtime：讓編碼器排在離線轉檔之類的工作前面（KEY_PRIORITY 是 API 23，minSdk 26 一定有）
        setInteger(MediaFormat.KEY_PRIORITY, 0)

        // 標成 BT.709 limited range：HD 畫面的慣例。不標的話有的播放器當 BT.601 解，顏色偏
        setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT709)
        setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
        setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
    }

    /**
     * 挑第一個宣告支援這個尺寸與幀率、吃 Surface 輸入的硬體 H.264 編碼器。
     * `MediaCodecList` 的順序就是系統的偏好順序（`createEncoderByType` 也是照這個挑），
     * 這裡只是多擋掉軟體編碼器與不支援規格的。
     */
    private fun selectEncoder(spec: VideoEncodeSpec): MediaCodecInfo? {
        val infos = runCatching { MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos }.getOrNull() ?: return null
        for (info in infos) {
            if (!info.isEncoder) continue
            if (info.supportedTypes.none { it.equals(MediaCodecLiveVideoEncoder.MIME, ignoreCase = true) }) continue
            if (isSoftware(info)) continue
            val capabilities = runCatching { info.getCapabilitiesForType(MediaCodecLiveVideoEncoder.MIME) }.getOrNull() ?: continue
            if (capabilities.colorFormats.none { it == MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface }) continue
            val video = capabilities.videoCapabilities ?: continue
            if (!video.areSizeAndRateSupported(spec.size.width, spec.size.height, spec.fps.toDouble())) continue
            return info
        }
        return null
    }

    private fun isSoftware(info: MediaCodecInfo): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) return info.isSoftwareOnly
        return EncoderLoad.looksLikeSoftware(info.name)
    }

    private companion object {
        const val TAG = "RemotePadLiveVideoEnc"
    }
}
