package com.dylan.remotepad.core.live.audio

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max

/**
 * 混音用的小零件（docs/28 §7.4 第 3 點）。都不依賴 Android，混音執行緒上用、JVM 上測。
 * 熱路徑每秒跑 48000 次，所以都是預先配好的欄位、不在 process 裡配置記憶體。
 */

/**
 * 增益的線性漸變。目標一變就在 [rampSamples] 個取樣內走過去：直接跳會在波形上切出一個台階，
 * 聽起來就是「啪」一聲（尤其是從 0 拉起來或拉到 0 的靜音開關）。
 */
internal class GainRamp(initial: Float, private val rampSamples: Int) {

    init {
        require(rampSamples > 0)
    }

    var current: Float = initial
        private set

    var target: Float = initial
        private set

    private var step = 0f
    private var remaining = 0

    /** 換目標；跟現在的目標一樣就不動（正在走的漸變照走）。 */
    fun setTarget(value: Float) {
        if (value == target) return
        target = value
        remaining = rampSamples
        step = (target - current) / rampSamples
    }

    /** 下一個取樣該乘的增益。 */
    fun next(): Float {
        if (remaining > 0) {
            remaining--
            current = if (remaining == 0) target else current + step
        }
        return current
    }
}

/**
 * 立體聲 limiter：峰值超過 [threshold] 時立刻把增益壓到剛好不超過（attack 即時，所以輸出絕不會超過
 * [threshold]），之後依 [releaseMs] 慢慢放回 1。兩個聲道共用同一個增益，聲像不會飄。
 *
 * 跟硬切（coerceIn）的差別：硬切會把波峰削平，產生一串高次諧波，就是直播常聽到的「破音」；
 * 這裡整段一起壓，波形形狀不變，只是變小聲。
 */
internal class StereoLimiter(
    sampleRate: Int,
    val threshold: Float = DEFAULT_THRESHOLD,
    releaseMs: Float = DEFAULT_RELEASE_MS,
) {
    private val releaseCoef: Float = (1.0 - exp(-1.0 / (releaseMs / 1000.0 * sampleRate))).toFloat()

    /** 目前的增益（1 表示沒在壓）。 */
    var gain: Float = 1f
        private set

    /** 就地處理 [frames] 幀聲道交錯的 float（滿刻度是 ±1）。 */
    fun process(buf: FloatArray, frames: Int) {
        var g = gain
        for (i in 0 until frames) {
            val l = buf[2 * i]
            val r = buf[2 * i + 1]
            val peak = max(abs(l), abs(r))
            val required = if (peak > threshold) threshold / peak else 1f
            g += (1f - g) * releaseCoef
            if (g > required) g = required
            buf[2 * i] = l * g
            buf[2 * i + 1] = r * g
        }
        gain = g
    }

    companion object {
        /** -1 dBFS：留一點空間給 AAC 編碼後的重建誤差（解碼後的波峰會比輸入略高）。 */
        const val DEFAULT_THRESHOLD: Float = 0.891f
        const val DEFAULT_RELEASE_MS: Float = 150f
    }
}

/**
 * 給音量表的峰值：每幀取最大值，沒新峰值時按 [decayPerFrame] 往下掉，指針才不會一閃就沒。
 * 寫在混音執行緒、讀在 UI，[level] 是 volatile。
 */
internal class PeakMeter(private val decayPerFrame: Float = DEFAULT_DECAY) {

    @Volatile
    var level: Float = 0f
        private set

    fun update(framePeak: Float) {
        val decayed = level * decayPerFrame
        level = max(decayed, framePeak.coerceIn(0f, 1f))
    }

    fun reset() {
        level = 0f
    }

    companion object {
        /** 每幀約 21ms，0.85 大約 300ms 掉到一成。 */
        const val DEFAULT_DECAY: Float = 0.85f
    }
}

/**
 * 任意聲道數、任意取樣率的 PCM16 → [outRate] 立體聲（docs/28 §7.4：預期是 48 kHz 立體聲，但不寫死）。
 *
 * - 聲道：單聲道攤成左右相同；兩聲道以上只取前兩個（主機只會送立體聲，這是保底）。
 * - 取樣率：一樣就直接拷；不一樣用線性內插。音質不是最好，但主機不會走到這條路，夠用就好。
 *   內插的狀態（上一個取樣與小數位置）跨呼叫保留，切塊不會在接縫處多一個或少一個取樣。
 *
 * 輸出每攢滿一塊就交給 sink；sink 收到的陣列之後會被重用。
 */
internal class StereoResampler(private val outRate: Int, chunkFrames: Int = 512) {

    private val out = ShortArray(chunkFrames * 2)
    private val outCapacityFrames = chunkFrames
    private var outFrames = 0

    var inRate: Int = 0
        private set
    var inChannels: Int = 0
        private set

    private var step = 1.0
    private var pos = 0.0
    private var havePrev = false
    private var prevL = 0
    private var prevR = 0

    /** 換來源格式；跟現在一樣就不動。換了就丟掉內插狀態。 */
    fun configure(rate: Int, channels: Int) {
        require(rate > 0 && channels > 0)
        if (rate == inRate && channels == inChannels) return
        inRate = rate
        inChannels = channels
        step = rate.toDouble() / outRate
        reset()
    }

    fun reset() {
        pos = 0.0
        havePrev = false
        prevL = 0
        prevR = 0
        outFrames = 0
    }

