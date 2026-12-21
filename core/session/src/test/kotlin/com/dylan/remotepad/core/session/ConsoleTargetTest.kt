package com.dylan.remotepad.core.session

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ConsoleTargetTest {

    @Test
    fun `fifth generation versions map to PS5 targets`() {
        assertEquals(ConsoleTarget.PS5_1, ConsoleTarget.fromSystemVersion("08500000", isPs5 = true))
        assertEquals(ConsoleTarget.PS5_1, ConsoleTarget.fromSystemVersion("8050001", isPs5 = true))
        assertEquals(ConsoleTarget.PS5_UNKNOWN, ConsoleTarget.fromSystemVersion("8050000", isPs5 = true))
    }

    @Test
    fun `fourth generation versions map by firmware band`() {
        assertEquals(ConsoleTarget.PS4_10, ConsoleTarget.fromSystemVersion("08000000", isPs5 = false))
        assertEquals(ConsoleTarget.PS4_9, ConsoleTarget.fromSystemVersion("07020001", isPs5 = false))
        assertEquals(ConsoleTarget.PS4_8, ConsoleTarget.fromSystemVersion("06500000", isPs5 = false))
        assertEquals(ConsoleTarget.PS4_UNKNOWN, ConsoleTarget.fromSystemVersion("", isPs5 = false))
        assertEquals(ConsoleTarget.PS4_UNKNOWN, ConsoleTarget.fromSystemVersion("unknown", isPs5 = false))
    }

    @Test
    fun `a high version without the fifth generation marker stays on the fourth generation path`() {
        assertEquals(ConsoleTarget.PS4_10, ConsoleTarget.fromSystemVersion("08500000", isPs5 = false))
    }

    @Test
    fun `isPs5 follows the native value bands`() {
        assertTrue(ConsoleTarget.PS5_1.isPs5)
        assertTrue(ConsoleTarget.PS5_UNKNOWN.isPs5)
        assertFalse(ConsoleTarget.PS4_10.isPs5)
    }

    @Test
    fun `fromNative round trips every entry`() {
        ConsoleTarget.entries.forEach {
            assertEquals(it, ConsoleTarget.fromNative(it.nativeValue))
        }
    }

    @Test
    fun `atoi follows C semantics`() {
        assertEquals(8_500_000, ConsoleTarget.atoi("08500000"))
        assertEquals(7, ConsoleTarget.atoi(" 7.02"))
        assertEquals(0, ConsoleTarget.atoi("v9"))
        assertEquals(0, ConsoleTarget.atoi(""))
    }
}
