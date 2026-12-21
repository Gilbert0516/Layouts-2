package com.dylan.remotepad.core.live.engine.scene

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import org.junit.Test

class SlotCacheTest {

    /** 假的點陣圖：只有大小。 */
    private class Fake(val bytes: Long)

    private fun cache(budget: Long = Long.MAX_VALUE) = SlotCache<Fake>(budget) { it.bytes }

    @Test
    fun sameKeyReusesValueAndVersion() {
        val c = cache()
        var renders = 0
        c.beginPass()
        val a = c.get("card.brb.1280x720", "Be right back") { renders++; Fake(10) }
        c.beginPass()
        val b = c.get("card.brb.1280x720", "Be right back") { renders++; Fake(10) }
        assertEquals(1, renders)
        assertEquals(a.version, b.version)
        assertSame(a.value, b.value)
    }

    @Test
    fun changedTextBumpsVersion() {
        val c = cache()
        c.beginPass()
        val a = c.get("card.brb.1280x720", "Be right back") { Fake(10) }
        c.beginPass()
        val b = c.get("card.brb.1280x720", "Back in 5") { Fake(10) }
        assertNotEquals(a.version, b.version)
        assertTrue(b.version > a.version)
        // 改回去也是新內容、新版本（合成器只認 version 變了沒）
        c.beginPass()
        val again = c.get("card.brb.1280x720", "Be right back") { Fake(10) }
        assertTrue(again.version > b.version)
    }

    @Test
    fun twoCanvasesKeepTheirOwnSlots() {
        // 雙格式時兩張畫布輪流組：互不洗掉對方的版本
        val c = cache()
        var renders = 0
        repeat(5) {
            c.beginPass()
            c.get("watermark.1280x720", 21) { renders++; Fake(1) }
            c.get("watermark.720x1280", 21) { renders++; Fake(1) }
        }
        assertEquals(2, renders)
    }

    @Test
    fun failedRenderIsCachedAndNotRetried() {
        val c = cache()
        var renders = 0
        repeat(3) {
            c.beginPass()
            val e = c.get("custom.a.1280x720", "broken.png@0") { renders++; null }
            assertNull(e.value)
        }
        assertEquals(1, renders)
    }

    @Test
    fun throwingRenderBecomesNull() {
        val c = cache()
        c.beginPass()
        val e = c.get("custom.a.1280x720", "k") { error("decode failed") }
        assertNull(e.value)
    }

    @Test
    fun overBudgetEvictsLeastRecentlyUsedButNotCurrentPass() {
        val c = cache(budget = 25)
        c.beginPass()
        c.get("old", 1) { Fake(10) }
        c.beginPass()
        c.get("mid", 1) { Fake(10) }
        c.beginPass()
        c.get("new1", 1) { Fake(10) }
        // 30 > 25：丟最舊的 old
        assertFalse(c.contains("old"))
        assertTrue(c.contains("mid"))
        assertTrue(c.contains("new1"))
        c.get("new2", 1) { Fake(10) }
        // 這一輪用到的 new1、new2 都留著，丟 mid；就算超過預算也不丟這一輪的
        assertFalse(c.contains("mid"))
        assertTrue(c.contains("new1") && c.contains("new2"))
    }

    @Test
    fun clearDropsEverything() {
        val c = cache()
        c.beginPass()
        c.get("a", 1) { Fake(1) }
        c.clear()
        assertEquals(0, c.size)
    }
}
