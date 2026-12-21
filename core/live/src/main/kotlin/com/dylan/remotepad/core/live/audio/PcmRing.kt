package com.dylan.remotepad.core.live.audio

/**
 * 單寫單讀的 PCM16 環形緩衝（以 short 為單位）。
 *
 * 跟原生 `ring_buffer.hpp` 同一個約定：write 游標只有生產者動、read 游標只有消費者動，
 * 兩個游標各自 volatile，不拿鎖。麥克風那一路生產者是擷取執行緒、消費者是混音執行緒；
 * 遊戲聲那一路兩端都在混音執行緒上。
 */
internal class ShortRing(val capacity: Int) {

    init {
        require(capacity > 0) { "capacity must be positive" }
    }

    private val buffer = ShortArray(capacity)

    @Volatile
    private var writePos = 0L

    @Volatile
    private var readPos = 0L

    /** 目前可以讀的 short 數。 */
    fun available(): Int = (writePos - readPos).toInt()

    /** 目前還寫得下的 short 數。 */
    fun space(): Int = capacity - available()

    /** 生產者：最多寫 [len] 個，空間不夠只寫得下的部分。回傳實際寫入數。 */
    fun write(src: ShortArray, offset: Int, len: Int): Int {
        val w = writePos
        val n = minOf(len, capacity - (w - readPos).toInt())
        if (n <= 0) return 0
        val o = (w % capacity).toInt()
        val first = minOf(n, capacity - o)
        System.arraycopy(src, offset, buffer, o, first)
        if (n > first) System.arraycopy(src, offset + first, buffer, 0, n - first)
        writePos = w + n
        return n
    }

    /** 消費者：最多讀 [len] 個到 [dst]。回傳實際讀出數。 */
    fun read(dst: ShortArray, offset: Int, len: Int): Int {
        val r = readPos
        val n = minOf(len, (writePos - r).toInt())
        if (n <= 0) return 0
        val o = (r % capacity).toInt()
        val first = minOf(n, capacity - o)
        System.arraycopy(buffer, o, dst, offset, first)
        if (n > first) System.arraycopy(buffer, 0, dst, offset + first, n - first)
        readPos = r + n
        return n
    }

    /** 消費者：丟掉最舊的 [len] 個（不夠就全丟）。回傳實際丟掉數。 */
    fun skip(len: Int): Int {
        val r = readPos
        val n = minOf(len, (writePos - r).toInt())
        if (n <= 0) return 0
        readPos = r + n
        return n
    }

    /** 消費者：清空。 */
    fun clear() {
        skip(available())
    }
}

/**
 * 時鐘漂移的小步修正（docs/28 第四輪 F1 第 8 點），純邏輯、混音執行緒上用。
 *
 * 主機與手機各用自己的晶振，差幾十 ppm 是常態：100ppm 在 48kHz 是每秒多（或少）4.8 個取樣，
 * 抖動緩衝的深度就這樣慢慢長上去或乾掉。原本只靠硬限：長到上限一次丟 80ms、乾了補 80ms 靜音，
 * 大約每十幾分鐘就聽得到一次「跳一下」或「斷一下」，而且深度在兩個極端之間漂的時候影音同步也跟著漂。
 *
 * 這裡看平滑過的深度（每次讀取前的深度取 EMA，濾掉封包成批到達造成的起伏）：偏離 [targetFrames]
 * 超過 [bandFrames] 就開始修，每次讀取多吃或少吃 1 幀（1024 幀一讀時約 977ppm，遠大於實際漂移，
 * 所以追得上），修回 [settleFrames] 以內才停（遲滯，免得在帶寬邊緣每讀一次就切換一次）。
 * 每 1024 個取樣才動 1 個、而且是在拼接點取兩個取樣的平均，聽不出來。
 */
