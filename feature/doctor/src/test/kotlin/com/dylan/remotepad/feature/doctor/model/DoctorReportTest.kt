package com.dylan.remotepad.feature.doctor.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DoctorReportTest {

    private val strings = mapOf(
        TITLE_NETWORK to "Phone network",
        DETAIL_NETWORK to "Wi-Fi, %s",
        TITLE_SUBNET to "Same network as the console",
        DETAIL_SUBNET to "Phone %s and console %s are on different subnets",
        FIX_SUBNET to "Put both devices on the same router.",
        TITLE_LINK to "Console wired or wireless",
        DETAIL_LINK to "Not reported by this console",
    )

    private val resolver: (Int) -> String = { res -> strings.getValue(res) }

    private val rttStrings = mapOf(DETAIL_RTT to "Average %1\$s ms, jitter %2\$s ms, %3\$d of %4\$d lost")

    /**
     * RTT 那一列的模板後兩個佔位是 %d，參數必須是 Int。
     * 之前傳字串進去，配對完成、量得到 RTT 的機器一進連線醫生就 IllegalFormatConversionException。
     */
    @Test
    fun `integer placeholders take integer args`() {
        val item = CheckItem(
            id = "rtt",
            status = CheckStatus.PASS,
            titleRes = TITLE_NETWORK,
            detailRes = DETAIL_RTT,
            detailArgs = listOf("12.0", "1.5", 0, 5),
        )
        assertEquals(
            "Average 12.0 ms, jitter 1.5 ms, 0 of 5 lost",
            item.detailText { res -> rttStrings.getValue(res) },
        )
    }

    private val report = DoctorReport(
        items = listOf(
            CheckItem(
                id = "phone_network",
                status = CheckStatus.PASS,
                titleRes = TITLE_NETWORK,
                detailRes = DETAIL_NETWORK,
                detailArgs = listOf("5 GHz"),
            ),
            CheckItem(
                id = "same_subnet",
                status = CheckStatus.FAIL,
                titleRes = TITLE_SUBNET,
                detailRes = DETAIL_SUBNET,
                detailArgs = listOf("192.168.1.20", "192.168.2.30"),
                fixRes = FIX_SUBNET,
                value = "12 ms",
            ),
            CheckItem(
                id = "console_link",
                status = CheckStatus.SKIPPED,
                titleRes = TITLE_LINK,
                detailRes = DETAIL_LINK,
            ),
        ),
        generatedAt = 1_757_000_000_000L,
        hostNickname = "Living room",
    )

    @Test
    fun `detail arguments are substituted`() {
        assertEquals("Wi-Fi, 5 GHz", report.items[0].detailText(resolver))
        assertEquals(
            "Phone 192.168.1.20 and console 192.168.2.30 are on different subnets",
            report.items[1].detailText(resolver),
        )
        assertEquals("Not reported by this console", report.items[2].detailText(resolver))
    }

    @Test
    fun `issue count counts warnings and failures only`() {
        assertEquals(1, report.issueCount())
        assertEquals(CheckStatus.FAIL, report.summary())

        val warnOnly = report.copy(
            items = listOf(report.items[0].copy(status = CheckStatus.WARN), report.items[2]),
        )
        assertEquals(1, warnOnly.issueCount())
        assertEquals(CheckStatus.WARN, warnOnly.summary())

        val clean = report.copy(items = listOf(report.items[0], report.items[2]))
        assertEquals(0, clean.issueCount())
        assertEquals(CheckStatus.PASS, clean.summary())
    }

    @Test
    fun `json carries status detail and fix for every item`() {
        val json = report.toJson(resolver)
        // 三欄都在，每一項各一次（02 §7）
        assertEquals(3, json.split("\"status\":").size - 1)
        assertEquals(3, json.split("\"detail\":").size - 1)
        assertEquals(3, json.split("\"fix\":").size - 1)

        assertTrue(json.contains("\"id\":\"phone_network\""))
        assertTrue(json.contains("\"status\":\"PASS\""))
        assertTrue(json.contains("\"status\":\"FAIL\""))
        assertTrue(json.contains("\"status\":\"SKIPPED\""))
        assertTrue(json.contains("\"detail\":\"Wi-Fi, 5 GHz\""))
        assertTrue(json.contains("\"fix\":\"Put both devices on the same router.\""))
        // 沒有修法的項目要明確寫 null，不是漏欄位
        assertTrue(json.contains("\"fix\":null"))
        assertTrue(json.contains("\"value\":\"12 ms\""))
        assertTrue(json.contains("\"host\":\"Living room\""))
        assertTrue(json.contains("\"generatedAt\":1757000000000"))
        assertTrue(json.contains("\"issues\":1"))
    }

    @Test
    fun `json escapes quotes and newlines`() {
        val tricky = DoctorReport(
            items = listOf(
                CheckItem(
                    id = "x",
                    status = CheckStatus.PASS,
                    titleRes = TITLE_LINK,
                    detailRes = DETAIL_LINK,
                ),
            ),
            generatedAt = 0L,
            hostNickname = "say \"hi\"\nnow",
        )
        val json = tricky.toJson(resolver)
        assertTrue(json.contains("\"host\":\"say \\\"hi\\\"\\nnow\""))
        assertFalse(json.contains("\"host\":\"say \"hi\""))
    }

    @Test
    fun `plain text numbers every row and marks the fix`() {
        val labels = ReportLabels(
            title = "Connection doctor",
            consoleLabel = "Console",
            generatedLabel = "Generated",
            generatedValue = "6 Sep 2026, 10:00",
            summary = "1 issue",
            fixLabel = "Fix",
        )
        val text = report.toPlainText(resolver, labels)
        assertTrue(text.startsWith("Connection doctor"))
        assertTrue(text.contains("Console: Living room"))
        assertTrue(text.contains("Generated: 6 Sep 2026, 10:00"))
        assertTrue(text.contains("1 issue"))
        assertTrue(text.contains("01 [PASS] Phone network"))
        assertTrue(text.contains("02 [FAIL] Same network as the console"))
        assertTrue(text.contains("03 [SKIPPED] Console wired or wireless"))
        assertTrue(text.contains("Fix: Put both devices on the same router."))
        assertTrue(text.contains("12 ms"))
    }

    @Test
    fun `plain text without a nickname omits the console line`() {
        val text = report.copy(hostNickname = null).toPlainText(resolver, ReportLabels.Default)
        assertFalse(text.contains("Console:"))
        // 沒有帶格式化時間就退回時間戳，不會空一行
        assertTrue(text.contains("Generated: 1757000000000"))
    }

    /**
     * 分享診斷記錄時附的醫生摘要只能有 id 與燈號：子網段那一列的說明帶著兩個內網位址、
     * 數值欄也可能是公網位址，遠端診斷那份遮罩過了，這裡不能從後門漏出去。
     */
    @Test
    fun `status summary carries ids and statuses but no details`() {
        val summary = report.statusSummary()
        assertEquals("phone_network: PASS\nsame_subnet: FAIL\nconsole_link: SKIPPED", summary)
        assertFalse(summary.contains("192.168"))
        assertFalse(summary.contains("12 ms"))
    }

    private companion object {
        const val TITLE_NETWORK = 1
        const val DETAIL_NETWORK = 2
        const val TITLE_SUBNET = 3
        const val DETAIL_SUBNET = 4
        const val FIX_SUBNET = 5
        const val TITLE_LINK = 6
        const val DETAIL_LINK = 7
        const val DETAIL_RTT = 8
    }
}
