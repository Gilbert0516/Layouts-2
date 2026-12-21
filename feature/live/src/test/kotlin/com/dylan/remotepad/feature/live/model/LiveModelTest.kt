package com.dylan.remotepad.feature.live.model

import com.dylan.remotepad.core.live.api.Corner
import com.dylan.remotepad.core.live.api.DegradeCause
import com.dylan.remotepad.core.live.api.DegradeStep
import com.dylan.remotepad.core.live.api.LiveOrientation
import com.dylan.remotepad.core.live.api.LivePlan
import com.dylan.remotepad.core.live.api.LiveQuality
import com.dylan.remotepad.core.live.api.LiveState
import com.dylan.remotepad.core.live.api.LiveStats
import com.dylan.remotepad.core.live.api.NormRect
import com.dylan.remotepad.core.live.api.OutputStatus
import com.dylan.remotepad.core.live.api.PublishError
import com.dylan.remotepad.core.live.api.PublishPhase
import com.dylan.remotepad.core.live.api.SceneKind
import com.dylan.remotepad.core.live.platform.AdviceAction
import com.dylan.remotepad.core.live.platform.PlatformEntry
import com.dylan.remotepad.core.live.platform.PlatformTier
import java.util.Locale
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

class LiveHealthRulesTest {

    private fun active(
        vararg phases: PublishPhase,
        recording: Boolean = false,
        hostConnected: Boolean = true,
    ) = LiveState.Active(
        startedAtElapsedMs = 0L,
        outputs = phases.mapIndexed { i, p -> OutputStatus("d$i", "twitch", p) },
        recording = recording,
        scene = SceneKind.LIVE,
        privacyCover = false,
        hostConnected = hostConnected,
    )

    @Test
    fun armedAndPreparingAreStarting() {
        assertEquals(LiveHealth.STARTING, LiveHealthRules.health(LiveState.Armed(LivePlan(emptyList(), true)), LiveStats()))
        assertEquals(LiveHealth.STARTING, LiveHealthRules.health(LiveState.Preparing, LiveStats()))
    }

    @Test
    fun publishingIsGood() {
        assertEquals(LiveHealth.GOOD, LiveHealthRules.health(active(PublishPhase.PUBLISHING), LiveStats()))
        assertEquals(LiveVerdict.SMOOTH, LiveHealthRules.verdict(active(PublishPhase.PUBLISHING), LiveStats()))
    }

    @Test
    fun recordOnlyWithoutOutputsIsGood() {
        val state = active(recording = true)
        assertEquals(LiveHealth.GOOD, LiveHealthRules.health(state, LiveStats()))
        assertEquals(LiveVerdict.SMOOTH, LiveHealthRules.verdict(state, LiveStats()))
    }

    @Test
    fun reconnectingOrDegradedTurnsCapsuleYellow() {
        assertEquals(LiveHealth.DEGRADED, LiveHealthRules.health(active(PublishPhase.RECONNECTING), LiveStats()))
        val stats = LiveStats(degradeStep = DegradeStep.BITRATE_REDUCED, degradeCause = DegradeCause.NETWORK)
        assertEquals(LiveHealth.DEGRADED, LiveHealthRules.health(active(PublishPhase.PUBLISHING), stats))
        assertEquals(LiveVerdict.NETWORK_BITRATE, LiveHealthRules.verdict(active(PublishPhase.PUBLISHING), stats))
    }

    @Test
    fun allFailedIsRed() {
        val state = active(PublishPhase.FAILED, PublishPhase.FAILED)
        assertEquals(LiveHealth.FAILED, LiveHealthRules.health(state, LiveStats()))
    }

    @Test
    fun oneOfTwoFailedIsYellow() {
        val state = active(PublishPhase.PUBLISHING, PublishPhase.FAILED)
        assertEquals(LiveHealth.DEGRADED, LiveHealthRules.health(state, LiveStats()))
        assertEquals(LiveVerdict.SOME_OUTPUT_FAILED, LiveHealthRules.verdict(state, LiveStats()))
    }

