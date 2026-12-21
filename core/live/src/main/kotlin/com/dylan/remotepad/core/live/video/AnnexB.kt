package com.dylan.remotepad.core.live.video

import java.nio.ByteBuffer

/**
 * H.264 Annex-B 位元流的走訪工具（docs/28 §7.3）。不依賴 Android，只用絕對索引讀 [ByteBuffer]，
 * 不動呼叫端的 position／limit。
 *
 * 起始碼認 `00 00 01` 與 `00 00 00 01` 兩種。NAL 尾端的 0x00 一律算補零（trailing_zero_8bits）：
 * 合法 NAL 的最後一個位元組不會是 0（rbsp_trailing_bits 保證、cabac_zero_word 經防競爭後結尾是 03），
 * 所以把它們剝掉不會吃到內容。
 */
internal object AnnexB {

    const val NAL_SLICE = 1
    const val NAL_IDR = 5
    const val NAL_SPS = 7
    const val NAL_PPS = 8

    fun nalType(header: Byte): Int = header.toInt() and 0x1F

    /** VCL（影像資料）NAL：1 到 5。參數集照規範只會出現在一個存取單元的第一個 VCL 之前。 */
    fun isVcl(type: Int): Boolean = type in 1..5

    /**
     * 在 [from, end) 裡找 `00 00 01`，回傳第一個 00 的索引；找不到回 -1。
     *
     * 一次跳三格的找法：位置 i+2 的值大於 1 時，起始碼不可能從 i、i+1、i+2 開始。
     * 熱路徑只走到第一個 VCL 為止，所以就算整張關鍵影格很大也只掃開頭幾十個位元組。
     */
    fun findStartCode(buf: ByteBuffer, from: Int, end: Int): Int {
        var i = from
        while (i + 2 < end) {
            val third = buf.get(i + 2).toInt() and 0xFF
            when {
                third > 1 -> i += 3
                third == 1 -> {
                    if (buf.get(i).toInt() == 0 && buf.get(i + 1).toInt() == 0) return i
                    i += 3
                }
                else -> i += 1
            }
        }
        return -1
    }

    /**
     * 依序走訪 position..limit 內的每一個 NAL。
     *
     * visitor 的四個參數：
     * - `regionStart`：這個 NAL 起始碼的第一個位元組（四位元組起始碼就是多出來的那個 00）
     * - `payloadStart`／`payloadEnd`：NAL 本體（含 NAL header，不含起始碼與尾端補零）
     * - `regionEnd`：下一個 NAL 的 regionStart，或 limit
     *
     * 回傳 false 就停。第一個起始碼之前若有雜訊不會被走訪到，要的話看第一次回呼的 regionStart。
     */
    inline fun forEachNal(
        buf: ByteBuffer,
        visitor: (regionStart: Int, payloadStart: Int, payloadEnd: Int, regionEnd: Int) -> Boolean,
    ) {
        val begin = buf.position()
        val end = buf.limit()
        var startCode = findStartCode(buf, begin, end)
        var regionStart = if (startCode > begin && buf.get(startCode - 1).toInt() == 0) startCode - 1 else startCode
        while (startCode >= 0) {
            val payloadStart = startCode + 3
            val next = findStartCode(buf, payloadStart, end)
            val nextRegionStart = when {
                next < 0 -> end
                next > payloadStart && buf.get(next - 1).toInt() == 0 -> next - 1
                else -> next
            }
            var payloadEnd = if (next < 0) end else next
            while (payloadEnd > payloadStart && buf.get(payloadEnd - 1).toInt() == 0) payloadEnd--
            if (!visitor(regionStart, payloadStart, payloadEnd, nextRegionStart)) return
            startCode = next
            regionStart = nextRegionStart
        }
    }

    /**
     * 從 csd 或 CODEC_CONFIG 緩衝裡撈出第一個 SPS 與第一個 PPS（裸 NAL，不含起始碼）。
     *
     * 有的編碼器把兩個都塞在 csd-0、有的分 csd-0／csd-1，所以兩份都丟進來各撈一次再合併。
     * 少數實作的 csd 沒有起始碼、整段就是一個 NAL，這種也認。
     */
    fun extractParameterSets(buf: ByteBuffer): ParameterSets {
        var sps: ByteArray? = null
        var pps: ByteArray? = null
        var sawStartCode = false
        forEachNal(buf) { _, payloadStart, payloadEnd, _ ->
            sawStartCode = true
            if (payloadEnd > payloadStart) {
                when (nalType(buf.get(payloadStart))) {
                    NAL_SPS -> if (sps == null) sps = copy(buf, payloadStart, payloadEnd)
                    NAL_PPS -> if (pps == null) pps = copy(buf, payloadStart, payloadEnd)
                }
            }
            sps == null || pps == null
        }
        if (!sawStartCode && buf.remaining() > 0) {
            val start = buf.position()
            when (nalType(buf.get(start))) {
                NAL_SPS -> sps = copy(buf, start, buf.limit())
                NAL_PPS -> pps = copy(buf, start, buf.limit())
            }
        }
        return ParameterSets(sps, pps)
    }

