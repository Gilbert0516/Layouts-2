package com.dylan.remotepad.core.live.engine

import com.dylan.remotepad.core.live.api.CameraSettings
import com.dylan.remotepad.core.live.api.ChatOverlaySettings
import com.dylan.remotepad.core.live.api.CustomLayer
import com.dylan.remotepad.core.live.api.DegradeCause
import com.dylan.remotepad.core.live.api.DegradeStep
import com.dylan.remotepad.core.live.api.LiveError
import com.dylan.remotepad.core.live.api.LiveOrientation
import com.dylan.remotepad.core.live.api.LiveQuality
import com.dylan.remotepad.core.live.api.LiveSettings
import com.dylan.remotepad.core.live.api.NormRect
import com.dylan.remotepad.core.live.api.PreflightWarning
import com.dylan.remotepad.core.live.api.PublishError
import com.dylan.remotepad.core.live.api.ThermalLevel
import com.dylan.remotepad.core.session.ProFeature
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EffectiveSettingsTest {

    private val layouts: (LiveOrientation) -> List<LayoutTemplate> = { o ->
        when (o) {
            LiveOrientation.LANDSCAPE -> listOf(
                LayoutTemplate("full", o, needsOverlays = false),
                LayoutTemplate("pip", o, needsOverlays = true),
                LayoutTemplate("sidebar", o, needsOverlays = true),
            )
            LiveOrientation.PORTRAIT -> listOf(
                LayoutTemplate("stack", o, needsOverlays = true),
                LayoutTemplate("blur", o, needsOverlays = false),
            )
        }
    }

    private val pro = LiveSettings(
        quality = LiveQuality.Q1080P60,
        manualBitrateKbps = 7000,
        orientation = LiveOrientation.PORTRAIT,
        layoutId = "stack",
        camera = CameraSettings(enabled = true),
        chatOverlay = ChatOverlaySettings(enabled = true),
        alertsEnabled = true,
        customLayers = listOf(CustomLayer("a", text = "hi", rectLandscape = NormRect.FULL, rectPortrait = NormRect.FULL)),
        watermarkEnabled = false,
        replayBuffer = true,
        lastDestinationIds = listOf("a", "b"),
        dualDestinationId = "c",
    )

    @Test
    fun allAllowed_passesThrough() {
        val r = EffectiveSettings.resolve(pro, { true }, layouts)
        assertEquals(pro, r.settings)
        assertFalse(r.watermarkForced)
    }

    @Test
    fun nothingAllowed_clampsEverythingButQuality() {
        val r = EffectiveSettings.resolve(pro, { false }, layouts)
        val s = r.settings
        // 畫質不收費（docs/28 §9.2，2026-11-16 起）：檔位與手調碼率原樣通過
        assertEquals(LiveQuality.Q1080P60, s.quality)
        assertEquals(7000, s.manualBitrateKbps)
        assertEquals(LiveOrientation.LANDSCAPE, s.orientation)
        // 直式版面 stack 在橫式不存在 → 退回 full
        assertEquals("full", s.layoutId)
        assertFalse(s.camera.enabled)
        assertFalse(s.chatOverlay.enabled)
        assertFalse(s.alertsEnabled)
        assertTrue(s.customLayers.isEmpty())
        assertTrue(s.watermarkEnabled)
        assertTrue(r.watermarkForced)
        assertFalse(s.replayBuffer)
        assertEquals(listOf("a"), s.lastDestinationIds)
        assertNull(s.dualDestinationId)
    }

    @Test
    fun withoutOverlays_overlayLayoutFallsBackToFull() {
        val s = pro.copy(orientation = LiveOrientation.LANDSCAPE, layoutId = "pip")
        val r = EffectiveSettings.resolve(s, { it != ProFeature.LIVE_OVERLAYS }, layouts)
        assertEquals("full", r.settings.layoutId)
        assertEquals(LiveQuality.Q1080P60, r.settings.quality)
    }

    @Test
    fun portraitWithoutOverlays_fallsBackToFirstPlainPortraitLayout() {
        val r = EffectiveSettings.resolve(pro, { it != ProFeature.LIVE_OVERLAYS }, layouts)
        assertEquals(LiveOrientation.PORTRAIT, r.settings.orientation)
        assertEquals("blur", r.settings.layoutId)
    }

    @Test
    fun unknownCatalog_keepsLayoutId() {
        val r = EffectiveSettings.resolve(pro, { false }, { emptyList() })
        assertEquals("stack", r.settings.layoutId)
    }

    @Test
    fun dualNeedsVerticalToo() {
        val r = EffectiveSettings.resolve(pro, { it != ProFeature.LIVE_VERTICAL }, layouts)
        assertNull(r.settings.dualDestinationId)
        assertEquals(listOf("a", "b"), r.settings.lastDestinationIds)
    }

    /** 畫質不收費：什麼權益都沒有，每一個檔位與手調碼率也都原樣保留。 */
    @Test
    fun qualityAndManualBitrateAreNeverClamped() {
        for (quality in LiveQuality.entries) {
            val s = LiveSettings(quality = quality, autoQuality = false, manualBitrateKbps = 5500)
            val r = EffectiveSettings.resolve(s, { false }, layouts)
            assertEquals(quality, r.settings.quality, "quality=$quality")
            assertEquals(5500, r.settings.manualBitrateKbps, "quality=$quality")
            assertFalse(r.settings.autoQuality)
        }
    }

    /** 只有關浮水印不放行（早期用戶、浮水印在收）：其他設定原樣，浮水印強制。 */
    @Test
    fun onlyWatermarkLocked_forcesWatermarkAndKeepsTheRest() {
        val r = EffectiveSettings.resolve(pro, { it != ProFeature.LIVE_NO_WATERMARK }, layouts)
        assertTrue(r.watermarkForced)
        assertEquals(pro.copy(watermarkEnabled = true), r.settings)
    }

    @Test
    fun newInstallDefaultIs720p30() {
        assertEquals(LiveQuality.Q720P30, LiveQuality.DEFAULT)
        assertEquals(LiveQuality.DEFAULT, LiveSettings().quality)
    }
}