    @Test
    fun verdictPriority() {
        val failedRecording = active(PublishPhase.FAILED, recording = true, hostConnected = false)
        assertEquals(LiveVerdict.ONLY_RECORDING, LiveHealthRules.verdict(failedRecording, LiveStats()))
        val hostAway = active(PublishPhase.RECONNECTING, hostConnected = false)
        assertEquals(LiveVerdict.HOST_AWAY, LiveHealthRules.verdict(hostAway, LiveStats()))
        assertEquals(LiveVerdict.CONNECTING, LiveHealthRules.verdict(active(PublishPhase.CONNECTING), LiveStats()))
    }

    @Test
    fun thermalSteps() {
        val stats = LiveStats(degradeStep = DegradeStep.FPS_HALVED, degradeCause = DegradeCause.THERMAL)
        assertEquals(LiveVerdict.THERMAL_FPS, LiveHealthRules.verdict(active(PublishPhase.PUBLISHING), stats))
        val off = LiveStats(degradeStep = DegradeStep.CAMERA_OFF, degradeCause = DegradeCause.THERMAL)
        assertEquals(LiveVerdict.THERMAL_CAMERA_OFF, LiveHealthRules.verdict(active(PublishPhase.PUBLISHING), off))
    }
}

class CameraPlacementTest {

    private fun near(a: Float, b: Float) = abs(a - b) < 1e-4f

    @Test
    fun snapKeepsEqualPixelMargins() {
        val rect = NormRect(0.4f, 0.4f, 0.64f, 0.7f)
        val snapped = CameraPlacement.snap(rect, Corner.BOTTOM_RIGHT, LiveOrientation.LANDSCAPE)
        val marginRightPx = (1f - snapped.right) * 1920f
        val marginBottomPx = (1f - snapped.bottom) * 1080f
        assertTrue(abs(marginRightPx - marginBottomPx) < 0.5f, "right=$marginRightPx bottom=$marginBottomPx")
        assertTrue(near(snapped.width, rect.width) && near(snapped.height, rect.height))
    }

    @Test
    fun cornerOfUsesCenter() {
        assertEquals(Corner.TOP_LEFT, CameraPlacement.cornerOf(NormRect(0f, 0f, 0.2f, 0.2f)))
        assertEquals(Corner.BOTTOM_RIGHT, CameraPlacement.cornerOf(NormRect(0.74f, 0.66f, 0.98f, 0.96f)))
        assertEquals(Corner.BOTTOM_LEFT, CameraPlacement.cornerOf(NormRect(0.05f, 0.6f, 0.3f, 0.9f)))
    }

    @Test
    fun resizeKeepsPixelAspectAndCorner() {
        val rect = NormRect(0.74f, 0.66f, 0.98f, 0.96f)
        val before = rect.width * 1920f / (rect.height * 1080f)
        val bigger = CameraPlacement.resize(rect, 0.4f, LiveOrientation.LANDSCAPE)
        val after = bigger.width * 1920f / (bigger.height * 1080f)
        assertTrue(abs(before - after) < 0.01f)
        assertEquals(Corner.BOTTOM_RIGHT, CameraPlacement.cornerOf(bigger))
        assertTrue(bigger.right <= 1f && bigger.bottom <= 1f && bigger.left >= 0f && bigger.top >= 0f)
    }

    @Test
    fun resizeClampsToRangeAndCanvas() {
        val rect = NormRect(0.05f, 0.40f, 0.95f, 0.72f)
        val tiny = CameraPlacement.resize(rect, 0.01f, LiveOrientation.PORTRAIT)
        assertTrue(near(tiny.width, CameraPlacement.widthRange(LiveOrientation.PORTRAIT).start))
        // 很高的小窗在橫式畫布上放大到極限，高度不能超出畫布
        val tall = NormRect(0.1f, 0.1f, 0.2f, 0.9f)
        val big = CameraPlacement.resize(tall, 0.45f, LiveOrientation.LANDSCAPE)
        assertTrue(big.bottom <= 1f && big.top >= 0f)
    }

    @Test
    fun moveStaysInside() {
        val rect = NormRect(0.8f, 0.8f, 0.95f, 0.95f)
        val moved = CameraPlacement.move(rect, 0.5f, 0.5f)
        assertTrue(near(moved.right, 1f) && near(moved.bottom, 1f))
        val back = CameraPlacement.move(rect, -2f, -2f)
        assertTrue(near(back.left, 0f) && near(back.top, 0f))
    }
}

class SetupRulesTest {