    fun copy(buf: ByteBuffer, from: Int, to: Int): ByteArray {
        val out = ByteArray(to - from)
        for (i in out.indices) out[i] = buf.get(from + i)
        return out
    }
}

/** 裸 SPS／PPS；沒找到的是 null。 */
internal class ParameterSets(val sps: ByteArray?, val pps: ByteArray?) {

    fun merge(other: ParameterSets): ParameterSets = ParameterSets(sps ?: other.sps, pps ?: other.pps)
}

/**
 * 把樣本裡帶的 SPS／PPS 濾掉（docs/28 §7.3）。
 *
 * 契約要求 [VideoEncoderCallback.onSample] 不含參數集，但有些編碼器（常見於部分 Exynos、聯發科）
 * 會在每張關鍵影格前面再塞一份。留著的話 RTMP 那邊會把它們當成影像資料包進 NALU 裡送出去，
 * 有的 ingest 會因此重新初始化解碼器而閃一下。
 *
 * 沒有參數集時直接回傳原本的 buffer（零拷貝，絕大多數影格都走這條）；有的話才拷進可重用的
 * 暫存區。濾掉的那份另外記在 [lastInBand]，讓編碼器比對是不是換了一組（改碼率後有的會換）。
 *
 * 不是執行緒安全的：一個編碼器的輸出執行緒一份。
 */
internal class ParameterSetFilter {

    private var scratch: ByteBuffer = ByteBuffer.allocate(INITIAL_CAPACITY)

    /** 最近一次 [filter] 在樣本裡看到的參數集；這次沒看到就是 null。 */
    var lastInBand: ParameterSets? = null
        private set

    /**
     * @return [src] 本身（沒有參數集），或濾過的暫存區（position 0、limit 為長度）。
     *   濾完可能是空的（整個樣本只有參數集），呼叫端看 `remaining()` 決定要不要送。
     *   回傳的暫存區在下一次呼叫前有效。
     */
    fun filter(src: ByteBuffer): ByteBuffer {
        lastInBand = null
        if (!hasParameterSetBeforeVcl(src)) return src

        val begin = src.position()
        val end = src.limit()
        ensureCapacity(end - begin)
        val out = scratch
        out.clear()
        var sps: ByteArray? = null
        var pps: ByteArray? = null
        var first = true
        AnnexB.forEachNal(src) { regionStart, payloadStart, payloadEnd, regionEnd ->
            if (first) {
                // 第一個起始碼前面的雜訊原樣保留，不替編碼器做多餘的判斷
                if (regionStart > begin) copyRange(src, begin, regionStart, out)
                first = false
            }
            val type = if (payloadEnd > payloadStart) AnnexB.nalType(src.get(payloadStart)) else -1
            when {
                AnnexB.isVcl(type) -> {
                    // 第一個 VCL 之後不會再有參數集：剩下的一次拷完
                    copyRange(src, regionStart, end, out)
                    return@forEachNal false
                }
                type == AnnexB.NAL_SPS -> if (sps == null) sps = AnnexB.copy(src, payloadStart, payloadEnd)
                type == AnnexB.NAL_PPS -> if (pps == null) pps = AnnexB.copy(src, payloadStart, payloadEnd)
                else -> copyRange(src, regionStart, regionEnd, out)
            }
            true
        }
        lastInBand = ParameterSets(sps, pps)
        out.flip()
        return out
    }

    private fun hasParameterSetBeforeVcl(src: ByteBuffer): Boolean {
        var found = false
        AnnexB.forEachNal(src) { _, payloadStart, payloadEnd, _ ->
            if (payloadEnd <= payloadStart) return@forEachNal true
            val type = AnnexB.nalType(src.get(payloadStart))
            if (type == AnnexB.NAL_SPS || type == AnnexB.NAL_PPS) {
                found = true
                return@forEachNal false
            }
            !AnnexB.isVcl(type)
        }
        return found
    }

    private fun ensureCapacity(size: Int) {
        if (scratch.capacity() >= size) return
        var capacity = scratch.capacity()
        while (capacity < size) capacity *= 2
        scratch = ByteBuffer.allocate(capacity)
    }

    private fun copyRange(src: ByteBuffer, from: Int, to: Int, out: ByteBuffer) {
        if (to <= from) return
        // duplicate 只在帶參數集的影格（每兩秒一張關鍵影格）才發生，不在每幀的熱路徑上
        val view = src.duplicate()
        view.limit(to)
        view.position(from)
        out.put(view)
    }

    private companion object {
        const val INITIAL_CAPACITY = 256 * 1024
    }
}
