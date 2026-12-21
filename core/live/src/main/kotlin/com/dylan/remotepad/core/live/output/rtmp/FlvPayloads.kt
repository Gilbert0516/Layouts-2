package com.dylan.remotepad.core.live.output.rtmp

import java.io.ByteArrayOutputStream

/**
 * H.264 Annex-B 的切分工具。
 *
 * MediaCodec 給的是 Annex-B（起始碼 `00 00 01` 或 `00 00 00 01`）；RTMP／FLV 要的是 AVCC（每個 NAL 前面
 * 4 個位元組的長度）。
 */
object AnnexB {

    /** 有沒有以起始碼開頭。 */
    fun startsWithStartCode(data: ByteArray, offset: Int = 0, length: Int = data.size - offset): Boolean {
        if (length >= 3 && data[offset].toInt() == 0 && data[offset + 1].toInt() == 0) {
            if (data[offset + 2].toInt() == 1) return true
            if (length >= 4 && data[offset + 2].toInt() == 0 && data[offset + 3].toInt() == 1) return true
        }
        return false
    }

    /**
     * 逐一回呼每個 NAL 的 [start, end)，不含起始碼。
     *
     * 4 位元組起始碼的第一個 0 會被前一個 NAL 吃到，所以每段結尾的 0 都去掉（NAL 不可能以 0x00 結尾：
     * rbsp_trailing_bits 最後一定是 1，ffmpeg 也是這樣切）。沒有起始碼的資料整段當一個 NAL，
     * 有的編碼器實作直接給 NAL 本體。
     */
    inline fun forEachNal(data: ByteArray, offset: Int, length: Int, block: (start: Int, end: Int) -> Unit) {
        val limit = offset + length
        var i = offset
        // 找第一個起始碼
        var nalStart = -1
        while (i + 2 < limit) {
            if (data[i].toInt() == 0 && data[i + 1].toInt() == 0 && data[i + 2].toInt() == 1) {
                nalStart = i + 3
                i += 3
                break
            }
            i++
        }
        if (nalStart < 0) {
            if (length > 0) block(offset, limit)
            return
        }
        while (true) {
            var next = -1
            while (i + 2 < limit) {
                if (data[i].toInt() == 0 && data[i + 1].toInt() == 0 && data[i + 2].toInt() == 1) {
                    next = i
                    break
                }
                i++
            }
            var end = if (next < 0) limit else next
            while (end > nalStart && data[end - 1].toInt() == 0) end--
            if (end > nalStart) block(nalStart, end)
            if (next < 0) return
            nalStart = next + 3
            i = nalStart
        }
    }

    /** NAL 類型（低 5 位元）。 */
    fun nalType(data: ByteArray, start: Int): Int = data[start].toInt() and 0x1F

    /** 參數集若誤帶起始碼就剝掉（契約說不含，但不要因為多 4 個位元組就整條推流失敗）。 */
    fun stripStartCode(nal: ByteArray): ByteArray {
        if (!startsWithStartCode(nal)) return nal
        val skip = if (nal[2].toInt() == 1) 3 else 4
        return nal.copyOfRange(skip, nal.size)
    }

    const val NAL_IDR = 5
    const val NAL_SEI = 6
    const val NAL_SPS = 7
    const val NAL_PPS = 8
    const val NAL_AUD = 9
}

/**
 * FLV 的 video／audio tag 本體（RTMP 的 type 9／8 訊息 payload 就是 FLV tag 去掉 11 位元組的 tag header）。
 */
object FlvPayloads {

    private const val CODEC_AVC = 7
    private const val FRAME_KEY = 1
    private const val FRAME_INTER = 2
    private const val AVC_SEQUENCE_HEADER = 0
    private const val AVC_NALU = 1

    /** AAC 一律寫 0xAF（SoundFormat 10、44 kHz、16 bit、stereo）；真正的取樣率與聲道看 AudioSpecificConfig。 */
    private const val AAC_TAG_BYTE = 0xAF
    private const val AAC_SEQUENCE_HEADER = 0
    private const val AAC_RAW = 1

