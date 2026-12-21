package com.dylan.remotepad.feature.stream.session

import com.dylan.remotepad.core.data.prefs.StreamFps
import com.dylan.remotepad.core.data.prefs.StreamResolution
import kotlin.test.Test
import kotlin.test.assertEquals

class PendingProResolverTest {

    @Test
    fun `nothing pending does nothing regardless of pro state`() {
        for (pro in listOf(true, false)) {
            assertEquals(PendingProOutcome.None, PendingProResolver.resolve(null, pro, canApplyInPlace = true))
            assertEquals(
                PendingProOutcome.None,
                PendingProResolver.resolve(PendingProChoice(), pro, canApplyInPlace = true),
            )
        }
    }

    @Test
    fun `not pro after returning discards the choice`() {
        val pending = PendingProChoice(resolution = StreamResolution.P1080, performanceOverlay = true)
        assertEquals(PendingProOutcome.Discard, PendingProResolver.resolve(pending, unlocked = false, canApplyInPlace = true))
    }

    @Test
    fun `pro with a resolution applies and reconnects on a local session`() {
        val pending = PendingProChoice(resolution = StreamResolution.P1080)
        assertEquals(
            PendingProOutcome.Apply(
                resolution = StreamResolution.P1080,
                fps = null,
                enablePerformanceOverlay = false,
                applyQualityNow = true,
            ),
            PendingProResolver.resolve(pending, unlocked = true, canApplyInPlace = true),
        )
    }

    @Test
    fun `pro with resolution and fps applies both at once`() {
        val pending = PendingProChoice(resolution = StreamResolution.P1080, fps = StreamFps.FPS60)
        val outcome = PendingProResolver.resolve(pending, unlocked = true, canApplyInPlace = true)
        assertEquals(
            PendingProOutcome.Apply(StreamResolution.P1080, StreamFps.FPS60, enablePerformanceOverlay = false, applyQualityNow = true),
            outcome,
        )
    }

    @Test
    fun `remote session writes the setting but does not reconnect`() {
        val pending = PendingProChoice(fps = StreamFps.FPS60)
        assertEquals(
            PendingProOutcome.Apply(null, StreamFps.FPS60, enablePerformanceOverlay = false, applyQualityNow = false),
            PendingProResolver.resolve(pending, unlocked = true, canApplyInPlace = false),
        )
    }

    @Test
    fun `performance overlay alone turns on without reconnecting`() {
        val pending = PendingProChoice(performanceOverlay = true)
        assertEquals(
            PendingProOutcome.Apply(null, null, enablePerformanceOverlay = true, applyQualityNow = false),
            PendingProResolver.resolve(pending, unlocked = true, canApplyInPlace = true),
        )
    }
}