    @Test
    fun homeEntryHasModeStep() {
        val nav = SetupNavigator(SetupEntry.HOME)
        assertEquals(SetupStep.MODE, nav.current)
        assertEquals(4, nav.totalSteps)
        assertEquals(1, nav.indicatorStep)
        assertFalse(nav.canGoBack)
    }

    @Test
    fun panelEntryStartsAtPlatform() {
        val nav = SetupNavigator(SetupEntry.PANEL)
        assertEquals(SetupStep.PLATFORM, nav.current)
        assertEquals(3, nav.totalSteps)
        assertEquals(1, nav.indicatorStep)
    }

    @Test
    fun skippingKeyGoesBackToPlatform() {
        val nav = SetupNavigator(SetupEntry.PANEL)
        nav.goTo(SetupStep.CHECK)
        assertEquals(3, nav.indicatorStep)
        assertTrue(nav.back())
        assertEquals(SetupStep.PLATFORM, nav.current)
        assertFalse(nav.back())
    }

    @Test
    fun resetReturnsToFirst() {
        val nav = SetupNavigator(SetupEntry.HOME)
        nav.goTo(SetupStep.PLATFORM)
        nav.goTo(SetupStep.KEY)
        nav.reset()
        assertEquals(SetupStep.MODE, nav.current)
    }

    @Test
    fun urlRules() {
        assertEquals(UrlProblem.EMPTY, StreamUrlRules.check("  ", tlsOnly = false))
        assertEquals(UrlProblem.NOT_RTMP, StreamUrlRules.check("https://twitch.tv", tlsOnly = false))
        assertEquals(UrlProblem.NOT_RTMP, StreamUrlRules.check("rtmp://", tlsOnly = false))
        assertEquals(UrlProblem.NEEDS_RTMPS, StreamUrlRules.check("rtmp://fa723.global-contribute.live-video.net/app", tlsOnly = true))
        assertEquals(UrlProblem.HAS_SPACES, StreamUrlRules.check("rtmp://a b/app", tlsOnly = false))
        assertNull(StreamUrlRules.check(" rtmps://live.example.com:443/app ", tlsOnly = true))
        assertNull(StreamUrlRules.check("RTMP://live.example.com/app", tlsOnly = false))
    }

    @Test
    fun keyRules() {
        assertTrue(StreamUrlRules.keyOk("live_123_abc"))
        assertFalse(StreamUrlRules.keyOk(""))
        assertFalse(StreamUrlRules.keyOk("abc def"))
    }

    @Test
    fun displayHostDropsPath() {
        assertEquals("live.example.com:443", StreamUrlRules.displayHost("rtmps://live.example.com:443/app/secret"))
    }

    @Test
    fun qualityCapsFollowPlatform() {
        val capped = PlatformEntry(id = "x", name = "X", tier = PlatformTier.TEMPLATE, maxShortSide = 720, maxFps = 30)
        assertEquals(listOf(LiveQuality.Q720P30), QualityRules.allowedFor(capped))
        assertEquals(LiveQuality.entries, QualityRules.allowedFor(null))
    }
}

class LiveFormatTest {

    @Test
    fun duration() {
        assertEquals("0:00", LiveFormat.duration(-5))
        assertEquals("1:05", LiveFormat.duration(65_400))
        assertEquals("1:02:03", LiveFormat.duration(3_723_000))
    }

    @Test
    fun bitrate() {
        assertEquals("850" to false, LiveFormat.bitrate(850, Locale.US))
        assertEquals("3.2" to true, LiveFormat.bitrate(3200, Locale.US))
    }

    @Test
    fun percentKeepsOneDecimal() {
        assertEquals("0.3", LiveFormat.percent(0.003f, Locale.US))
        assertEquals(150, LiveFormat.gainPercent(1.5f))
    }

    @Test
    fun everyErrorHasAnAction() {
        // 動作清單以 core 的 PublishErrorAdvice 為準（docs/33 §4.6），feature 只調整一鍵目的地與門檻
        PublishError.entries.forEach { error ->
            assertTrue(OutputFixRules.actions(error, platform = null, oneClick = false, hasRequirementText = false).isNotEmpty())
        }
        assertEquals(
            AdviceAction.REPASTE_KEY,
            OutputFixRules.actions(PublishError.REJECTED, null, oneClick = false, hasRequirementText = false).first(),
        )
    }
}
