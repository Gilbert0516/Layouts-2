package com.dylan.remotepad.faq

import com.dylan.remotepad.R
import com.dylan.remotepad.core.session.AppEdition
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * FAQ 題庫的不變式（android-faq-page 的校驗口徑）：題目與答案 key 成對、分區不為空、id 不重複，
 * 以及直播收費各狀態（[FaqLiveOffer]：新用戶、早期用戶、時間戳沒設、什麼都不賣）下的題目集合（docs/28 L10、§9.7）。
 *
 * key 名稱用反射從 `R.string` 反查：FaqContent 寫死的是 int，這裡才能確認 `faq_q_<id>` 配 `faq_a_<id>`，
 * 防的是複製貼上時題目配錯答案（編譯過、畫面上也看得到字，只是答非所問）。
 */
class FaqContentTest {

    private val names: Map<Int, String> =
        R.string::class.java.fields.associate { it.getInt(null) to it.name }

    /** 新用戶：進階四項與關浮水印都在收（`live_paid_since` 之後裝的）。 */
    private val newUser = FaqLiveOffer(advanced = true, watermark = true)

    /** 早期用戶：時間戳有設、這支手機在那之前就裝了，只賣關浮水印。 */
    private val earlyUser = FaqLiveOffer(advanced = false, watermark = true, earlyAccess = true)

    /** 預設值：時間戳沒設，進階人人免費、只賣關浮水印，但沒有「收費前裝的」可講。 */
    private val timestampUnset = FaqLiveOffer(advanced = false, watermark = true)

    private val freeOffers = listOf(newUser, earlyUser, timestampUnset, FaqLiveOffer.None)

    /** 所有實際會出現的組合：付費版不會在賣東西（只配 [FaqLiveOffer.None]）。 */
    private val states: List<Triple<AppEdition, Boolean, FaqLiveOffer>> = buildList {
        for (copilot in listOf(true, false)) {
            for (offer in freeOffers) add(Triple(AppEdition.FREE, copilot, offer))
            add(Triple(AppEdition.PAID, copilot, FaqLiveOffer.None))
        }
    }

    private fun sections(edition: AppEdition, copilot: Boolean = true, offer: FaqLiveOffer) =
        FaqContent.sections(edition = edition, copilotEnabled = copilot, offer = offer)

    private fun ids(sections: List<FaqSection>) = sections.flatMap { s -> s.entries.map { it.id } }

    private fun liveSection(sections: List<FaqSection>): FaqSection =
        assertNotNull(sections.firstOrNull { it.titleRes == R.string.faq_section_live })

    @Test
    fun questionAndAnswerKeysMatchTheId() {
        for ((edition, copilot, offer) in states) {
            for (entry in sections(edition, copilot, offer).flatMap { it.entries }) {
                assertEquals("faq_q_${entry.id}", names[entry.questionRes], "題目 key 對不上 ${entry.id}")
                val answer = assertNotNull(names[entry.answerRes])
                // 答案可以是 faq_a_<id> 或它的版本變體（_paid、_free）
                assertTrue(
                    answer == "faq_a_${entry.id}" || answer.startsWith("faq_a_${entry.id}_"),
                    "答案 key 對不上 ${entry.id}：$answer",
                )
            }
        }
    }

    @Test
    fun noEmptySectionAndNoDuplicateId() {
        for ((edition, copilot, offer) in states) {
            val all = sections(edition, copilot, offer)
            assertTrue(all.all { it.entries.isNotEmpty() }, "有空分區：$edition $copilot $offer")
            val list = ids(all)
            assertEquals(list.size, list.toSet().size, "id 重複：${list.groupBy { it }.filter { it.value.size > 1 }.keys}")
        }
    }

    @Test
    fun liveSectionSitsAfterLoginAndBeforeCopilotAndPurchase() {
        for ((edition, copilot, offer) in states) {
            val titles = sections(edition, copilot, offer).map { it.titleRes }
            val live = titles.indexOf(R.string.faq_section_live)
            assertEquals(titles.indexOf(R.string.faq_section_login) + 1, live)
            val purchase = titles.indexOfFirst {
                it == R.string.faq_section_purchase || it == R.string.faq_section_purchase_paid
            }
            if (purchase >= 0) assertTrue(live < purchase)
            if (copilot) assertTrue(live < titles.indexOf(R.string.faq_section_copilot))
        }
    }

    private fun answer(sections: List<FaqSection>, id: String): Int =
        sections.flatMap { it.entries }.first { it.id == id }.answerRes

    @Test
    fun newUserSeesTrialAndFullProList() {
        val all = sections(AppEdition.FREE, offer = newUser)
        assertTrue(all.any { it.titleRes == R.string.faq_section_purchase })
        assertTrue("live_pro_trial" in ids(all))
        assertFalse("live_early_access" in ids(all))
        assertEquals(R.string.faq_a_live_watermark_pro, answer(all, "live_watermark"))
        assertEquals(R.string.faq_a_pro_contents, answer(all, "pro_contents"))
    }