class QualityPlannerTest {

    @Test
    fun pick_respectsPlatformCapsWithoutRaisingFps() {
        val caps = listOf(PlatformCaps(maxBitrateKbps = 6000, maxShortSide = 720, maxFps = 60))
        assertEquals(LiveQuality.Q720P30, QualityPlanner.pick(LiveQuality.Q1080P30, caps))
        assertEquals(LiveQuality.Q720P60, QualityPlanner.pick(LiveQuality.Q1080P60, caps))
        assertEquals(LiveQuality.Q1080P60, QualityPlanner.pick(LiveQuality.Q1080P60, emptyList()))
    }

    @Test
    fun pick_usesStrictestOfAllDestinations() {
        val caps = listOf(PlatformCaps(8000, 1080, 60), PlatformCaps(4500, 1080, 30))
        assertEquals(LiveQuality.Q1080P30, QualityPlanner.pick(LiveQuality.Q1080P60, caps))
    }

    @Test
    fun targetBitrate_isMinOfWantedAndCaps() {
        val caps = listOf(PlatformCaps(4000, 1080, 60))
        assertEquals(4000, QualityPlanner.targetBitrateKbps(LiveQuality.Q1080P60, null, caps))
        assertEquals(3500, QualityPlanner.targetBitrateKbps(LiveQuality.Q1080P60, 3500, caps))
        assertEquals(6000, QualityPlanner.targetBitrateKbps(LiveQuality.Q1080P60, null, emptyList()))
    }

    private fun device(
        uplink: Int? = null,
        battery: Int? = 80,
        charging: Boolean = true,
        thermal: ThermalLevel? = ThermalLevel.NORMAL,
        cellular: Boolean = false,
        remote: Boolean = false,
    ) = QualityPlanner.DeviceSnapshot(uplink, battery, charging, thermal, cellular, remote)

    @Test
    fun preflight_stepsDownOnObviouslyLowUplink() {
        val r = QualityPlanner.preflight(LiveQuality.Q1080P60, true, null, emptyList(), device(uplink = 4000))
        // 1080p60 要 (6000+160)×1.25，1080p30 要 (4500+160)×1.25 都超過 4000 → 720p30
        assertEquals(LiveQuality.Q720P30, r.suggestedQuality)
        assertFalse(PreflightWarning.UPLINK_TOO_LOW in r.warnings)
        assertTrue(r.suggestedBitrateKbps <= 3000)
    }

