package com.dylan.remotepad.home

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CompatNoticeFirmwareTest {

    private val ps5v905 = ConsoleFirmware(isPs5 = true, systemVersion = "09050001")
    private val ps4v1100 = ConsoleFirmware(isPs5 = false, systemVersion = "11000000")

    @Test
    fun `no firmware field always shows`() {
        assertTrue(compatNoticeApplies(null, listOf(ps4v1100)))
        assertTrue(compatNoticeApplies("", listOf(ps4v1100)))
        assertTrue(compatNoticeApplies("garbage, 1.2.3", listOf(ps4v1100)))
    }

    @Test
    fun `no paired consoles always shows`() {
        assertTrue(compatNoticeApplies("ps5:9.05", emptyList()))
    }

    @Test
    fun `major prefix matches all minors`() {
        assertTrue(compatNoticeApplies("9", listOf(ps5v905)))
        assertFalse(compatNoticeApplies("10", listOf(ps5v905)))
    }

    @Test
    fun `major minor prefix`() {
        assertTrue(compatNoticeApplies("9.05", listOf(ps5v905)))
        assertTrue(compatNoticeApplies("9.5", listOf(ps5v905)))
        assertFalse(compatNoticeApplies("9.06", listOf(ps5v905)))
    }

    @Test
    fun `range is inclusive`() {
        assertTrue(compatNoticeApplies("9.00-9.05", listOf(ps5v905)))
        assertTrue(compatNoticeApplies("9.05-10", listOf(ps5v905)))
        assertFalse(compatNoticeApplies("8.00-9.04", listOf(ps5v905)))
        // 反向區間當作寫錯，忽略 → 沒有有效條件 → 照常顯示
        assertTrue(compatNoticeApplies("10-9", listOf(ps5v905)))
    }

    @Test
    fun `generation prefix filters console`() {
        assertFalse(compatNoticeApplies("ps4:9.05", listOf(ps5v905)))
        assertTrue(compatNoticeApplies("PS5:9.05", listOf(ps5v905)))
        assertTrue(compatNoticeApplies("ps4:9.05, ps4:11", listOf(ps5v905, ps4v1100)))
    }

    @Test
    fun `raw system version and unpadded host`() {
        assertTrue(compatNoticeApplies("09050001", listOf(ps5v905)))
        assertFalse(compatNoticeApplies("09050002", listOf(ps5v905)))
        assertTrue(compatNoticeApplies("8.05", listOf(ConsoleFirmware(true, "8050001"))))
    }

    @Test
    fun `unknown host version counts as affected`() {
        assertTrue(compatNoticeApplies("ps5:12", listOf(ConsoleFirmware(true, ""))))
        assertTrue(compatNoticeApplies("ps5:12", listOf(ps5v905, ConsoleFirmware(true, "unknown"))))
    }

    @Test
    fun `parse ranges`() {
        assertEquals(
            listOf(FirmwareRange(true, 9_000_000L, 9_059_999L)),
            parseFirmwareRanges("ps5:9.00-9.05"),
        )
        assertEquals(7_020_001L, normalizeSystemVersion("7020001"))
    }
}
