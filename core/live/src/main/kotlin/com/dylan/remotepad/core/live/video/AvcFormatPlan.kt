package com.dylan.remotepad.core.live.video

import android.media.MediaCodecInfo.CodecProfileLevel

/**
 * H.264 編碼器設定的嘗試順序（docs/28 §7.3）。純邏輯，不碰 MediaCodec；常數是 `CodecProfileLevel`
 * 的編譯期常數，JVM 測試裡也能用。
 *
 * **為什麼 profile 一定要配 level**：OMX 那條路（ACodec `setupAVCEncoderParameters`）讀到 `profile`
 * 就要求同時有 `level`，沒有直接回 `INVALID_OPERATION`，configure 失敗。以前只設 profile，第一次必敗、
 * 第二次拿掉 profile 又退成 Baseline，High 等於從來沒用上。
 *
 * **為什麼 API 26–28 只用 Baseline**：那幾版的 ACodec 遇到 Main／High 會自己把 `nBFrames` 設成 1，
 * 而 `KEY_MAX_B_FRAMES` 要到 API 29 才有、才能壓回 0。下游（FLV）假設 PTS＝DTS，B 幀會讓時間戳亂序。
 *
 * **level 挑「足以涵蓋這個尺寸、幀率、碼率的最低一級」**，而且不超過編碼器對這個 profile 宣告的上限。
 * 不直接填宣告的最高 level：有的高通晶片對 High 宣告到 5.2／6.2，SPS 寫 6.2 的 1080p 串流在平台轉發
 * 原畫質時，觀眾端比較舊的硬體解碼器可能直接拒解；最低足夠的那一級對解碼端最友善，ACodec 的
 * `verifySupportForProfileAndLevel` 也只要求「宣告的 level ≥ 要求的 level」。
 */
internal object AvcFormatPlan {

    enum class Kind {
        HIGH,
        MAIN,
        BASELINE,

        /** 不指定 profile／level，其他照常（CBR、priority、color aspects）。 */
        DEFAULT_PROFILE,

        /** 只留尺寸、碼率、幀率、I 幀間隔、color format：有的編碼器碰到不認得的組合就整個 configure 失敗。 */
        MINIMAL,
    }

    /** @param profile／[level] 為 0 表示不指定 */
    data class Attempt(val kind: Kind, val profile: Int = 0, val level: Int = 0) {
        val hasProfile: Boolean get() = profile != 0 && level != 0
    }

    /** 編碼器宣告的一組 (profile, level)，對應 `CodecCapabilities.profileLevels` 的一項。 */
    data class Declared(val profile: Int, val level: Int)

    private const val API_Q = 29

    /**
     * 依 API 等級與編碼器宣告的能力排出 configure 的嘗試順序：
     * - API ≥ 29：High＋level → Main＋level → 不指定 profile → 最小格式
     * - API 26–28：Baseline＋level → 不指定 profile → 最小格式
     *
     * 某個 profile 沒宣告、或宣告的最高 level 不夠涵蓋這個規格，就略過那一項。
     */
    fun attempts(
        sdkInt: Int,
        declared: List<Declared>,
        width: Int,
        height: Int,
        fps: Int,
        bitrateKbps: Int,
    ): List<Attempt> {
        val result = ArrayList<Attempt>(4)
        val profiles = if (sdkInt >= API_Q) {
            listOf(Kind.HIGH to CodecProfileLevel.AVCProfileHigh, Kind.MAIN to CodecProfileLevel.AVCProfileMain)
        } else {
            listOf(Kind.BASELINE to CodecProfileLevel.AVCProfileBaseline)
        }
        for ((kind, profile) in profiles) {
            val maxDeclared = declared.filter { it.profile == profile }.maxOfOrNull { it.level } ?: continue
            val required = AvcLevels.minimumLevel(width, height, fps, bitrateKbps, profile) ?: continue
            if (maxDeclared >= required) result += Attempt(kind, profile, required)
        }
        result += Attempt(Kind.DEFAULT_PROFILE)
        result += Attempt(Kind.MINIMAL)
        return result
    }
}

/**
 * H.264 Annex A 表 A-1 的各級上限。`CodecProfileLevel.AVCLevelXX` 是依序遞增的位元旗標，
 * 直接比大小就是比 level 高低。
 */
