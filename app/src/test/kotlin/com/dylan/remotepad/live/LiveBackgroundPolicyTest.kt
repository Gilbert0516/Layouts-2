package com.dylan.remotepad.live

import com.dylan.remotepad.core.live.api.LiveState
import com.dylan.remotepad.core.live.api.OutputStatus
import com.dylan.remotepad.core.live.api.PublishPhase
import com.dylan.remotepad.core.live.api.SceneKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LiveBackgroundPolicyTest {

    private val on = BackgroundInputs(
        remoteEnabled = true,
        userEnabled = true,
        serviceDeclared = true,
        liveActive = true,
        appVisible = true,
        sdkInt = 35,
        micGranted = true,
        micWanted = false,
        cameraGranted = true,
        cameraWanted = false,
        startFailedThisRun = false,
    )

    private val deviceOnly = setOf(FgsType.CONNECTED_DEVICE)

    // ---- 開關 ----

    @Test
    fun `either switch off never starts the service`() {
        listOf(
            on.copy(remoteEnabled = false),
            on.copy(userEnabled = false),
            on.copy(serviceDeclared = false),
        ).forEach { inputs ->
            assertEquals(BackgroundAction.None, LiveBackgroundPolicy.decide(inputs, ServicePhase.STOPPED, emptySet()))
        }
    }

    @Test
    fun `switch turned off mid stream stops a running service`() {
        val inputs = on.copy(remoteEnabled = false)
        assertEquals(BackgroundAction.Stop, LiveBackgroundPolicy.decide(inputs, ServicePhase.RUNNING, deviceOnly))
        assertEquals(BackgroundAction.Stop, LiveBackgroundPolicy.decide(inputs, ServicePhase.STARTING, emptySet()))
    }

    @Test
    fun `not live means no service`() {
        val idle = on.copy(liveActive = false)
        assertEquals(BackgroundAction.None, LiveBackgroundPolicy.decide(idle, ServicePhase.STOPPED, emptySet()))
        assertEquals(BackgroundAction.Stop, LiveBackgroundPolicy.decide(idle, ServicePhase.RUNNING, deviceOnly))
    }

    // ---- 起服務 ----

    @Test
    fun `starts with connected device when live and visible`() {
        assertEquals(BackgroundAction.Start(deviceOnly), LiveBackgroundPolicy.decide(on, ServicePhase.STOPPED, emptySet()))
    }

    @Test
    fun `never starts while invisible`() {
        val hidden = on.copy(appVisible = false)
        assertEquals(BackgroundAction.None, LiveBackgroundPolicy.decide(hidden, ServicePhase.STOPPED, emptySet()))
    }

    @Test
    fun `does not retry after a failed start in the same run`() {
        val failed = on.copy(startFailedThisRun = true)
        assertEquals(BackgroundAction.None, LiveBackgroundPolicy.decide(failed, ServicePhase.STOPPED, emptySet()))
    }

    @Test
    fun `waits while starting`() {
        assertEquals(BackgroundAction.None, LiveBackgroundPolicy.decide(on, ServicePhase.STARTING, emptySet()))
    }

    // ---- 類型 ----

    @Test
    fun `microphone and camera only when used and granted`() {
        val both = on.copy(micWanted = true, cameraWanted = true)
        assertEquals(
            BackgroundAction.Start(setOf(FgsType.CONNECTED_DEVICE, FgsType.MICROPHONE, FgsType.CAMERA)),
            LiveBackgroundPolicy.decide(both, ServicePhase.STOPPED, emptySet()),
        )
        val noPermission = both.copy(micGranted = false, cameraGranted = false)
        assertEquals(BackgroundAction.Start(deviceOnly), LiveBackgroundPolicy.decide(noPermission, ServicePhase.STOPPED, emptySet()))
    }

    @Test
    fun `old platforms drop types they do not know`() {
        assertEquals(deviceOnly, LiveBackgroundPolicy.types(29, true, true, true, true))
        assertEquals(emptySet(), LiveBackgroundPolicy.types(28, true, true, true, true))
        assertEquals(
            setOf(FgsType.CONNECTED_DEVICE, FgsType.MICROPHONE, FgsType.CAMERA),
            LiveBackgroundPolicy.types(30, true, true, true, true),
        )
    }

    @Test
    fun `camera turned on after going live upgrades types only while visible`() {
        val camera = on.copy(cameraWanted = true)
        assertEquals(
            BackgroundAction.UpdateTypes(setOf(FgsType.CONNECTED_DEVICE, FgsType.CAMERA)),
            LiveBackgroundPolicy.decide(camera, ServicePhase.RUNNING, deviceOnly),
        )
        assertEquals(
            BackgroundAction.None,
            LiveBackgroundPolicy.decide(camera.copy(appVisible = false), ServicePhase.RUNNING, deviceOnly),
        )
    }

    @Test
    fun `running with matching types does nothing`() {
        assertEquals(BackgroundAction.None, LiveBackgroundPolicy.decide(on, ServicePhase.RUNNING, deviceOnly))
        // 背景時就算麥克風剛不要了也不動，回前景再一起改
        val micStopped = on.copy(appVisible = false)
        val withMic = setOf(FgsType.CONNECTED_DEVICE, FgsType.MICROPHONE)
        assertEquals(BackgroundAction.None, LiveBackgroundPolicy.decide(micStopped, ServicePhase.RUNNING, withMic))
    }

    // ---- 通知權限 ----

    @Test
    fun `notification permission is only asked on 13 plus when the feature is on`() {
        assertTrue(LiveBackgroundPolicy.needsNotificationPermission(33, featureEnabled = true, granted = false))
        assertFalse(LiveBackgroundPolicy.needsNotificationPermission(33, featureEnabled = true, granted = true))
        assertFalse(LiveBackgroundPolicy.needsNotificationPermission(32, featureEnabled = true, granted = false))
        assertFalse(LiveBackgroundPolicy.needsNotificationPermission(35, featureEnabled = false, granted = false))
    }

    // ---- 通知內容 ----

    private fun active(
        outputs: List<OutputStatus> = listOf(output(PublishPhase.PUBLISHING)),
        recording: Boolean = false,
        hostConnected: Boolean = true,
    ) = LiveState.Active(
        startedAtElapsedMs = 1_000L,
        outputs = outputs,
        recording = recording,
        scene = SceneKind.LIVE,
        privacyCover = false,
        hostConnected = hostConnected,
    )

    private fun output(phase: PublishPhase) = OutputStatus(destinationId = "d", platformId = "twitch", phase = phase)

    @Test
    fun `notification status follows the stream`() {
        assertEquals(LiveNotificationStatus.LIVE, LiveNotificationContent.from(active()).status)
        assertEquals(LiveNotificationStatus.LIVE_RECORDING, LiveNotificationContent.from(active(recording = true)).status)
        assertEquals(
            LiveNotificationStatus.RECORDING_ONLY,
            LiveNotificationContent.from(active(outputs = emptyList(), recording = true)).status,
        )
        assertEquals(
            LiveNotificationStatus.RECONNECTING,
            LiveNotificationContent.from(active(outputs = listOf(output(PublishPhase.RECONNECTING)))).status,
        )
        assertEquals(
            LiveNotificationStatus.HOST_LOST,
            LiveNotificationContent.from(active(hostConnected = false, recording = true)).status,
        )
        assertEquals(1_000L, LiveNotificationContent.from(active()).startedAtElapsedMs)
    }

    @Test
    fun `one of two outputs still publishing is live, not reconnecting`() {
        val state = active(outputs = listOf(output(PublishPhase.PUBLISHING), output(PublishPhase.RECONNECTING)))
        assertEquals(LiveNotificationStatus.LIVE, LiveNotificationContent.from(state).status)
    }
}