    @Test
    fun preflight_manualQualityIsNotChangedButWarned() {
        val r = QualityPlanner.preflight(LiveQuality.Q1080P60, false, null, emptyList(), device(uplink = 900, thermal = ThermalLevel.HOT))
        assertEquals(LiveQuality.Q1080P60, r.suggestedQuality)
        assertTrue(PreflightWarning.UPLINK_TOO_LOW in r.warnings)
        assertTrue(PreflightWarning.ALREADY_HOT in r.warnings)
    }

    @Test
    fun preflight_hotDeviceStartsAtFloor() {
        val r = QualityPlanner.preflight(LiveQuality.Q1080P60, true, null, emptyList(), device(thermal = ThermalLevel.HOT))
        assertEquals(LiveQuality.Q720P30, r.suggestedQuality)
    }

    @Test
    fun preflight_deviceWarnings() {
        val r = QualityPlanner.preflight(
            LiveQuality.Q720P30, true, null, emptyList(),
            device(battery = 15, charging = false, cellular = true, remote = true),
        )
        assertEquals(
            setOf(PreflightWarning.NOT_CHARGING, PreflightWarning.LOW_BATTERY, PreflightWarning.ON_CELLULAR, PreflightWarning.REMOTE_CONNECTION),
            r.warnings,
        )
        assertNull(r.uplinkKbps)
    }

    @Test
    fun min_isComponentwise() {
        assertEquals(LiveQuality.Q720P30, QualityPlanner.min(LiveQuality.Q720P60, LiveQuality.Q1080P30))
        assertEquals(LiveQuality.Q1080P30, QualityPlanner.min(LiveQuality.Q1080P60, LiveQuality.Q1080P30))
    }
}

class ReconnectPolicyTest {

    @Test
    fun retryableErrors() {
        listOf(PublishError.NETWORK_LOST, PublishError.CONNECT_TIMEOUT, PublishError.DNS, PublishError.CLOSED_BY_SERVER, PublishError.UNKNOWN)
            .forEach { assertTrue(ReconnectPolicy.retryable(it), it.name) }
        listOf(PublishError.REJECTED, PublishError.BAD_URL, PublishError.HANDSHAKE, PublishError.TLS, PublishError.MISSING_KEY)
            .forEach { assertFalse(ReconnectPolicy.retryable(it), it.name) }
    }

    @Test
    fun backoffSequenceCapsAt15s() {
        assertEquals(listOf(1_000L, 2_000L, 4_000L, 8_000L, 15_000L, 15_000L, 15_000L), (0..6).map(ReconnectPolicy::delayMs))
    }

    @Test
    fun givesUpAfterAboutTwoMinutes() {
        var now = 0L
        var attempt = 0
        while (true) {
            val delay = ReconnectPolicy.next(attempt, 0L, now) ?: break
            now += delay
            attempt++
        }
        assertTrue(now <= ReconnectPolicy.GIVE_UP_AFTER_MS)
        assertTrue(now > ReconnectPolicy.GIVE_UP_AFTER_MS - 15_000)
        assertEquals(11, attempt)
    }
}

class DegradeLadderTest {

    private fun input(
        now: Long,
        queued: Int = 0,
        sent: Int? = null,
        thermal: ThermalLevel? = ThermalLevel.NORMAL,
        encodedFps: Float = 30f,
        targetFps: Int = 30,
        camera: Boolean = false,
        second: Boolean = false,
    ) = DegradeLadder.Input(now, queued, sent, 3000, thermal, encodedFps, targetFps, camera, second)

    @Test
    fun rampsFrom70PercentAfterTenSmoothSeconds() {
        val ladder = DegradeLadder(rampUp = true)
        assertEquals(0.7f, ladder.output.bitrateRatio, 1e-3f)
        for (t in 0..9) ladder.tick(input(t * 1000L))
        assertEquals(0.7f, ladder.output.bitrateRatio, 1e-3f)
        assertEquals(DegradeStep.NONE, ladder.output.step)
        ladder.tick(input(10_000))
        assertEquals(1f, ladder.output.bitrateRatio, 1e-3f)
        assertEquals(0, ladder.downgrades)
    }