internal object AvcLevels {

    private class Limits(val level: Int, val maxMbPerSec: Long, val maxFrameMbs: Long, val maxKbps: Long)

    // Level 1b 刻意不列：它的語意在 Baseline 與 High 之間不一致（constraint_set3），我們的檔位也用不到
    private val TABLE = listOf(
        Limits(CodecProfileLevel.AVCLevel1, 1_485, 99, 64),
        Limits(CodecProfileLevel.AVCLevel11, 3_000, 396, 192),
        Limits(CodecProfileLevel.AVCLevel12, 6_000, 396, 384),
        Limits(CodecProfileLevel.AVCLevel13, 11_880, 396, 768),
        Limits(CodecProfileLevel.AVCLevel2, 11_880, 396, 2_000),
        Limits(CodecProfileLevel.AVCLevel21, 19_800, 792, 4_000),
        Limits(CodecProfileLevel.AVCLevel22, 20_250, 1_620, 4_000),
        Limits(CodecProfileLevel.AVCLevel3, 40_500, 1_620, 10_000),
        Limits(CodecProfileLevel.AVCLevel31, 108_000, 3_600, 14_000),
        Limits(CodecProfileLevel.AVCLevel32, 216_000, 5_120, 20_000),
        Limits(CodecProfileLevel.AVCLevel4, 245_760, 8_192, 20_000),
        Limits(CodecProfileLevel.AVCLevel41, 245_760, 8_192, 50_000),
        Limits(CodecProfileLevel.AVCLevel42, 522_240, 8_704, 50_000),
        Limits(CodecProfileLevel.AVCLevel5, 589_824, 22_080, 135_000),
        Limits(CodecProfileLevel.AVCLevel51, 983_040, 36_864, 240_000),
        Limits(CodecProfileLevel.AVCLevel52, 2_073_600, 36_864, 240_000),
        Limits(CodecProfileLevel.AVCLevel6, 4_177_920, 139_264, 240_000),
        Limits(CodecProfileLevel.AVCLevel61, 8_355_840, 139_264, 480_000),
        Limits(CodecProfileLevel.AVCLevel62, 16_711_680, 139_264, 800_000),
    )

    /**
     * 涵蓋這個規格的最低 level；超過 6.2 回 null。
     *
     * 碼率上限在 High 是表上的 1.25 倍（cpbBrVclFactor 1250 對 1000）。我們的檔位最高 8 Mbps，
     * 遠低於 720p／1080p 會落到的 3.1 以上各級，碼率實際上不會是決定因素；自適應碼率之後「升回」
     * 也只升回開播時的目標，不會超過這裡算的值。
     */
    fun minimumLevel(width: Int, height: Int, fps: Int, bitrateKbps: Int, profile: Int): Int? {
        if (width <= 0 || height <= 0 || fps <= 0) return null
        val frameMbs = EncoderLoad.macroblocksPerFrame(width, height)
        val mbPerSec = frameMbs * fps
        val brFactorPermille = if (profile == CodecProfileLevel.AVCProfileHigh) 1_250L else 1_000L
        for (limits in TABLE) {
            if (frameMbs > limits.maxFrameMbs || mbPerSec > limits.maxMbPerSec) continue
            if (bitrateKbps.toLong() * 1_000L > limits.maxKbps * brFactorPermille) continue
            return limits.level
        }
        return null
    }
}

/**
 * 輸出樣本的 PTS 不可以倒退（docs/28 §7.3：不用 B 幀、下游假設 PTS＝DTS）。
 *
 * 設定上已經盡量壓掉 B 幀，但不指定 profile 或最小格式那兩條退路時，有的編碼器仍可能自己開；
 * 這時輸出順序是解碼順序，PTS 會倒退。偵測到就停，不要把亂序的樣本默默送進 FLV。
 * 相等不算倒退（目前不會發生，真的發生也不是重排）。
 */
internal class PtsOrderGuard {
    private var lastPtsUs = Long.MIN_VALUE

    /** @return false 表示這一張的 PTS 比上一張早（有 B 幀重排） */
    fun accept(ptsUs: Long): Boolean {
        if (lastPtsUs != Long.MIN_VALUE && ptsUs < lastPtsUs) return false
        lastPtsUs = ptsUs
        return true
    }
}
