package com.dylan.remotepad.core.live.video

import android.media.MediaCodecInfo.CodecProfileLevel
import com.dylan.remotepad.core.live.video.AvcFormatPlan.Declared
import com.dylan.remotepad.core.live.video.AvcFormatPlan.Kind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AvcFormatPlanTest {

    private val high = CodecProfileLevel.AVCProfileHigh
    private val main = CodecProfileLevel.AVCProfileMain
    private val baseline = CodecProfileLevel.AVCProfileBaseline

    /** 常見的高通宣告：三個 profile 都到 5.1。 */
    private val typical = listOf(
        Declared(baseline, CodecProfileLevel.AVCLevel51),
        Declared(main, CodecProfileLevel.AVCLevel51),
        Declared(high, CodecProfileLevel.AVCLevel51),
    )

    private fun kinds(attempts: List<AvcFormatPlan.Attempt>) = attempts.map { it.kind }

    @Test
    fun levelsForOurTiers() {
        assertEquals(CodecProfileLevel.AVCLevel31, AvcLevels.minimumLevel(1280, 720, 30, 3000, high))
        // 720p60 = 216000 MB/s，剛好是 3.2 的上限
        assertEquals(CodecProfileLevel.AVCLevel32, AvcLevels.minimumLevel(1280, 720, 60, 4500, high))
        // 1080 不是 16 的倍數：8160 MB／幀、30 fps 是 244800，落在 4 的 245760 以內
        assertEquals(CodecProfileLevel.AVCLevel4, AvcLevels.minimumLevel(1920, 1080, 30, 4500, high))
        assertEquals(CodecProfileLevel.AVCLevel42, AvcLevels.minimumLevel(1920, 1080, 60, 6000, high))
        // 直式跟橫式的 macroblock 數一樣
        assertEquals(CodecProfileLevel.AVCLevel42, AvcLevels.minimumLevel(1080, 1920, 60, 6000, main))
        assertEquals(CodecProfileLevel.AVCLevel31, AvcLevels.minimumLevel(720, 1280, 30, 3000, baseline))
    }

    @Test
    fun bitrateCanRaiseTheLevelAndHighGetsTheLargerCap() {
        // 720p30 的 3.1 上限是 14 Mbps（High 17.5 Mbps）
        assertEquals(CodecProfileLevel.AVCLevel31, AvcLevels.minimumLevel(1280, 720, 30, 17_000, high))
        assertEquals(CodecProfileLevel.AVCLevel32, AvcLevels.minimumLevel(1280, 720, 30, 17_000, main))
    }

    @Test
    fun beyondLevel62OrInvalidIsNull() {
        assertNull(AvcLevels.minimumLevel(8192, 4320, 240, 6000, high))
        assertNull(AvcLevels.minimumLevel(0, 720, 30, 3000, high))
        assertNull(AvcLevels.minimumLevel(1280, 720, 0, 3000, high))
    }

    @Test
    fun api29TriesHighThenMainThenFallbacks() {
        val attempts = AvcFormatPlan.attempts(29, typical, 1920, 1080, 60, 6000)
        assertEquals(listOf(Kind.HIGH, Kind.MAIN, Kind.DEFAULT_PROFILE, Kind.MINIMAL), kinds(attempts))
        assertEquals(high, attempts[0].profile)
        assertEquals(CodecProfileLevel.AVCLevel42, attempts[0].level)
        assertEquals(main, attempts[1].profile)
        assertTrue(attempts[0].hasProfile)
        assertFalse(attempts[2].hasProfile)
        assertFalse(attempts[3].hasProfile)
    }

    @Test
    fun api26To28NeverUsesMainOrHigh() {
        for (sdk in 26..28) {
            val attempts = AvcFormatPlan.attempts(sdk, typical, 1280, 720, 30, 3000)
            assertEquals(listOf(Kind.BASELINE, Kind.DEFAULT_PROFILE, Kind.MINIMAL), kinds(attempts), "sdk $sdk")
            assertEquals(baseline, attempts[0].profile)
            assertEquals(CodecProfileLevel.AVCLevel31, attempts[0].level)
        }
    }

    @Test
    fun profileIsSkippedWhenNotDeclaredOrLevelTooLow() {
        // High 只宣告到 4：1080p60 要 4.2，跳過 High；Main 沒宣告，也跳過
        val declared = listOf(
            Declared(baseline, CodecProfileLevel.AVCLevel51),
            Declared(high, CodecProfileLevel.AVCLevel4),
        )
        assertEquals(
            listOf(Kind.DEFAULT_PROFILE, Kind.MINIMAL),
            kinds(AvcFormatPlan.attempts(30, declared, 1920, 1080, 60, 6000)),
        )
        // 同一台、1080p30 只要 4：High 夠用
        assertEquals(
            listOf(Kind.HIGH, Kind.DEFAULT_PROFILE, Kind.MINIMAL),
            kinds(AvcFormatPlan.attempts(30, declared, 1920, 1080, 30, 4500)),
        )
    }

    @Test
    fun usesTheHighestDeclaredEntryOfAProfile() {
        // profileLevels 常把同一個 profile 列好幾次
        val declared = listOf(
            Declared(high, CodecProfileLevel.AVCLevel31),
            Declared(high, CodecProfileLevel.AVCLevel42),
        )
        val first = AvcFormatPlan.attempts(29, declared, 1920, 1080, 60, 6000).first()
        assertEquals(Kind.HIGH, first.kind)
        // 填的是夠用的最低一級，不是宣告的最高一級
        assertEquals(CodecProfileLevel.AVCLevel42, first.level)
        val lower = AvcFormatPlan.attempts(29, declared, 1280, 720, 30, 3000).first()
        assertEquals(CodecProfileLevel.AVCLevel31, lower.level)
    }

    @Test
    fun noDeclaredLevelsStillHasFallbacks() {
        assertEquals(listOf(Kind.DEFAULT_PROFILE, Kind.MINIMAL), kinds(AvcFormatPlan.attempts(34, emptyList(), 1280, 720, 30, 3000)))
        assertEquals(listOf(Kind.DEFAULT_PROFILE, Kind.MINIMAL), kinds(AvcFormatPlan.attempts(26, emptyList(), 1280, 720, 30, 3000)))
    }

    @Test
    fun ptsGuardFlagsOnlyBackwardSteps() {
        val guard = PtsOrderGuard()
        assertTrue(guard.accept(1_000))
        assertTrue(guard.accept(34_333))
        // 相等不算重排
        assertTrue(guard.accept(34_333))
        // I P B：B 的顯示時間比前一張 P 早
        assertTrue(guard.accept(100_000))
        assertFalse(guard.accept(67_000))
    }

    @Test
    fun ptsGuardAcceptsNegativeFirstSample() {
        // nanoTime 的時間軸理論上可以是負的：第一張不管多少都收
        val guard = PtsOrderGuard()
        assertTrue(guard.accept(-5_000))
        assertTrue(guard.accept(-4_000))
        assertFalse(guard.accept(-6_000))
    }
}