internal class DriftController(
    val targetFrames: Int,
    val bandFrames: Int,
    val settleFrames: Int = bandFrames / 4,
    private val smoothing: Double = DEFAULT_SMOOTHING,
) {
    init {
        require(bandFrames > 0 && settleFrames in 0 until bandFrames)
        require(smoothing > 0.0 && smoothing <= 1.0)
    }

    private var average = Double.NaN

    /** 目前的方向：1 多吃一幀（太深）、-1 少吃一幀（太淺）、0 不動。 */
    var direction: Int = 0
        private set

    /** 平滑後的深度（幀）；還沒有樣本時是 NaN。 */
    val averageFrames: Double get() = average

    /** 深度被硬改過（預充完成、硬丟）之後呼叫：平均從新的深度重新起算。 */
    fun reset(depthFrames: Int) {
        average = depthFrames.toDouble()
        direction = 0
    }

    /** 每次讀取前呼叫，[depthFrames] 是讀取前的深度。回傳這次要多吃（1）、少吃（-1）一幀，或不動（0）。 */
    fun update(depthFrames: Int): Int {
        average = if (average.isNaN()) depthFrames.toDouble() else average + (depthFrames - average) * smoothing
        val error = average - targetFrames
        direction = when (direction) {
            0 -> when {
                error > bandFrames -> 1
                error < -bandFrames -> -1
                else -> 0
            }
            1 -> if (error <= settleFrames) 0 else 1
            else -> if (error >= -settleFrames) 0 else -1
        }
        return direction
    }

    companion object {
        /** 每讀一次（約 21ms）往新值靠 1/64：時間常數約 1.4 秒，蓋得過 Wi-Fi 上封包成批到達的起伏。 */
        const val DEFAULT_SMOOTHING = 1.0 / 64
    }
}

/**
 * 一路來源的抖動緩衝（docs/28 §7.4）：吸收來源到達時間的抖動，並在來源跟牆上時間漂開時
 * 小步修正或（大幅偏離時）補零、丟最舊的取樣，讓混音端每一拍都拿得到整幀。
 *
 * - **預充**：空了之後先攢到 [primeFrames] 才開始出聲，不然稀疏到達的來源會被切成碎片。
 *   預充期間與不夠的部分都補零。
 * - **漂移**（[driftBandFrames] > 0 時）：見 [DriftController]，目標深度是 [primeFrames]。
 *   平常靠它把深度留在目標附近，下面兩條硬限只留給真的大幅偏離（Wi-Fi 一次倒進來一大批、來源斷了）。
 * - **太深**：超過 [maxFrames] 就丟最舊的，收回到 [dropToFrames]，延遲才不會一路長上去。
 * - **滿了**：[dropOldestOnOverflow] 為 true 時（生產與消費同一條執行緒，遊戲聲）丟最舊的騰位置；
 *   false 時（跨執行緒，麥克風）只能丟這次寫不下的新資料，因為 read 游標不是生產者能動的。
 *   漂移修正只動 read 那一側（多讀或少讀），跨執行緒模式也能用。
 *
 * 單位是「幀」（每幀 [channels] 個 short）。寫入與讀出都以整幀為單位，聲道不會錯位。
 */
