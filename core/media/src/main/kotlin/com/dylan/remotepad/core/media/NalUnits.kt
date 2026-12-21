package com.dylan.remotepad.core.media

import java.nio.ByteBuffer

/**
 * Annex-B 位元流的最小解析：只需要知道存取單元開頭有沒有參數集，
 * 有的話那一段要以 BUFFER_FLAG_CODEC_CONFIG 單獨送進解碼器。
 */
internal object NalUnits {

    /** H.264 NAL 類型。 */
    private const val H264_SPS = 7
    private const val H264_PPS = 8

    /** HEVC NAL 類型。 */
    private const val H265_VPS = 32
    private const val H265_SPS = 33
    private const val H265_PPS = 34

    /** H.264 slice 類型範圍（1 到 5），5 是 IDR。 */
    private const val H264_FIRST_SLICE = 1
    private const val H264_IDR = 5

    /** HEVC 0 到 31 是 VCL；16 到 21 是 IRAP（BLA、IDR、CRA）。 */
    private const val H265_FIRST_NON_VCL = 32
    private const val H265_IRAP_FIRST = 16
    private const val H265_IRAP_LAST = 21

    /** 找第一個 slice 時最多看幾個 NAL，避免畸形資料把整張影格掃一遍。 */
    private const val MAX_LEADING_NALS = 8

    /**
     * 回傳存取單元開頭連續參數集 NAL 的總長度（含起始碼）。
     *
     * 開頭不是參數集、或根本不是 Annex-B 時回 0。
     */
    fun parameterSetPrefixLength(buffer: ByteBuffer, h265: Boolean): Int {
        val base = buffer.position()
        val end = buffer.limit()
        var position = base
        var prefixEnd = base

        while (position < end) {
            val startCode = startCodeLength(buffer, position, end)
            if (startCode == 0) break
            val header = position + startCode
            if (header >= end) break
            if (!isParameterSet(buffer, header, end, h265)) break

            val next = nextStartCode(buffer, header, end)
            prefixEnd = next ?: end
            if (next == null) break
            position = next
        }
        return prefixEnd - base
    }

    /**
     * [from] 到 [end] 這段存取單元是不是關鍵影格。
     *
     * 跳過開頭的非 VCL NAL（參數集、SEI、AUD），看第一個 slice 的類型：H.264 是 IDR（5），
     * HEVC 是 IRAP（16 到 21，含 IDR 與 CRA）。chiaki 送來的影格開頭就是 slice，通常第一個 NAL 就定案。
     */
    fun isKeyFrame(buffer: ByteBuffer, from: Int, end: Int, h265: Boolean): Boolean {
        var position = from
        repeat(MAX_LEADING_NALS) {
            val startCode = startCodeLength(buffer, position, end)
            if (startCode == 0) return false
            val header = position + startCode
            if (header >= end) return false
            if (h265) {
                val type = (buffer.get(header).toInt() shr 1) and 0x3F
                if (type < H265_FIRST_NON_VCL) return type in H265_IRAP_FIRST..H265_IRAP_LAST
            } else {
                val type = buffer.get(header).toInt() and 0x1F
                if (type in H264_FIRST_SLICE..H264_IDR) return type == H264_IDR
            }
            position = nextStartCode(buffer, header, end) ?: return false
        }
        return false
    }

    /** [position] 處起始碼的長度：4（00 00 00 01）、3（00 00 01）或 0。 */
    private fun startCodeLength(buffer: ByteBuffer, position: Int, end: Int): Int {
        if (position + 4 <= end &&
            buffer.get(position) == ZERO &&
            buffer.get(position + 1) == ZERO &&
            buffer.get(position + 2) == ZERO &&
            buffer.get(position + 3) == ONE
        ) {
            return 4
        }
        if (position + 3 <= end &&
            buffer.get(position) == ZERO &&
            buffer.get(position + 1) == ZERO &&
            buffer.get(position + 2) == ONE
        ) {
            return 3
        }
        return 0
    }

    /** 從 [from] 起找下一個起始碼的位置（回傳起始碼第一個 0x00 的索引）。 */
    private fun nextStartCode(buffer: ByteBuffer, from: Int, end: Int): Int? {
        var index = from
        while (index + 3 <= end) {
            if (buffer.get(index) == ZERO && buffer.get(index + 1) == ZERO && buffer.get(index + 2) == ONE) {
                // 四位元組形式時把前一個 0x00 也算進來
                return if (index > from && buffer.get(index - 1) == ZERO) index - 1 else index
            }
            index++
        }
        return null
    }

    private fun isParameterSet(buffer: ByteBuffer, header: Int, end: Int, h265: Boolean): Boolean {
        return if (h265) {
            if (header + 2 > end) return false
            when ((buffer.get(header).toInt() shr 1) and 0x3F) {
                H265_VPS, H265_SPS, H265_PPS -> true
                else -> false
            }
        } else {
            when (buffer.get(header).toInt() and 0x1F) {
                H264_SPS, H264_PPS -> true
                else -> false
            }
        }
    }

    private const val ZERO: Byte = 0x00
    private const val ONE: Byte = 0x01
}
