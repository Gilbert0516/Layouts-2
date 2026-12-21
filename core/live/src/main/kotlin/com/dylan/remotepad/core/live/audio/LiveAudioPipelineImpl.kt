package com.dylan.remotepad.core.live.audio

import android.os.Process
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.locks.LockSupport
import javax.inject.Inject
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 混音加 AAC（docs/28 §7.4），契約見 [LiveAudioPipeline]。
 *
 * 一條混音執行緒做完全部的事：輪詢遊戲聲 → 抖動緩衝；麥克風幀由擷取執行緒推進另一個環；
 * 每 1024 取樣（約 21.3ms）由牆上時間觸發一次混音、交給 MediaCodec、把輸出交給回呼。
 *
 * 時間軸（[AudioPtsClock]）：第一幀的 nanoTime 當錨點，之後全按累計取樣數推，混音執行緒被排程
 * 延遲了就一口氣補幀、早醒了就等，輸出永遠連續。來源（主機的時鐘）跟牆上時間漂開的部分，
 * 由抖動緩衝在來源那一側吸收：平常每次讀取多吃或少吃 1 個取樣小步收斂（[DriftController]），
 * 只有大幅偏離才補零或丟最舊的，不動輸出時間軸。
 *
 * 一個實例只能 [start] 一次；[stop] 之後不能再開。
 */
class LiveAudioPipelineImpl(private val bitrateKbps: Int = DEFAULT_BITRATE_KBPS) : LiveAudioPipeline {

    // ---- 跨執行緒的輸入 ----

    @Volatile
    private var requestedSource: PcmSource? = null

    @Volatile
    private var gameGainTarget = 1f

    @Volatile
    private var micGainTarget = 1f

    @Volatile
    private var lastMicNanos = 0L

    @Volatile
    private var running = false

    private var started = false
    private var thread: Thread? = null
    private val lifecycleLock = Any()

    // ---- 混音執行緒自己的狀態（預先配好，迴圈裡不配置） ----

    private val clock = AudioPtsClock(OUT_RATE, FRAME_SAMPLES, GAME_LATENCY_COMPENSATION_US)

    private val gameJitter = JitterBuffer(
        channels = OUT_CHANNELS,
        capacityFrames = msToFrames(GAME_RING_MS),
        primeFrames = msToFrames(GAME_PRIME_MS),
        maxFrames = msToFrames(GAME_MAX_MS),
        dropToFrames = msToFrames(GAME_PRIME_MS),
        dropOldestOnOverflow = true,
        driftBandFrames = msToFrames(DRIFT_BAND_MS),
    )

    // 麥克風的深度刻意跟遊戲聲一樣（見 MIC_PRIME_MS）
    private val micJitter = JitterBuffer(
        channels = 1,
        capacityFrames = msToFrames(MIC_RING_MS),
        primeFrames = msToFrames(MIC_PRIME_MS),
        maxFrames = msToFrames(MIC_MAX_MS),
        dropToFrames = msToFrames(MIC_PRIME_MS),
        dropOldestOnOverflow = false,
        driftBandFrames = msToFrames(DRIFT_BAND_MS),
    )

    private val resampler = StereoResampler(OUT_RATE)
    private val gameRamp = GainRamp(1f, RAMP_SAMPLES)
    private val micRamp = GainRamp(1f, RAMP_SAMPLES)
    private val limiter = StereoLimiter(OUT_RATE)
    private val gameMeter = PeakMeter()
    private val micMeter = PeakMeter()

    private var currentSource: PcmSource? = null
    private val readBuffer: ByteBuffer = ByteBuffer.allocateDirect(READ_BYTES).order(ByteOrder.LITTLE_ENDIAN)
    private val readShorts = ShortArray(READ_BYTES / 2)
    private val gameFrame = ShortArray(FRAME_SAMPLES * OUT_CHANNELS)
    private val micFrame = ShortArray(FRAME_SAMPLES)
    private val mixFloat = FloatArray(FRAME_SAMPLES * OUT_CHANNELS)
    private val mixOut = ShortArray(FRAME_SAMPLES * OUT_CHANNELS)
    private var micWasAlive = false
    private var catchUpFrames = 0L
    private val gameSink: (ShortArray, Int) -> Unit = { data, frames -> gameJitter.write(data, 0, frames) }

    override fun setGameSource(source: PcmSource?) {
        requestedSource = source
    }

    override fun pushMicFrame(frame: ShortArray) {
        // 擷取執行緒：只拷進環，不做別的
        micJitter.write(frame, 0, frame.size)
        lastMicNanos = System.nanoTime()
    }

    override fun setGains(game: Float, mic: Float) {
        gameGainTarget = game.coerceIn(0f, MAX_GAIN)
        micGainTarget = mic.coerceIn(0f, MAX_GAIN)
    }