    @Test
    fun congestionDropsToFloorThenHalvesFpsThenRecovers() {
        val ladder = DegradeLadder(rampUp = false)
        var t = 0L
        ladder.tick(input(t, queued = 1500))
        assertEquals(0.8f, ladder.output.bitrateRatio, 1e-3f)
        assertEquals(DegradeStep.BITRATE_REDUCED, ladder.output.step)
        assertEquals(DegradeCause.NETWORK, ladder.output.cause)
        t += 1000
        ladder.tick(input(t, queued = 1500))
        assertEquals(0.8f, ladder.output.bitrateRatio, 1e-3f) // 兩刀之間至少隔 2 秒
        while (ladder.output.bitrateRatio > 0.4f + 1e-3f) {
            t += 1000
            ladder.tick(input(t, queued = 1500))
        }
        assertEquals(0.4f, ladder.output.bitrateRatio, 1e-3f)
        assertFalse(ladder.output.fpsHalved)
        repeat(4) {
            t += 1000
            ladder.tick(input(t, queued = 1500))
        }
        assertTrue(ladder.output.fpsHalved)
        assertEquals(DegradeStep.FPS_HALVED, ladder.output.step)

        // 順暢 10 秒：先還幀率
        repeat(11) {
            t += 1000
            ladder.tick(input(t, queued = 100))
        }
        assertFalse(ladder.output.fpsHalved)
        assertEquals(0.4f, ladder.output.bitrateRatio, 1e-3f)
        // 再 10 秒：升 10%
        repeat(10) {
            t += 1000
            ladder.tick(input(t, queued = 100))
        }
        assertEquals(0.5f, ladder.output.bitrateRatio, 1e-3f)
    }

    @Test
    fun congestionUsesSentRateAsCeiling() {
        val ladder = DegradeLadder(rampUp = false)
        ladder.tick(input(0, queued = 2000, sent = 1800))
        // 1800×0.9/3000 = 0.54，比 ×0.8 低
        assertEquals(0.54f, ladder.output.bitrateRatio, 1e-3f)
    }

    @Test
    fun middleZoneHolds() {
        val ladder = DegradeLadder(rampUp = true)
        repeat(30) { ladder.tick(input(it * 1000L, queued = 600)) }
        assertEquals(0.7f, ladder.output.bitrateRatio, 1e-3f)
    }

    @Test
    fun thermalLadderOrderAndRecovery() {
        val ladder = DegradeLadder(rampUp = false)
        var t = 0L
        val steps = mutableListOf<DegradeStep>()
        fun hot() {
            ladder.tick(input(t, thermal = ThermalLevel.HOT, camera = true, second = true))
            if (steps.lastOrNull() != ladder.output.step) steps += ladder.output.step
        }
        hot()
        while (t < 200_000) {
            t += 1000
            hot()
        }
        assertEquals(
            listOf(
                DegradeStep.FPS_HALVED,
                DegradeStep.CAMERA_SLOWED,
                DegradeStep.CAMERA_OFF,
                DegradeStep.SECOND_CANVAS_OFF,
                DegradeStep.OVERHEATED,
            ),
            steps,
        )
        assertEquals(DegradeCause.THERMAL, ladder.output.cause)
        val out = ladder.output
        assertTrue(out.fpsHalved && out.cameraLowFps && out.cameraOff && out.secondCanvasOff)

        // WARM 不升回
        repeat(120) {
            t += 1000
            ladder.tick(input(t, thermal = ThermalLevel.WARM))
        }
        assertEquals(DegradeStep.OVERHEATED, ladder.output.step)

        // NORMAL 59 秒還不升，60 秒升一階
        val calmStart = t + 1000
        while (t < calmStart + 59_000) {
            t += 1000
            ladder.tick(input(t))
        }
        assertEquals(DegradeStep.OVERHEATED, ladder.output.step)
        t += 1000
        ladder.tick(input(t))
        assertEquals(DegradeStep.SECOND_CANVAS_OFF, ladder.output.step)
        assertTrue(ladder.output.secondCanvasOff)
        // 升一階之後要再冷 60 秒才升下一階
        repeat(59) {
            t += 1000
            ladder.tick(input(t))
        }
        assertEquals(DegradeStep.SECOND_CANVAS_OFF, ladder.output.step)
        t += 1000
        ladder.tick(input(t))
        assertEquals(DegradeStep.CAMERA_OFF, ladder.output.step)
        assertFalse(ladder.output.secondCanvasOff)
    }