    /** 早期用戶：不講試用、「Pro 多了什麼」只講浮水印，多一題說明為什麼進階功能不用買（docs/28 §9.7）。 */
    @Test
    fun earlyUserSeesOnlyTheWatermarkPitch() {
        val all = sections(AppEdition.FREE, offer = earlyUser)
        assertTrue(all.any { it.titleRes == R.string.faq_section_purchase })
        assertFalse("live_pro_trial" in ids(all))
        assertTrue("live_early_access" in ids(all))
        assertEquals(R.string.faq_a_live_watermark_pro, answer(all, "live_watermark"))
        assertEquals(R.string.faq_a_pro_contents_watermark, answer(all, "pro_contents"))
    }

    /** 時間戳沒設：進階一樣免費，但「這支手機是收費前裝的」那題不能出現。 */
    @Test
    fun unsetTimestampHasNoEarlyAccessQuestion() {
        val all = sections(AppEdition.FREE, offer = timestampUnset)
        assertFalse("live_pro_trial" in ids(all))
        assertFalse("live_early_access" in ids(all))
        assertEquals(R.string.faq_a_pro_contents_watermark, answer(all, "pro_contents"))
    }

    @Test
    fun nothingSoldHidesPurchaseAndLetsAnyoneTurnOffTheWatermark() {
        val free = sections(AppEdition.FREE, offer = FaqLiveOffer.None)
        assertNull(free.firstOrNull { it.titleRes == R.string.faq_section_purchase })
        assertFalse("live_pro_trial" in ids(free))
        assertEquals(R.string.faq_a_live_watermark, answer(free, "live_watermark"))

        // 付費版不管傳什麼都當不賣
        val paid = sections(AppEdition.PAID, offer = earlyUser)
        assertTrue(paid.any { it.titleRes == R.string.faq_section_purchase_paid })
        assertNull(paid.firstOrNull { it.titleRes == R.string.faq_section_purchase })
        assertFalse("live_pro_trial" in ids(paid))
        assertFalse("live_early_access" in ids(paid))
        assertEquals(R.string.faq_a_live_watermark, answer(paid, "live_watermark"))
    }

    @Test
    fun liveSectionOnlyDiffersInTheOptionalQuestions() {
        val optional = setOf("live_pro_trial", "live_early_access")
        val base = liveSection(sections(AppEdition.FREE, offer = FaqLiveOffer.None)).entries.map { it.id }
        assertEquals(20, base.size)
        for (offer in freeOffers) {
            val ids = liveSection(sections(AppEdition.FREE, offer = offer)).entries.map { it.id }
            // 除了視狀態加上的那兩題，其餘題目與順序都一樣
            assertEquals(base, ids.filterNot { it in optional }, "$offer")
        }
        assertEquals(21, liveSection(sections(AppEdition.FREE, offer = newUser)).entries.size)
        assertEquals(21, liveSection(sections(AppEdition.FREE, offer = earlyUser)).entries.size)
    }

    /**
     * 既有功能 17 D10 起免費、docs/28 §9.1 不回收：直播賣什麼都不可以讓這些題目的答案改變。
     */
    @Test
    fun existingAnswersDoNotDependOnSelling() {
        val purchaseIds = sections(AppEdition.FREE, offer = newUser)
            .first { it.titleRes == R.string.faq_section_purchase }.entries.map { it.id }.toSet()
        fun answers(offer: FaqLiveOffer) = sections(AppEdition.FREE, offer = offer)
            .filter { it.titleRes != R.string.faq_section_live }
            .flatMap { it.entries }
            .filter { it.id !in purchaseIds }
            .associate { it.id to it.answerRes }
        for (offer in freeOffers) assertEquals(answers(FaqLiveOffer.None), answers(offer), "$offer")
    }

    /** 講「要買 Pro」的舊答案與 free_720p 已不再引用（字串先留在 19 語檔裡）。 */
    @Test
    fun retiredProAnswersAreNeverShown() {
        val retired = setOf(
            "faq_a_home_card_modes", "faq_a_remote_goes_local", "faq_a_away_from_home", "faq_a_pro_quality",
            "faq_a_perf_overlay_numbers", "faq_a_hevc_hdr_unavailable", "faq_a_pip", "faq_a_external_display",
            "faq_a_android_tv", "faq_a_feedback", "faq_a_free_720p",
        )
        for ((edition, copilot, offer) in states) {
            val used = sections(edition, copilot, offer).flatMap { it.entries }.map { names[it.answerRes] }
            assertTrue(used.none { it in retired }, "還在用舊答案：${used.filter { it in retired }}")
            assertFalse("free_720p" in ids(sections(edition, copilot, offer)))
        }
    }

    @Test
    fun androidTvAnswerFollowsEdition() {
        fun tvAnswer(edition: AppEdition) = sections(edition, offer = FaqLiveOffer.None)
            .flatMap { it.entries }.first { it.id == "android_tv" }.answerRes
        assertEquals(R.string.faq_a_android_tv_free, tvAnswer(AppEdition.FREE))
        assertEquals(R.string.faq_a_android_tv_paid, tvAnswer(AppEdition.PAID))
    }

    @Test
    fun liveActionsNeverStartAStream() {
        for ((edition, copilot, offer) in states) {
            val actions = liveSection(sections(edition, copilot, offer)).entries.mapNotNull { it.action }
            assertTrue(actions.none { it is FaqAction.Navigate && it.route.startsWith("live/setup") })
        }
    }
}