    override fun levels(): AudioLevels = AudioLevels(game = gameMeter.level, mic = micMeter.level)

    override fun start(callback: AudioEncoderCallback) {
        synchronized(lifecycleLock) {
            if (started) return
            started = true
            running = true
            thread = Thread({ runLoop(callback) }, "remotepad-live-audio").apply { start() }
        }
    }

    override fun stop() {
        val t = synchronized(lifecycleLock) {
            running = false
            thread.also { thread = null }
        } ?: return
        LockSupport.unpark(t)
        // 引擎可能在 onError（混音執行緒上）裡直接呼叫 stop：自己 join 自己會白等到逾時
        if (t === Thread.currentThread()) return
        t.join(JOIN_TIMEOUT_MS)
        if (t.isAlive) Log.w(TAG, "Mixer thread did not finish within ${JOIN_TIMEOUT_MS}ms")
    }

    // ------------------------------------------------------------------------------------------
    // 混音執行緒
    // ------------------------------------------------------------------------------------------

    private fun runLoop(callback: AudioEncoderCallback) {
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO) }
        val encoder = AacEncoder.create(OUT_RATE, OUT_CHANNELS, bitrateKbps, clock)
        if (encoder == null) {
            running = false
            callback.onError("AAC encoder unavailable")
            return
        }
        try {
            clock.start(System.nanoTime())
            while (running) {
                pollGame()
                var due = clock.framesDue(System.nanoTime())
                if (due > 1) {
                    catchUpFrames += due - 1
                    if (due > LONG_STALL_FRAMES) Log.w(TAG, "Mixer was stalled, catching up $due frames")
                }
                while (due > 0 && running) {
                    mixFrame()
                    val pts = clock.onFrameMixed()
                    val deadline = System.nanoTime() + ENCODER_STALL_TIMEOUT_MS * 1_000_000L
                    if (!encoder.queue(mixOut, mixOut.size, pts, callback, deadline)) {
                        running = false
                        callback.onError("AAC encoder stalled")
                        break
                    }
                    due--
                    // 補幀時遊戲聲可能剛好又到了一批，順手收進來
                    if (due > 0) pollGame()
                }
                encoder.drain(callback, 0L)
                val wait = minOf(clock.nextDueNanos() - System.nanoTime(), POLL_INTERVAL_NS)
                if (wait > 0 && running) LockSupport.parkNanos(this, wait)
            }
            encoder.finish(callback)
        } catch (t: Throwable) {
            Log.e(TAG, "Mixer failed", t)
            callback.onError("Audio mixer failed: ${t.javaClass.simpleName}")
        } finally {
            encoder.release()
            Log.i(
                TAG,
                "Mixer stopped: ${clock.framesMixed} frames mixed, ${encoder.framesOut} encoded, " +
                    "catch-up $catchUpFrames, game underrun ${gameJitter.underrunFrames} / dropped ${gameJitter.droppedFrames} / " +
                    "drift -${gameJitter.driftDroppedFrames} +${gameJitter.driftInsertedFrames}, " +
                    "mic underrun ${micJitter.underrunFrames} / dropped ${micJitter.droppedFrames + micJitter.overflowDroppedFrames} / " +
                    "drift -${micJitter.driftDroppedFrames} +${micJitter.driftInsertedFrames}",
            )
        }
    }

    /** 把遊戲聲來源目前有的全部收進抖動緩衝。 */
    private fun pollGame() {
        val requested = requestedSource
        if (requested !== currentSource) {
            currentSource = requested
            gameJitter.reset()
            resampler.reset()
        }
        val source = currentSource ?: return
        // 格式每次都重看：分路在主機送格式之前是 0，主機中途也可能換
        val rate = source.sampleRate
        val channels = source.channels
        if (rate <= 0 || channels <= 0) return
        resampler.configure(rate, channels)
        repeat(MAX_READS_PER_POLL) {
            readBuffer.clear()
            val bytes = source.read(readBuffer)
            if (bytes <= 0) return
            val samples = bytes / 2
            for (i in 0 until samples) readShorts[i] = readBuffer.getShort(i * 2)
            resampler.process(readShorts, samples / channels, gameSink)
            if (bytes < READ_BYTES) return
        }
    }

    /** 混一幀到 [mixOut]：兩路各乘漸變中的增益、相加、過 limiter，順便更新音量表。 */
    private fun mixFrame() {
        gameJitter.read(gameFrame, FRAME_SAMPLES)

        val micAlive = System.nanoTime() - lastMicNanos < MIC_STALE_NS
        if (micAlive) {
            micJitter.read(micFrame, FRAME_SAMPLES)
        } else {
            // 麥克風停了：清掉殘留、回到預充，下次有新幀時從頭攢，不會先吐一段舊的
            if (micWasAlive) micJitter.reset()
            micFrame.fill(0)
        }
        micWasAlive = micAlive

        gameRamp.setTarget(gameGainTarget)
        micRamp.setTarget(micGainTarget)
        var gamePeak = 0f
        var micPeak = 0f
        for (i in 0 until FRAME_SAMPLES) {
            val g = gameRamp.next()
            val m = micRamp.next()
            val l = gameFrame[2 * i] * g * INV_SHORT
            val r = gameFrame[2 * i + 1] * g * INV_SHORT
            val v = micFrame[i] * m * INV_SHORT
            gamePeak = max(gamePeak, max(abs(l), abs(r)))
            micPeak = max(micPeak, abs(v))
            mixFloat[2 * i] = l + v
            mixFloat[2 * i + 1] = r + v
        }
        limiter.process(mixFloat, FRAME_SAMPLES)
        for (i in mixOut.indices) {
            mixOut[i] = (mixFloat[i] * Short.MAX_VALUE).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        gameMeter.update(gamePeak)
        micMeter.update(micPeak)
    }

    companion object {
        private const val TAG = "LiveAudio"

        const val DEFAULT_BITRATE_KBPS = 160
        const val OUT_RATE = 48_000
        const val OUT_CHANNELS = 2

        /** AAC-LC 一個存取單元的取樣數。 */
        const val FRAME_SAMPLES = 1024

        private const val MAX_GAIN = 2f
        private const val INV_SHORT = 1f / 32768f

        /** 增益漸變 10ms。 */
        private const val RAMP_SAMPLES = OUT_RATE / 100

        // 遊戲聲的抖動緩衝：攢到 80ms 才出聲，之後靠漂移修正把深度留在 80ms 附近（±DRIFT_BAND_MS）；
        // 超過 160ms（目標的兩倍）才硬丟回 80ms，真的乾掉才補零重新預充。
        // 主機的音訊封包在 Wi-Fi 上會一次來幾個，太淺會一直乾掉重新預充，每次都是一小段靜音。
        private const val GAME_PRIME_MS = 80
        private const val GAME_MAX_MS = 160
        private const val GAME_RING_MS = 500

        /**
         * 漂移修正的帶寬：平滑後的深度偏離目標超過 20ms 才開始每讀一次多吃或少吃 1 個取樣。
         * 比 Wi-Fi 上封包成批到達的起伏大（不然會一直在修），又遠小於硬限（80ms 的餘裕）。
         */
        private const val DRIFT_BAND_MS = 20

        /**
         * 遊戲聲在混音端平均多待了這麼久（抖動緩衝的深度），PTS 往前扣，才跟視訊（合成當下的 nanoTime）
         * 對得上（docs/28 §8.4：30 分鐘偏移不超過 80ms）。真機量完再調（§12.1 第 3 項）。
         */
        private const val GAME_LATENCY_COMPENSATION_US = GAME_PRIME_MS * 1000L

        // 麥克風本身每 10ms 一幀很穩，抖動緩衝淺一點就夠；但 PTS 是兩路混好之後才扣
        // GAME_LATENCY_COMPENSATION_US 的，麥克風若比遊戲聲少待 50ms，聲音就會比鏡頭畫面早到一截，
        // 加上鏡頭本身的延遲，嘴型對不上會很明顯。兩路待一樣久，扣同一個補償才都對。
        private const val MIC_PRIME_MS = GAME_PRIME_MS
        private const val MIC_MAX_MS = GAME_MAX_MS
        private const val MIC_RING_MS = GAME_RING_MS

        /** 超過這麼久沒有新的麥克風幀就當停了（docs/28 §7.4 第 2 點）。 */
        private const val MIC_STALE_NS = 200_000_000L

        /** 一次輪詢最多讀幾塊：混音執行緒被延遲很久之後，原生環裡可能有將近 1 秒。 */
        private const val MAX_READS_PER_POLL = 16
        private const val READ_BYTES = 16 * 1024

        /** 沒有幀要混時多久醒一次收遊戲聲：太久的話抖動緩衝一次進一大批，深度起伏大。 */
        private const val POLL_INTERVAL_NS = 5_000_000L

        /** 超過這麼多幀才算「卡住很久」，寫一行 log（約 1 秒）。 */
        private const val LONG_STALL_FRAMES = 47L

        private const val ENCODER_STALL_TIMEOUT_MS = 500L
        private const val JOIN_TIMEOUT_MS = 1_000L

        private fun msToFrames(ms: Int): Int = OUT_RATE * ms / 1000
    }
}

/** [LiveAudioPipelineFactory] 的實作；每場直播建一個新的 pipeline。 */
class LiveAudioPipelineFactoryImpl @Inject constructor() : LiveAudioPipelineFactory {
    override fun create(bitrateKbps: Int): LiveAudioPipeline = LiveAudioPipelineImpl(bitrateKbps)
}
