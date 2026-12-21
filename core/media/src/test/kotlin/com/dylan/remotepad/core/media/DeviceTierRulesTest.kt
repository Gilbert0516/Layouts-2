package com.dylan.remotepad.core.media

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * 裝置能力門檻（17 D4、17 §4.2）。
 *
 * 這一段在真機上幾乎驗不到：手邊沒有低 RAM 機、也沒有缺硬體 H.264 的機器，而判錯的後果是
 * 「一開 app 就被說跑不動」——對已經付錢的人來說是最糟的第一印象。門檻值本身又寫在
 * 17 §4.2 與 Play Console 的排除規則兩邊，改了要有人同步，所以用單測把它鎖住。
 */
class DeviceTierRulesTest {

    /** 一台過得去的機器：8 GB、非低記憶體、H.264 與 HEVC 都有硬解。 */
    private val healthy = DeviceProfile(
        totalMemMb = 7_800L,
        lowRamDevice = false,
        hardwareH264 = true,
        hardwareHevc = true,
        sdkInt = 34,
    )

    @Test
    fun `a healthy phone passes`() {
        assertEquals(DeviceTierVerdict.Ok, DeviceTierRules.evaluate(healthy))
        assertEquals(DeviceTierRules.VALUE_OK, DeviceTierRules.analyticsValue(DeviceTierVerdict.Ok))
    }

    @Test
    fun `採集失敗的保守值不會觸發警示`() {
        // DeviceProfile.detect 問不到時取的就是這一組；一次 API 例外不該去嚇一台沒問題的手機
        val unknown = DeviceProfile(
            totalMemMb = Long.MAX_VALUE,
            lowRamDevice = false,
            hardwareH264 = true,
            hardwareHevc = false,
            sdkInt = 26,
        )
        assertEquals(DeviceTierVerdict.Ok, DeviceTierRules.evaluate(unknown))
    }

    @Test
    fun `the memory threshold is exactly 3500 MB`() {
        // 3,500 是「標稱 4 GB 的機器 OS 只回報 3.6 到 3.9 GB」的留白（17 §4.2）；
        // 邊界必須是「低於才算」，等於門檻的機器要放行
        assertEquals(3_500L, DeviceTierRules.MIN_TOTAL_MEM_MB)
        assertEquals(
            DeviceTierVerdict.Warn(setOf(DeviceTierVerdict.Reason.RAM)),
            DeviceTierRules.evaluate(healthy.copy(totalMemMb = 3_499L)),
        )
        assertEquals(DeviceTierVerdict.Ok, DeviceTierRules.evaluate(healthy.copy(totalMemMb = 3_500L)))
        // 標稱 4 GB 的機器實測值：商店放行了，app 內也不能再警示一次
        assertEquals(DeviceTierVerdict.Ok, DeviceTierRules.evaluate(healthy.copy(totalMemMb = 3_712L)))
    }

    @Test
    fun `each threshold warns on its own`() {
        assertEquals(
            DeviceTierVerdict.Warn(setOf(DeviceTierVerdict.Reason.RAM)),
            DeviceTierRules.evaluate(healthy.copy(totalMemMb = 2_900L)),
        )
        assertEquals(
            DeviceTierVerdict.Warn(setOf(DeviceTierVerdict.Reason.LOW_RAM_DEVICE)),
            DeviceTierRules.evaluate(healthy.copy(lowRamDevice = true)),
        )
        assertEquals(
            DeviceTierVerdict.Warn(setOf(DeviceTierVerdict.Reason.NO_HW_H264)),
            DeviceTierRules.evaluate(healthy.copy(hardwareH264 = false)),
        )
    }

    @Test
    fun `missing hardware HEVC alone is not a warning`() {
        // HEVC 走不通還有 H.264 這條路，不是「跑不動」
        assertEquals(DeviceTierVerdict.Ok, DeviceTierRules.evaluate(healthy.copy(hardwareHevc = false)))
    }

    @Test
    fun `every hit is reported, not just the first one`() {
        // 警示條要把原因一起列出來，使用者才知道是兩件事而不是一件
        val verdict = DeviceTierRules.evaluate(
            healthy.copy(totalMemMb = 1_900L, lowRamDevice = true, hardwareH264 = false),
        )
        assertEquals(
            DeviceTierVerdict.Warn(
                setOf(
                    DeviceTierVerdict.Reason.RAM,
                    DeviceTierVerdict.Reason.LOW_RAM_DEVICE,
                    DeviceTierVerdict.Reason.NO_HW_H264,
                ),
            ),
            verdict,
        )
    }

    @Test
    fun `the analytics value takes the most severe hit`() {
        // 順序 decoder > low_ram > ram（17 §4.4）：事件值是單一字串，四格必須互斥
        fun value(vararg reasons: DeviceTierVerdict.Reason) =
            DeviceTierRules.analyticsValue(DeviceTierVerdict.Warn(reasons.toSet()))

        assertEquals(DeviceTierRules.VALUE_WARN_RAM, value(DeviceTierVerdict.Reason.RAM))
        assertEquals(DeviceTierRules.VALUE_WARN_LOW_RAM, value(DeviceTierVerdict.Reason.LOW_RAM_DEVICE))
        assertEquals(DeviceTierRules.VALUE_WARN_DECODER, value(DeviceTierVerdict.Reason.NO_HW_H264))

        assertEquals(
            DeviceTierRules.VALUE_WARN_LOW_RAM,
            value(DeviceTierVerdict.Reason.RAM, DeviceTierVerdict.Reason.LOW_RAM_DEVICE),
        )
        assertEquals(
            DeviceTierRules.VALUE_WARN_DECODER,
            value(DeviceTierVerdict.Reason.RAM, DeviceTierVerdict.Reason.NO_HW_H264),
        )
        assertEquals(
            DeviceTierRules.VALUE_WARN_DECODER,
            value(
                DeviceTierVerdict.Reason.RAM,
                DeviceTierVerdict.Reason.LOW_RAM_DEVICE,
                DeviceTierVerdict.Reason.NO_HW_H264,
            ),
        )
    }

    @Test
    fun `事件值只有四種，全部小寫底線`() {
        // 名稱進了 Firebase 就不能改（改了等於斷掉歷史分佈），拼字用單測鎖住
        assertEquals(
            listOf("ok", "warn_ram", "warn_low_ram", "warn_decoder"),
            listOf(
                DeviceTierRules.VALUE_OK,
                DeviceTierRules.VALUE_WARN_RAM,
                DeviceTierRules.VALUE_WARN_LOW_RAM,
                DeviceTierRules.VALUE_WARN_DECODER,
            ),
        )
    }
}
