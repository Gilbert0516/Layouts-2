package com.dylan.remotepad.core.media

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 解碼器挑選（02 §4）。
 *
 * 這一段在真機上極難驗：同一個 mime 在不同晶片上有 3 到 6 個候選，順序還跟能力不一致，
 * 而挑錯的症狀只是「延遲偏高」——沒有單測就只能等使用者回報。
 */
class DecoderSelectorTest {

    private val qtiLowLatency = DecoderInfo(
        name = "c2.qti.hevc.decoder.low_latency",
        hardware = true,
        lowLatency = true,
    )
    private val qtiStandard = DecoderInfo(name = "c2.qti.hevc.decoder", hardware = true, lowLatency = false)
    private val exynos = DecoderInfo(name = "OMX.Exynos.hevc.decoder", hardware = true, lowLatency = false)
    private val google = DecoderInfo(name = "c2.android.hevc.decoder", hardware = false, lowLatency = false)

    @Test
    fun `automatic prefers a low latency hardware decoder even when it is listed last`() {
        // 這正是 02 §4 點名的情況：低延遲的那個排在標準解碼器後面，不能取第一個
        val available = listOf(google, exynos, qtiStandard, qtiLowLatency)
        assertEquals(qtiLowLatency, DecoderSelector.choose(available, DecoderPolicy()))
    }

    @Test
    fun `automatic falls back to any hardware then software`() {
        assertEquals(
            exynos,
            DecoderSelector.choose(listOf(google, exynos), DecoderPolicy()),
        )
        assertEquals(google, DecoderSelector.choose(listOf(google), DecoderPolicy()))
    }

    @Test
    fun `hardware preference never picks a software decoder`() {
        val policy = DecoderPolicy(preference = DecoderPreference.HARDWARE)
        assertEquals(exynos, DecoderSelector.choose(listOf(google, exynos), policy))
    }

    @Test
    fun `hardware preference falls back to automatic when there is no hardware decoder`() {
        // 裝置只有軟體解碼器時不能讓使用者卡在「選了卻不能播」
        val policy = DecoderPolicy(preference = DecoderPreference.HARDWARE)
        assertEquals(google, DecoderSelector.choose(listOf(google), policy))
    }

    @Test
    fun `a named decoder wins over the ordering`() {
        val policy = DecoderPolicy(preference = DecoderPreference.NAMED, named = exynos.name)
        val available = listOf(qtiLowLatency, exynos, google)
        assertEquals(exynos, DecoderSelector.choose(available, policy))
    }

    @Test
    fun `a named decoder that is gone falls back to automatic`() {
        // 換手機、或 Remote Config 改了清單之後，指定的名字可能不存在
        val policy = DecoderPolicy(preference = DecoderPreference.NAMED, named = "c2.old.decoder")
        assertEquals(qtiLowLatency, DecoderSelector.choose(listOf(qtiLowLatency, google), policy))
    }

    @Test
    fun `named matching ignores case`() {
        val policy = DecoderPolicy(preference = DecoderPreference.NAMED, named = "OMX.EXYNOS.HEVC.DECODER")
        assertEquals(exynos, DecoderSelector.choose(listOf(qtiLowLatency, exynos), policy))
    }

    @Test
    fun `the blocklist removes a decoder from every mode`() {
        val policy = DecoderPolicy(blocklist = setOf(qtiLowLatency.name))
        assertEquals(qtiStandard, DecoderSelector.choose(listOf(qtiLowLatency, qtiStandard), policy))

        val named = DecoderPolicy(
            preference = DecoderPreference.NAMED,
            named = qtiLowLatency.name,
            blocklist = setOf(qtiLowLatency.name),
        )
        assertEquals(qtiStandard, DecoderSelector.choose(listOf(qtiLowLatency, qtiStandard), named))
    }

    @Test
    fun `the allowlist overrides the blocklist`() {
        // 白名單是「遠端推翻誤擋」的逃生口，不必等發版
        val policy = DecoderPolicy(
            blocklist = setOf(qtiLowLatency.name),
            allowlist = setOf(qtiLowLatency.name),
        )
        assertEquals(qtiLowLatency, DecoderSelector.choose(listOf(qtiLowLatency, qtiStandard), policy))
    }

    @Test
    fun `blocklist matching ignores case`() {
        val policy = DecoderPolicy(blocklist = setOf("C2.QTI.HEVC.DECODER.LOW_LATENCY"))
        assertEquals(qtiStandard, DecoderSelector.choose(listOf(qtiLowLatency, qtiStandard), policy))
    }

    @Test
    fun `an empty list means nothing to choose`() {
        assertNull(DecoderSelector.choose(emptyList(), DecoderPolicy()))
        // 全部被黑名單擋掉時也回 null：呼叫端會退回 createDecoderByType，
        // 那是「讓系統自己挑」，比我們硬選一個已知有問題的好
        assertNull(DecoderSelector.choose(listOf(qtiLowLatency), DecoderPolicy(blocklist = setOf(qtiLowLatency.name))))
    }

    @Test
    fun `remote config lists tolerate messy input`() {
        assertEquals(emptySet(), DecoderPolicy.parseList(null))
        assertEquals(emptySet(), DecoderPolicy.parseList(""))
        assertEquals(emptySet(), DecoderPolicy.parseList("  ,  , "))
        assertEquals(
            setOf("c2.qti.hevc.decoder", "OMX.Exynos.hevc.decoder"),
            DecoderPolicy.parseList("c2.qti.hevc.decoder, OMX.Exynos.hevc.decoder"),
        )
        // 換行、重複與多餘空白都要吃掉：遠端配置是人工填的
        assertEquals(
            setOf("a", "b"),
            DecoderPolicy.parseList("a,\nb\n a ,\n"),
        )
    }
}

/**
 * 廠商私有低延遲旗標（02 §4）。
 *
 * 這些 key 只在 Android 11 以下有用；設錯的後果不是崩潰而是「低延遲沒生效」，
 * 那在真機上幾乎看不出來，所以要靠單測把「哪個 API 用哪一組」固定下來。
 */
class VendorLowLatencyFlagsTest {

    @Test
    fun `api 30 and above uses the official key instead`() {
        assertTrue(VendorLowLatencyFlags.forDevice("c2.qti.hevc.decoder.low_latency", 30).isEmpty())
        assertTrue(VendorLowLatencyFlags.forDevice("c2.android.hevc.decoder", 34).isEmpty())
    }

    @Test
    fun `qualcomm stacks get both flags below api 30`() {
        listOf(
            "c2.qti.hevc.decoder.low_latency",
            "OMX.qcom.video.decoder.hevc",
            "c2.qti.avc.decoder",
        ).forEach { name ->
            assertEquals(
                listOf(VendorLowLatencyFlags.QTI, VendorLowLatencyFlags.RTC),
                VendorLowLatencyFlags.forDevice(name, 29),
                name,
            )
        }
    }

    @Test
    fun `other stacks get the generic flag`() {
        listOf("OMX.Exynos.hevc.decoder", "c2.android.hevc.decoder").forEach { name ->
            assertEquals(listOf(VendorLowLatencyFlags.RTC), VendorLowLatencyFlags.forDevice(name, 29), name)
        }
    }

    @Test
    fun `qualcomm detection is case insensitive`() {
        assertTrue(VendorLowLatencyFlags.looksQualcomm("OMX.QCOM.video.decoder.avc"))
        assertTrue(VendorLowLatencyFlags.looksQualcomm("c2.qti.avc.decoder"))
        assertTrue(!VendorLowLatencyFlags.looksQualcomm("OMX.Exynos.avc.decoder"))
    }
}