    /**
     * AVCDecoderConfigurationRecord（ISO/IEC 14496-15 §5.2.4.1）。
     *
     * High profile 的擴充欄位（chroma_format 等）不寫：OBS 與 librtmp 也不寫，各家 ingest 都收。
     */
    fun avcDecoderConfigurationRecord(sps: ByteArray, pps: ByteArray): ByteArray {
        require(sps.size >= 4) { "SPS 太短" }
        require(pps.isNotEmpty()) { "PPS 是空的" }
        val out = ByteArrayOutputStream(11 + sps.size + pps.size)
        out.write(1) // configurationVersion
        out.write(sps[1].toInt() and 0xFF) // AVCProfileIndication
        out.write(sps[2].toInt() and 0xFF) // profile_compatibility
        out.write(sps[3].toInt() and 0xFF) // AVCLevelIndication
        out.write(0xFF) // 6 bits reserved + lengthSizeMinusOne = 3（4 位元組長度）
        out.write(0xE1) // 3 bits reserved + numOfSequenceParameterSets = 1
        out.write(sps.size ushr 8 and 0xFF)
        out.write(sps.size and 0xFF)
        out.write(sps)
        out.write(1) // numOfPictureParameterSets
        out.write(pps.size ushr 8 and 0xFF)
        out.write(pps.size and 0xFF)
        out.write(pps)
        return out.toByteArray()
    }

    fun videoSequenceHeader(sps: ByteArray, pps: ByteArray): ByteArray {
        val record = avcDecoderConfigurationRecord(sps, pps)
        val out = ByteArray(5 + record.size)
        out[0] = (FRAME_KEY shl 4 or CODEC_AVC).toByte()
        out[1] = AVC_SEQUENCE_HEADER.toByte()
        // composition time 0
        System.arraycopy(record, 0, out, 5, record.size)
        return out
    }

    /**
     * 一個存取單元（Annex-B）轉成 FLV 的 AVC NALU 封包：5 位元組 VideoTagHeader 加 AVCC。
     *
     * AUD 去掉（FLV 不需要，有的 ingest 看到會多算一幀）；SPS／PPS 若在樣本裡（部分編碼器的 IDR 會帶）就留著，
     * 播放端在 AVCC 裡遇到參數集也照吃。composition time 固定 0：編碼器設定不用 B 幀（docs/28 §7.3）。
     *
     * 沒有任何可送的 NAL 時回 null。
     */
    fun videoNalus(annexB: ByteArray, offset: Int = 0, length: Int = annexB.size - offset, keyFrame: Boolean): ByteArray? {
        // 先算總長，一次配置
        var total = 0
        AnnexB.forEachNal(annexB, offset, length) { s, e ->
            if (AnnexB.nalType(annexB, s) != AnnexB.NAL_AUD) total += 4 + (e - s)
        }
        if (total == 0) return null
        val out = ByteArray(5 + total)
        out[0] = ((if (keyFrame) FRAME_KEY else FRAME_INTER) shl 4 or CODEC_AVC).toByte()
        out[1] = AVC_NALU.toByte()
        var p = 5
        AnnexB.forEachNal(annexB, offset, length) { s, e ->
            if (AnnexB.nalType(annexB, s) != AnnexB.NAL_AUD) {
                val n = e - s
                out[p] = (n ushr 24).toByte()
                out[p + 1] = (n ushr 16).toByte()
                out[p + 2] = (n ushr 8).toByte()
                out[p + 3] = n.toByte()
                System.arraycopy(annexB, s, out, p + 4, n)
                p += 4 + n
            }
        }
        return out
    }

    fun audioSequenceHeader(audioSpecificConfig: ByteArray): ByteArray {
        val out = ByteArray(2 + audioSpecificConfig.size)
        out[0] = AAC_TAG_BYTE.toByte()
        out[1] = AAC_SEQUENCE_HEADER.toByte()
        System.arraycopy(audioSpecificConfig, 0, out, 2, audioSpecificConfig.size)
        return out
    }

    fun audioRaw(frame: ByteArray, offset: Int = 0, length: Int = frame.size - offset): ByteArray {
        val out = ByteArray(2 + length)
        out[0] = AAC_TAG_BYTE.toByte()
        out[1] = AAC_RAW.toByte()
        System.arraycopy(frame, offset, out, 2, length)
        return out
    }
}