    @Test
    fun thermalSkipsRungsThatDoNotApply() {
        val ladder = DegradeLadder(rampUp = false)
        ladder.tick(input(0, thermal = ThermalLevel.CRITICAL))
        assertEquals(DegradeStep.FPS_HALVED, ladder.output.step)
        ladder.tick(input(30_000, thermal = ThermalLevel.CRITICAL))
        assertEquals(DegradeStep.OVERHEATED, ladder.output.step)
        assertFalse(ladder.output.cameraOff)
        assertFalse(ladder.output.secondCanvasOff)
    }

    @Test
    fun withoutThermalApi_encoderLagCountsAsHeat() {
        val ladder = DegradeLadder(rampUp = false)
        for (s in 0..14) ladder.tick(input(s * 1000L, thermal = null, encodedFps = 20f))
        assertEquals(DegradeStep.NONE, ladder.output.step)
        ladder.tick(input(15_000, thermal = null, encodedFps = 20f))
        assertEquals(DegradeStep.FPS_HALVED, ladder.output.step)
        assertEquals(DegradeCause.ENCODER, ladder.output.cause)
    }

    @Test
    fun resolutionReducedOnlyShownWhenNothingElse() {
        val ladder = DegradeLadder(rampUp = false, resolutionReduced = true)
        ladder.tick(input(0))
        assertEquals(DegradeStep.RESOLUTION_REDUCED, ladder.output.step)
        ladder.tick(input(1000, queued = 1500))
        assertEquals(DegradeStep.BITRATE_REDUCED, ladder.output.step)
    }
}

class LiveAnalyticsValuesTest {

    @Test
    fun values() {
        assertEquals("free_720p30_play", LiveAnalyticsValues.start("free", LiveQuality.Q720P30, false))
        assertEquals("trial_1080p60_capture", LiveAnalyticsValues.start("trial", LiveQuality.Q1080P60, true))
        assertEquals("early", LiveAnalyticsValues.tier(EntitlementTier.EARLY))
        assertEquals("unsold", LiveAnalyticsValues.tier(EntitlementTier.NOT_SELLING))
        assertEquals(
            EntitlementTier.entries.size,
            EntitlementTier.entries.map(LiveAnalyticsValues::tier).toSet().size,
            "every tier needs its own value",
        )
        assertEquals("lt5m|user", LiveAnalyticsValues.end(4 * 60_000L, null))
        assertEquals("ge120m|host_gone", LiveAnalyticsValues.end(3 * 3600_000L, LiveError.HOST_GONE))
    }
}

class LiveSettingsCodecTest {

    @Test
    fun roundTripAndTolerantDecode() {
        val s = LiveSettings(quality = LiveQuality.Q1080P30, layoutId = "pip", lastDestinationIds = listOf("x"))
        assertEquals(s, LiveSettingsCodec.decode(LiveSettingsCodec.encode(s)))
        // 未知欄位忽略、壞掉的列舉值退回預設
        val decoded = LiveSettingsCodec.decode("""{"quality":"Q4K","layoutId":"full","futureField":1}""")
        assertEquals(LiveQuality.Q720P30, decoded?.quality)
        assertNull(LiveSettingsCodec.decode("not json"))
        assertNull(LiveSettingsCodec.decode(null))
    }
}

class ThermalMappingTest {

    @Test
    fun mapsPowerManagerStatuses() {
        assertEquals(
            listOf(ThermalLevel.NORMAL, ThermalLevel.NORMAL, ThermalLevel.WARM, ThermalLevel.HOT, ThermalLevel.CRITICAL, ThermalLevel.CRITICAL, ThermalLevel.CRITICAL),
            (0..6).map(::thermalLevelOf),
        )
    }
}

class CallModeTest {

    @Test
    fun onlyTelephonyCallMutesLiveMic() {
        assertTrue(mutesLiveMic(android.media.AudioManager.MODE_IN_CALL))
        // Discord／LINE 語音、響鈴、平常：直播麥克風照常
        assertFalse(mutesLiveMic(android.media.AudioManager.MODE_IN_COMMUNICATION))
        assertFalse(mutesLiveMic(android.media.AudioManager.MODE_RINGTONE))
        assertFalse(mutesLiveMic(android.media.AudioManager.MODE_NORMAL))
    }
}
