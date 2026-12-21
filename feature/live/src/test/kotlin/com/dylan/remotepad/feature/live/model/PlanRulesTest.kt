package com.dylan.remotepad.feature.live.model

import com.dylan.remotepad.core.live.api.LiveOrientation
import com.dylan.remotepad.core.live.api.NormRect
import com.dylan.remotepad.core.live.platform.LiveDestination
import com.dylan.remotepad.core.live.platform.PlatformEntry
import com.dylan.remotepad.core.live.platform.PlatformTier
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

class PlanRulesTest {

    private fun dest(id: String, platform: String = "twitch", account: String? = null) =
        LiveDestination(id = id, platformId = platform, label = id, url = "rtmp://x/app", accountId = account)

    private fun platform(id: String, maxKbps: Int = 6000, freshKey: Boolean = false) =
        PlatformEntry(id = id, name = id, tier = PlatformTier.TEMPLATE, maxBitrateKbps = maxKbps, keyChangesEachStream = freshKey)

    @Test
    fun oneClickReadyLooksAtAccountNotKey() {
        val d = dest("a", account = "acc1")
        // hasKey 對一鍵目的地一律是 false：不能拿它判斷
        assertTrue(PlanRules.isReady(d, hasKey = false, accountIds = setOf("acc1")))
        assertFalse(PlanRules.isReady(d, hasKey = true, accountIds = emptySet()))
        assertTrue(PlanRules.needsLogin(d, emptySet()))
        assertFalse(PlanRules.needsLogin(d, setOf("acc1")))
    }

    @Test
    fun pastedKeyReadyLooksAtKey() {
        val d = dest("a")
        assertTrue(PlanRules.isReady(d, hasKey = true, accountIds = emptySet()))
        assertFalse(PlanRules.isReady(d, hasKey = false, accountIds = setOf("x")))
        assertFalse(PlanRules.needsLogin(d, emptySet()))
    }

    @Test
    fun extraCandidatesKeepFreshKeyPlatformsAndDropPlanned() {
        val all = listOf(dest("main"), dest("noKey", "kick"), dest("tiktok", "tiktok"), dest("ok", "youtube"))
        val platforms = mapOf("tiktok" to platform("tiktok", freshKey = true), "kick" to platform("kick"), "youtube" to platform("youtube"))
        val ready = { d: LiveDestination -> d.id == "ok" || d.id == "main" }
        val result = PlanRules.extraCandidates(all, setOf("main"), ready) { platforms[it] }.map { it.id }
        // 沒金鑰的 Kick 不列；TikTok 雖然沒有可用的金鑰，但每場換金鑰，第 3 步會請使用者貼
        assertEquals(listOf("tiktok", "ok"), result)
    }

    @Test
    fun toggleSecondIsExclusive() {
        assertEquals("b", PlanRules.toggleSecond("a", null, "b", on = true))
        assertEquals("c", PlanRules.toggleSecond("a", "b", "c", on = true))
        assertNull(PlanRules.toggleSecond("a", "b", "b", on = false))
        // 關掉一個不是目前第二個的：維持原樣
        assertEquals("b", PlanRules.toggleSecond("a", "b", "c", on = false))
        // 主平台不能同時當第二個
        assertEquals("b", PlanRules.toggleSecond("a", "b", "a", on = true))
    }

    @Test
    fun dualNeverDuplicatesMain() {
        assertNull(PlanRules.effectiveDual("a", listOf("a", "b")))
        assertEquals("c", PlanRules.effectiveDual("c", listOf("a")))
        assertEquals(3, PlanRules.outputCount(listOf("a", "b"), "c"))
        assertEquals(2, PlanRules.outputCount(listOf("a", "b", "a"), "b"))
    }

    @Test
    fun kickWarningOnlyWhenSimulcasting() {
        assertFalse(PlanRules.kickSimulcastWarning(listOf("kick"), outputs = 1))
        assertTrue(PlanRules.kickSimulcastWarning(listOf("twitch", "kick"), outputs = 2))
        assertFalse(PlanRules.kickSimulcastWarning(listOf("twitch", "youtube"), outputs = 2))
    }