internal class JitterBuffer(
    val channels: Int,
    capacityFrames: Int,
    val primeFrames: Int,
    val maxFrames: Int,
    val dropToFrames: Int,
    private val dropOldestOnOverflow: Boolean,
    driftBandFrames: Int = 0,
) {
    init {
        require(channels > 0)
        require(dropToFrames in primeFrames..maxFrames) { "need prime <= dropTo <= max" }
        require(maxFrames < capacityFrames) { "max depth must leave room in the ring" }
        require(driftBandFrames >= 0)
    }

    private val ring = ShortRing(capacityFrames * channels)

    private var primed = false

    private val drift: DriftController? =
        if (driftBandFrames > 0) DriftController(targetFrames = primeFrames, bandFrames = driftBandFrames) else null

    /** 拼接用的暫存（讀 frames±1 幀再拼成 frames 幀）；第一次用到才配，之後重用。 */
    private var scratch = ShortArray(0)

    /** 漂移修正多吃掉的幀數（來源比牆上時間快）。 */
    var driftDroppedFrames: Long = 0L
        private set

    /** 漂移修正補出來的幀數（來源比牆上時間慢）。 */
    var driftInsertedFrames: Long = 0L
        private set

    /** 補零的幀數（含預充），消費者累加。 */
    var underrunFrames: Long = 0L
        private set

    /** 因為太深或滿了而被丟掉的幀數。消費端與生產端各記各的，見 [overflowDroppedFrames]。 */
    var droppedFrames: Long = 0L
        private set

    /** 跨執行緒模式下，生產者寫不下而丟掉的幀數。 */
    @Volatile
    var overflowDroppedFrames: Long = 0L
        private set

    /** 目前的深度（幀）。 */
    fun depthFrames(): Int = ring.available() / channels

    val isPrimed: Boolean get() = primed

    /** 生產者：寫入 [frames] 幀（[src] 從 [offset] 起、聲道交錯）。 */
    fun write(src: ShortArray, offset: Int, frames: Int) {
        if (frames <= 0) return
        var start = offset
        var count = frames
        val capacityFrames = ring.capacity / channels
        if (count > capacityFrames) {
            // 一次來的比整個環還多：只留最新的那一段
            val skip = count - capacityFrames
            start += skip * channels
            if (dropOldestOnOverflow) droppedFrames += skip else overflowDroppedFrames += skip
            count = capacityFrames
        }
        val spaceFrames = ring.space() / channels
        if (count > spaceFrames) {
            if (dropOldestOnOverflow) {
                val need = count - spaceFrames
                ring.skip(need * channels)
                droppedFrames += need
            } else {
                overflowDroppedFrames += (count - spaceFrames)
                count = spaceFrames
            }
        }
        if (count > 0) ring.write(src, start, count * channels)
    }

    /**
     * 消費者：讀 [frames] 幀到 [dst]（從 0 起）。不夠的部分補零。
     * 回傳輸出裡真的是來源內容的幀數（其餘是補的零；漂移修正拼接出來的那一幀算來源內容）。
     */
    fun read(dst: ShortArray, frames: Int): Int {
        val depth = depthFrames()
        if (depth > maxFrames) {
            val drop = depth - dropToFrames
            ring.skip(drop * channels)
            droppedFrames += drop
            drift?.reset(depthFrames())
        }
        if (!primed) {
            if (depthFrames() >= primeFrames) {
                primed = true
                drift?.reset(depthFrames())
            } else {
                dst.fill(0, 0, frames * channels)
                underrunFrames += frames
                return 0
            }
        }
        val adjust = drift?.update(depthFrames()) ?: 0
        // 拼接點要前後各有取樣，太短的讀取不修（實際上每次都是 1024 幀）
        if (adjust > 0 && frames >= MIN_SPLICE_FRAMES && depthFrames() >= frames + 1) {
            readDroppingOne(dst, frames)
            driftDroppedFrames++
            return frames
        }
        if (adjust < 0 && frames >= MIN_SPLICE_FRAMES && depthFrames() >= frames - 1) {
            readInsertingOne(dst, frames)
            driftInsertedFrames++
            return frames
        }
        val got = ring.read(dst, 0, frames * channels) / channels
        if (got < frames) {
            dst.fill(0, got * channels, frames * channels)
            underrunFrames += (frames - got)
            // 乾了：回到預充，等攢夠再出聲，不要一幀有一幀沒有
            primed = false
        }
        return got
    }

    /** 消費者：清空並回到預充。 */
    fun reset() {
        ring.clear()
        primed = false
    }

    /** 讀 frames+1 幀、在中間把相鄰兩幀併成一幀（取平均），輸出 frames 幀。 */
    private fun readDroppingOne(dst: ShortArray, frames: Int) {
        val src = scratchFor(frames + 1)
        ring.read(src, 0, (frames + 1) * channels)
        val m = frames / 2
        val ch = channels
        System.arraycopy(src, 0, dst, 0, m * ch)
        for (c in 0 until ch) dst[m * ch + c] = average(src[m * ch + c], src[(m + 1) * ch + c])
        System.arraycopy(src, (m + 2) * ch, dst, (m + 1) * ch, (frames - m - 1) * ch)
    }

    /** 讀 frames-1 幀、在中間兩幀之間插入它們的平均，輸出 frames 幀。 */
    private fun readInsertingOne(dst: ShortArray, frames: Int) {
        val src = scratchFor(frames - 1)
        ring.read(src, 0, (frames - 1) * channels)
        val m = frames / 2
        val ch = channels
        System.arraycopy(src, 0, dst, 0, (m + 1) * ch)
        for (c in 0 until ch) dst[(m + 1) * ch + c] = average(src[m * ch + c], src[(m + 1) * ch + c])
        System.arraycopy(src, (m + 1) * ch, dst, (m + 2) * ch, (frames - m - 2) * ch)
    }

    private fun scratchFor(frames: Int): ShortArray {
        val need = frames * channels
        if (scratch.size < need) scratch = ShortArray(need)
        return scratch
    }

    private fun average(a: Short, b: Short): Short = ((a.toInt() + b.toInt()) shr 1).toShort()

    private companion object {
        // 插入時拼接點後面還要有一幀：frames/2 + 1 <= frames - 2
        const val MIN_SPLICE_FRAMES = 6
    }
}