    /**
     * 處理 [frames] 幀（[src] 從 0 起、聲道交錯、[inChannels] 個聲道），輸出交給 [sink]（陣列、幀數）。
     * 回傳時手上不留未交出的輸出。
     */
    fun process(src: ShortArray, frames: Int, sink: (ShortArray, Int) -> Unit) {
        check(inRate > 0) { "configure() first" }
        val ch = inChannels
        if (inRate == outRate) {
            for (i in 0 until frames) {
                val l = src[i * ch]
                val r = if (ch >= 2) src[i * ch + 1] else l
                emit(l.toInt(), r.toInt(), sink)
            }
        } else {
            for (i in 0 until frames) {
                val curL = src[i * ch].toInt()
                val curR = if (ch >= 2) src[i * ch + 1].toInt() else curL
                if (!havePrev) {
                    prevL = curL
                    prevR = curR
                    havePrev = true
                    continue
                }
                // pos 是從 prev 量起的小數位置（單位：輸入取樣）；落在 [prev, cur) 的輸出點都在這一段產生
                while (pos < 1.0) {
                    val l = prevL + (curL - prevL) * pos
                    val r = prevR + (curR - prevR) * pos
                    emit(l.toInt(), r.toInt(), sink)
                    pos += step
                }
                pos -= 1.0
                prevL = curL
                prevR = curR
            }
        }
        flush(sink)
    }

    private fun emit(l: Int, r: Int, sink: (ShortArray, Int) -> Unit) {
        out[outFrames * 2] = l.toShort()
        out[outFrames * 2 + 1] = r.toShort()
        outFrames++
        if (outFrames == outCapacityFrames) flush(sink)
    }

    private fun flush(sink: (ShortArray, Int) -> Unit) {
        if (outFrames == 0) return
        sink(out, outFrames)
        outFrames = 0
    }
}

/**
 * 音訊的時間軸（docs/28 §7.4 第 4 點）。
 *
 * 錨點是第一幀開始時的 `System.nanoTime()`。第 k 幀涵蓋 `[anchor + k·D, anchor + (k+1)·D)`，
 * 在這段時間過完（`anchor + (k+1)·D`）才該混出來；輸出的取樣數因此永遠跟著牆上時間走：
 * 混音執行緒被延遲了就一口氣補幾幀（落後就補），提早醒就等（超前就等），時間軸不會斷也不會擠。
 *
 * PTS 全部由幀序號推算，不看實際混出來的時刻，所以排程抖動不會進到時間戳。
 *
 * @param latencyCompensationUs 混音端刻意加的延遲（遊戲聲的抖動緩衝深度）。第 k 幀的內容其實是
 *   大約這麼久之前到的，PTS 往前扣這麼多，才跟視訊（合成當下的 nanoTime）對得上。
 */
internal class AudioPtsClock(
    val sampleRate: Int,
    val frameSamples: Int,
    private val latencyCompensationUs: Long = 0L,
) {
    var anchorNanos: Long = 0L
        private set

    var started: Boolean = false
        private set

    /** 已經混出去（交給編碼器）的幀數。 */
    var framesMixed: Long = 0L
        private set

    fun start(nowNanos: Long) {
        anchorNanos = nowNanos
        framesMixed = 0L
        started = true
    }

    /** 到 [nowNanos] 為止該混而還沒混的幀數（0 表示還不用）。 */
    fun framesDue(nowNanos: Long): Long {
        if (!started) return 0L
        val elapsed = nowNanos - anchorNanos
        if (elapsed <= 0L) return 0L
        val completed = samplesForNanos(elapsed) / frameSamples
        return (completed - framesMixed).coerceAtLeast(0L)
    }

    /** 下一幀該混出來的時刻。 */
    fun nextDueNanos(): Long = anchorNanos + nanosForSamples((framesMixed + 1) * frameSamples)

    /** 記下又混了一幀，回傳這一幀的輸入 PTS（給 MediaCodec 的 queueInputBuffer）。 */
    fun onFrameMixed(): Long {
        val pts = inputPtsUs(framesMixed)
        framesMixed++
        return pts
    }

    /** 第 [frameIndex] 幀的輸入 PTS（微秒，nanoTime/1000 的時間軸）。 */
    fun inputPtsUs(frameIndex: Long): Long =
        anchorNanos / 1000L - latencyCompensationUs + usForSamples(frameIndex * frameSamples)

    /**
     * 編碼器第 [outputIndex] 個輸出幀（不含 codec config）的 PTS。
     *
     * AAC 每個存取單元固定 [frameSamples] 個取樣，所以輸出幀 j 對應輸入時間軸上第
     * `j·frameSamples - primingSamples` 個取樣：編碼器前面會先吐出 [primingSamples] 個取樣的
     * priming（延遲），不扣掉的話整條音軌會比畫面晚這麼多。
     */
    fun outputPtsUs(outputIndex: Long, primingSamples: Int): Long =
        inputPtsUs(0) + usForSamples(outputIndex * frameSamples - primingSamples)

    /** 一幀多長（微秒，取整）。只給需要估一個值的地方用，PTS 本身不累加它。 */
    val frameDurationUs: Long get() = usForSamples(frameSamples.toLong())

    // 拆成整數秒與餘數再乘，跑幾十個小時也不會溢位，也沒有浮點累積誤差
    private fun usForSamples(samples: Long): Long {
        val s = samples / sampleRate
        val rem = samples % sampleRate
        return s * 1_000_000L + rem * 1_000_000L / sampleRate
    }

    private fun nanosForSamples(samples: Long): Long {
        val s = samples / sampleRate
        val rem = samples % sampleRate
        return s * 1_000_000_000L + rem * 1_000_000_000L / sampleRate
    }

    private fun samplesForNanos(nanos: Long): Long {
        val s = nanos / 1_000_000_000L
        val rem = nanos % 1_000_000_000L
        return s * sampleRate + rem * sampleRate / 1_000_000_000L
    }
}