    @Test
    fun twitchOnlyOverlayNeedsAnotherPlatform() {
        assertFalse(PlanRules.overlayTwitchOnly(listOf("twitch")))
        assertFalse(PlanRules.overlayTwitchOnly(listOf("twitch", "twitch")))
        assertTrue(PlanRules.overlayTwitchOnly(listOf("twitch", "youtube")))
        assertFalse(PlanRules.overlayTwitchOnly(listOf("kick", "youtube")))
    }

    @Test
    fun uplinkCheckCountsEveryOutput() {
        // 一路 3000 kbps：(3000 + 160) × 2 × 1.25 = 7900
        assertTrue(PlanRules.uplinkShortForOutputs(7800, 3000, 2))
        assertFalse(PlanRules.uplinkShortForOutputs(8000, 3000, 2))
        // 一路時交給引擎自己的檢查；量不到上行不下結論
        assertFalse(PlanRules.uplinkShortForOutputs(1000, 3000, 1))
        assertFalse(PlanRules.uplinkShortForOutputs(null, 3000, 3))
    }

    @Test
    fun bitrateMaxIsTheStrictestPlatform() {
        assertEquals(6000, PlanRules.bitrateMax(listOf(platform("twitch", 6000), platform("kick", 8000))))
        assertEquals(8000, PlanRules.bitrateMax(emptyList()))
        assertEquals(PlanRules.MIN_MANUAL_KBPS, PlanRules.bitrateMax(listOf(platform("odd", 100))))
    }

    @Test
    fun parseBitrateKeepsToRange() {
        assertEquals(4500, PlanRules.parseBitrate(" 4500 ", 6000))
        assertNull(PlanRules.parseBitrate("6500", 6000))
        assertNull(PlanRules.parseBitrate("100", 6000))
        assertNull(PlanRules.parseBitrate("abc", 6000))
    }

    @Test
    fun dualOrientationFlips() {
        assertEquals(LiveOrientation.PORTRAIT, PlanRules.dualOrientation(LiveOrientation.LANDSCAPE))
        assertEquals(LiveOrientation.LANDSCAPE, PlanRules.dualOrientation(LiveOrientation.PORTRAIT))
    }
}

class SetupNavigatorReturnTest {

    @Test
    fun returnToPopsBackToTheEarlierCheck() {
        val nav = SetupNavigator(SetupEntry.PANEL)
        nav.goTo(SetupStep.KEY)
        nav.goTo(SetupStep.CHECK)
        // 第 3 步「再加一個平台」：再走一次第 1、2 步
        nav.goTo(SetupStep.PLATFORM)
        nav.goTo(SetupStep.KEY)
        nav.returnTo(SetupStep.CHECK)
        assertEquals(SetupStep.CHECK, nav.current)
        // 之後按返回回到加平台之前的第 2 步，不是剛剛那個平台的
        assertTrue(nav.back())
        assertEquals(SetupStep.KEY, nav.current)
        assertTrue(nav.back())
        assertEquals(SetupStep.PLATFORM, nav.current)
        assertFalse(nav.back())
    }

    @Test
    fun returnToMissingStepActsLikeGoTo() {
        val nav = SetupNavigator(SetupEntry.PANEL)
        nav.returnTo(SetupStep.CHECK)
        assertEquals(SetupStep.CHECK, nav.current)
        assertTrue(nav.back())
        assertEquals(SetupStep.PLATFORM, nav.current)
    }
}

class ChatPlacementTest {

    @Test
    fun chatResizeUsesItsOwnRangeAndStaysInCorner() {
        val rect = NormRect(0.02f, 0.55f, 0.30f, 0.95f)
        val wider = CameraPlacement.resize(rect, 0.9f, LiveOrientation.LANDSCAPE, CameraPlacement.chatWidthRange(LiveOrientation.LANDSCAPE))
        assertEquals(0.50f, wider.width, 0.001f)
        assertEquals(CameraPlacement.cornerOf(rect), CameraPlacement.cornerOf(wider))
        assertTrue(wider.bottom <= 1f && wider.top >= 0f)
    }
}
