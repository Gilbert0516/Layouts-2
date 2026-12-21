package com.dylan.remotepad.core.live.engine

import com.dylan.remotepad.core.data.analytics.AnalyticsEvents
import com.dylan.remotepad.core.live.api.AudioMixSettings
import com.dylan.remotepad.core.live.api.CameraSettings
import com.dylan.remotepad.core.live.api.LiveError
import com.dylan.remotepad.core.live.api.LivePlan
import com.dylan.remotepad.core.live.api.LiveQuality
import com.dylan.remotepad.core.live.api.LiveSettings
import com.dylan.remotepad.core.live.api.LiveState
import com.dylan.remotepad.core.live.api.PublishError
import com.dylan.remotepad.core.live.api.PublishPhase
import com.dylan.remotepad.core.live.api.SceneKind
import com.dylan.remotepad.core.live.output.AudioTrackConfig
import com.dylan.remotepad.core.live.output.MediaSink
import com.dylan.remotepad.core.live.output.PublishStats
import com.dylan.remotepad.core.live.output.PublishStatus
import com.dylan.remotepad.core.live.output.VideoTrackConfig
import com.dylan.remotepad.core.live.video.DisplayMode
import kotlinx.coroutines.async
import org.junit.Test
import java.nio.ByteBuffer
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class LiveEngineTest {

    private val plan = LivePlan(destinationIds = listOf("d1"), record = false)

    /** 一場已經 Active 的直播（主機在、目的地 d1 在 Twitch）。 */
    private fun activeHarness(
        destinations: List<String> = listOf("d1"),
        record: Boolean = false,
        configure: EngineHarness.() -> Unit = {},
    ): EngineHarness {
        val h = EngineHarness()
        destinations.forEach { h.destinations.put(it) }
        h.configure()
        h.engine.attachSession(FakeSession())
        h.engine.start(LivePlan(destinations, record))
        h.idle()
        return h
    }

    private fun EngineHarness.active(): LiveState.Active = assertIs(engine.state.value)

    private fun FakePublisher.emit(phase: PublishPhase, error: PublishError? = null) {
        status.value = PublishStatus(phase, error)
    }

    @Test
    fun startWithoutSession_failsNoHost() {
        val h = EngineHarness()
        h.destinations.put("d1")
        h.engine.start(plan)
        h.idle()
        assertEquals(LiveState.Failed(LiveError.NO_HOST), h.engine.state.value)
        assertEquals(listOf("no_host"), h.analytics.values(AnalyticsEvents.LIVE_START_FAILED))
        assertTrue(h.compositors.created.isEmpty())
        h.engine.acknowledgeEnd()
        h.idle()
        assertEquals(LiveState.Idle, h.engine.state.value)
    }

    @Test
    fun happyPath_goesActiveAndSwitchesFromStartingToLive() {
        val h = activeHarness()
        val active = h.active()
        assertEquals(SceneKind.STARTING, active.scene)
        assertTrue(active.hostConnected)
        assertEquals(PublishPhase.CONNECTING, active.outputs.single().phase)
        assertNotNull(h.engine.videoTap.value)
        assertSame(h.compositors.last.gameInputSurface, h.engine.videoTap.value!!.inputSurface)

        val publisher = h.publishers.created.single()
        assertEquals("secret-d1", publisher.endpoint?.streamKey)
        val encoder = h.encoders.created.single()
        assertTrue(encoder.started)
        // 有推流時起始碼率 = 目標的 70%（Twitch 上限 6000、720p30 預設 3000）
        assertEquals(2100, encoder.spec.bitrateKbps)
        assertEquals(listOf("main"), h.compositors.last.outputs.keys.toList())
        assertEquals(1, h.entitlements.started)
        assertEquals(listOf("pro_720p30_play"), h.analytics.values(AnalyticsEvents.LIVE_START))

        val keysBefore = encoder.keyFrameRequests
        publisher.emit(PublishPhase.PUBLISHING)
        h.idle()
        assertEquals(PublishPhase.PUBLISHING, h.active().outputs.single().phase)
        assertEquals(keysBefore + 1, encoder.keyFrameRequests)

        h.scheduler.advanceBy(3_000)
        assertEquals(SceneKind.LIVE, h.active().scene)
        // 場景有組，而且是交給主畫布
        assertTrue(h.compositors.last.scenes.containsKey("main"))
        assertEquals(SceneKind.LIVE, h.scenes.inputs.last().scene)
    }

    @Test
    fun userSceneChoiceStopsAutoSwitch() {
        val h = activeHarness()
        h.engine.setScene(SceneKind.BRB)
        h.idle()
        h.scheduler.advanceBy(5_000)
        assertEquals(SceneKind.BRB, h.active().scene)
    }

    @Test
    fun compositorUnavailable_failsWithoutTouchingStreamPage() {
        val h = EngineHarness()
        h.destinations.put("d1")
        h.compositors.fail = true
        h.engine.attachSession(FakeSession())
        h.engine.start(plan)
        h.idle()
        assertEquals(LiveState.Failed(LiveError.PIPELINE_UNAVAILABLE), h.engine.state.value)
        assertNull(h.engine.videoTap.value)
        assertEquals(listOf(0L), h.entitlements.ended)
        assertEquals(listOf("pipeline_unavailable"), h.analytics.values(AnalyticsEvents.LIVE_START_FAILED))
    }

    @Test
    fun encoderUnavailable_releasesCompositorAndFails() {
        val h = EngineHarness()
        h.destinations.put("d1")
        h.encoders.fail = true
        h.engine.attachSession(FakeSession())
        h.engine.start(plan)
        h.idle()
        assertEquals(LiveState.Failed(LiveError.PIPELINE_UNAVAILABLE), h.engine.state.value)
        assertTrue(h.compositors.last.released)
        assertNull(h.engine.videoTap.value)
    }

    @Test
    fun missingEndpointAndNoRecording_failsDestinationMissing() {
        val h = EngineHarness()
        h.destinations.put("d1", withKey = false)
        h.engine.attachSession(FakeSession())
        h.engine.start(plan)
        h.idle()
        assertEquals(LiveState.Failed(LiveError.DESTINATION_MISSING), h.engine.state.value)
        assertTrue(h.compositors.created.isEmpty())
    }

    @Test
    fun emptyPlan_failsDestinationMissing() {
        val h = EngineHarness()
        h.engine.attachSession(FakeSession())
        h.engine.start(LivePlan(emptyList(), record = false))
        h.idle()
        assertEquals(LiveState.Failed(LiveError.DESTINATION_MISSING), h.engine.state.value)
    }

    @Test
    fun missingEndpointButRecording_recordsOnly() {
        val h = EngineHarness()
        h.destinations.put("d1", withKey = false)
        h.engine.attachSession(FakeSession())
        h.engine.start(LivePlan(listOf("d1"), record = true))
        h.idle()
        val active = h.active()
        assertTrue(active.recording)
        assertEquals(PublishPhase.FAILED, active.outputs.single().phase)
        // 只錄影不用從 70% 爬
        assertEquals(3000, h.encoders.created.single().spec.bitrateKbps)
        assertEquals(listOf("720p30"), h.analytics.values(AnalyticsEvents.REC_START))
    }

    @Test
    fun missingKeyOnOneOutput_reportsMissingKeyAndNeverConnects() {
        val h = EngineHarness()
        h.destinations.put("d1", withKey = false)
        h.engine.attachSession(FakeSession())
        h.engine.start(LivePlan(listOf("d1"), record = true))
        h.idle()
        val out = h.active().outputs.single()
        assertEquals(PublishPhase.FAILED, out.phase)
        assertEquals(PublishError.MISSING_KEY, out.error)
        assertTrue(h.publishers.created.isEmpty())
    }

    @Test
    fun summaryCarriesContentUriAndRecordOnly() {
        val h = activeHarness(destinations = emptyList(), record = true)
        h.engine.end()
        h.idle()
        h.scheduler.advanceBy(1_000)
        val ended = assertIs<LiveState.Ended>(h.engine.state.value)
        assertTrue(ended.summary.recordOnly)
        assertEquals("content://media/fake/${h.recorders.created.single().baseName}", ended.summary.recordingContentUri)

        // 有推流的一場：就算也錄影，也不是「只錄影」
        val h2 = activeHarness(record = true)
        h2.engine.end()
        h2.idle()
        h2.scheduler.advanceBy(1_000)
        assertFalse(assertIs<LiveState.Ended>(h2.engine.state.value).summary.recordOnly)
    }

    @Test
    fun publisherKeyFrameWish_requestsKeyFrameThrottled() {
        val h = activeHarness()
        val publisher = h.publishers.created.single()
        val encoder = h.encoders.created.single()
        val wish = assertNotNull(publisher.onKeyFrameWanted)
        val before = encoder.keyFrameRequests
        wish()
        wish()
        h.idle()
        // 引擎執行緒上做、一秒內只送一次
        assertEquals(before + 1, encoder.keyFrameRequests)
        h.scheduler.advanceBy(1_000)
        wish()
        h.idle()
        assertEquals(before + 2, encoder.keyFrameRequests)

        // 換掉的 publisher 再要不理
        publisher.emit(PublishPhase.FAILED, PublishError.NETWORK_LOST)
        h.idle()
        assertNull(publisher.onKeyFrameWanted)
        wish()
        h.idle()
        assertEquals(before + 2, encoder.keyFrameRequests)
    }

    @Test
    fun recordingStart_requestsKeyFrame() {
        val h = activeHarness(destinations = emptyList(), record = true)
        assertTrue(h.encoders.created.single().keyFrameRequests >= 1)
    }

    @Test
    fun recorderCannotStartAndNoEndpoint_failsStorageFull() {
        val h = EngineHarness()
        h.recorders.startOk = false
        h.engine.attachSession(FakeSession())
        h.engine.start(LivePlan(emptyList(), record = true))
        h.idle()
        // 合成器已經發出去了：要等它放開螢幕、串流頁接回原路徑才算結束
        h.scheduler.advanceBy(1_000)
        assertEquals(LiveState.Failed(LiveError.STORAGE_FULL), h.engine.state.value)
        assertNull(h.engine.videoTap.value)
    }

    @Test
    fun platformCapsLowerQualityAndBitrate() {
        val h = EngineHarness(stored = LiveSettings(quality = LiveQuality.Q1080P60, autoQuality = false))
        h.destinations.put("d1", platformId = "slow")
        h.engine.attachSession(FakeSession())
        h.engine.start(plan)
        h.idle()
        val spec = h.encoders.created.single().spec
        assertEquals(1280, spec.size.width)
        assertEquals(30, spec.fps)
        // min(3000, 2500) × 70%
        assertEquals(1750, spec.bitrateKbps)
    }

    @Test
    fun retryableFailure_reconnectsWithBackoffAndRequestsKeyFrame() {
        val h = activeHarness()
        val first = h.publishers.created.single()
        first.emit(PublishPhase.PUBLISHING)
        h.idle()

        first.emit(PublishPhase.FAILED, PublishError.NETWORK_LOST)
        h.idle()
        val out = h.active().outputs.single()
        assertEquals(PublishPhase.RECONNECTING, out.phase)
        assertEquals(1, out.reconnectAttempt)
        assertTrue(first.closed)

        h.scheduler.advanceBy(999)
        assertEquals(1, h.publishers.created.size)
        h.scheduler.advanceBy(1)
        assertEquals(2, h.publishers.created.size)
        val second = h.publishers.created.last()
        assertNotNull(second.endpoint)
        // 新 publisher 中途加入，要補到參數集
        val encoder = h.encoders.created.single()
        encoder.emitConfig()
        assertEquals(1, second.videoConfigs)

        val keys = encoder.keyFrameRequests
        second.emit(PublishPhase.PUBLISHING)
        h.idle()
        assertEquals(PublishPhase.PUBLISHING, h.active().outputs.single().phase)
        assertEquals(0, h.active().outputs.single().reconnectAttempt)
        assertEquals(keys + 1, encoder.keyFrameRequests)
        assertEquals(listOf("ok"), h.analytics.values(AnalyticsEvents.LIVE_RECONNECT))

        // 舊的 publisher 不再收到資料
        encoder.emitSample()
        assertEquals(0, first.videoSamples)
        assertEquals(1, second.videoSamples)
    }

    @Test
    fun rejected_doesNotRetryAndEndsWhenAllFailed() {
        val h = activeHarness()
        h.publishers.created.single().emit(PublishPhase.FAILED, PublishError.REJECTED)
        h.idle()
        assertEquals(LiveState.Ending, h.engine.state.value)
        h.scheduler.advanceBy(2_000)
        val ended = assertIs<LiveState.Ended>(h.engine.state.value)
        assertEquals(LiveError.ALL_OUTPUTS_FAILED, ended.summary.endedBy)
        assertEquals(1, h.publishers.created.size)
        // 總結要帶得出是哪一路、為什麼（docs/33 §4.6）
        val failed = ended.summary.failedOutputs.single()
        assertEquals(PublishPhase.FAILED, failed.phase)
        assertEquals(PublishError.REJECTED, failed.error)
    }

    @Test
    fun endedByUser_summaryHasNoFailedOutputs() {
        val h = activeHarness()
        h.publishers.created.single().emit(PublishPhase.PUBLISHING)
        h.idle()
        h.engine.end()
        h.scheduler.advanceBy(2_000)
        val ended = assertIs<LiveState.Ended>(h.engine.state.value)
        assertTrue(ended.summary.failedOutputs.isEmpty())
    }

    @Test
    fun rejectedWhileRecording_keepsRecording() {
        val h = activeHarness(record = true)
        h.publishers.created.single().emit(PublishPhase.FAILED, PublishError.REJECTED)
        h.idle()
        val active = h.active()
        assertEquals(PublishPhase.FAILED, active.outputs.single().phase)
        assertEquals(PublishError.REJECTED, active.outputs.single().error)
        assertTrue(active.recording)
    }

    // ---- retryOutput（docs/33 §4.6） ----

    @Test
    fun retryOutput_afterRejectedRefetchesEndpointAndConnectsAgain() {
        val h = activeHarness(destinations = listOf("d1", "d2"))
        val (a, b) = h.publishers.created
        b.emit(PublishPhase.PUBLISHING)
        a.emit(PublishPhase.FAILED, PublishError.REJECTED)
        h.idle()
        assertEquals(PublishPhase.FAILED, h.active().outputs[0].phase)
        assertEquals(1, h.destinations.endpointCalls["d1"])

        // 使用者重貼金鑰後按重試
        h.destinations.setKey("d1", "new-key")
        h.engine.retryOutput("d1")
        h.idle()

        assertEquals(2, h.destinations.endpointCalls["d1"])
        assertEquals(3, h.publishers.created.size)
        val retried = h.publishers.created.last()
        assertEquals("new-key", retried.endpoint?.streamKey)
        val out = h.active().outputs[0]
        assertEquals(PublishPhase.CONNECTING, out.phase)
        assertNull(out.error)
        assertEquals(0, out.reconnectAttempt)
        // 另一路不受影響
        assertFalse(b.closed)
        assertEquals(PublishPhase.PUBLISHING, h.active().outputs[1].phase)

        retried.emit(PublishPhase.PUBLISHING)
        h.idle()
        assertEquals(PublishPhase.PUBLISHING, h.active().outputs[0].phase)
        h.encoders.created.single().emitSample()
        assertEquals(1, retried.videoSamples)
        assertEquals(1, b.videoSamples)
    }

    @Test
    fun retryOutput_isNoOpWhenPublishingUnknownOrNotLive() {
        val h = activeHarness(destinations = listOf("d1"), record = true)
        val a = h.publishers.created.single()
        a.emit(PublishPhase.PUBLISHING)
        h.idle()
        h.engine.retryOutput("d1")
        h.engine.retryOutput("not-in-plan")
        h.idle()
        assertEquals(1, h.publishers.created.size)
        assertEquals(1, h.destinations.endpointCalls["d1"])
        assertNull(h.destinations.endpointCalls["not-in-plan"])

        val idle = EngineHarness()
        idle.destinations.put("d1")
        idle.engine.retryOutput("d1")
        idle.idle()
        assertTrue(idle.publishers.created.isEmpty())
        assertNull(idle.destinations.endpointCalls["d1"])
    }

    @Test
    fun retryOutput_withoutKeyMarksMissingKeyAndKeepsRecording() {
        val h = activeHarness(record = true)
        h.publishers.created.single().emit(PublishPhase.FAILED, PublishError.REJECTED)
        h.idle()
        h.destinations.setKey("d1", null)
        h.engine.retryOutput("d1")
        h.idle()
        val active = h.active()
        assertEquals(PublishPhase.FAILED, active.outputs.single().phase)
        assertEquals(PublishError.MISSING_KEY, active.outputs.single().error)
        assertTrue(active.recording)
        assertEquals(1, h.publishers.created.size)
    }

    @Test
    fun reconnectGivesUpAfterAboutTwoMinutes() {
        val h = activeHarness()
        // 每一個新 publisher 一連上就斷
        h.publishers.onCreate = { p -> p.statusOnConnect = PublishStatus(PublishPhase.FAILED, PublishError.CONNECT_TIMEOUT) }
        h.publishers.created.single().emit(PublishPhase.FAILED, PublishError.NETWORK_LOST)
        h.idle()
        h.scheduler.advanceBy(119_000)
        assertIs<LiveState.Active>(h.engine.state.value)
        h.scheduler.advanceBy(5_000)
        assertTrue(h.engine.state.value is LiveState.Ending || h.engine.state.value is LiveState.Ended)
        h.scheduler.advanceBy(2_000)
        val ended = assertIs<LiveState.Ended>(h.engine.state.value)
        assertEquals(LiveError.ALL_OUTPUTS_FAILED, ended.summary.endedBy)
        assertEquals(12, h.publishers.created.size)
        assertEquals(listOf("gave_up"), h.analytics.values(AnalyticsEvents.LIVE_RECONNECT))
    }

    @Test
    fun simulcast_oneFailingDoesNotAffectTheOther() {
        val h = activeHarness(destinations = listOf("d1", "d2"))
        val (a, b) = h.publishers.created
        a.emit(PublishPhase.PUBLISHING)
        b.emit(PublishPhase.PUBLISHING)
        h.idle()
        // 推成功過的那一路被 REJECTED 會再試（ReconnectPolicy），這裡要一個一定不重試的錯
        a.emit(PublishPhase.FAILED, PublishError.BAD_URL)
        h.idle()
        val outputs = h.active().outputs
        assertEquals(PublishPhase.FAILED, outputs[0].phase)
        assertEquals(PublishPhase.PUBLISHING, outputs[1].phase)
        h.encoders.created.single().emitSample()
        assertEquals(1, b.videoSamples)
    }

    @Test
    fun withoutSimulcast_onlyFirstDestinationIsUsed() {
        val h = EngineHarness(allowAll = false)
        h.destinations.put("d1")
        h.destinations.put("d2")
        h.engine.attachSession(FakeSession())
        h.engine.start(LivePlan(listOf("d1", "d2"), record = false))
        h.idle()
        assertEquals(listOf("d1"), h.active().outputs.map { it.destinationId })
        assertTrue(h.scenes.inputs.last().watermarkForced)
    }

    @Test
    fun throwingSinkDoesNotStarveOthers() {
        val h = activeHarness(record = true)
        val publisher = h.publishers.created.single()
        publisher.throwOnSample = true
        val encoder = h.encoders.created.single()
        repeat(3) { encoder.emitSample() }
        assertEquals(3, h.recorders.created.single().videoSamples)
    }

    @Test
    fun hostDetach_switchesToBrbAndRestoresOnReattach() {
        val h = activeHarness()
        h.scheduler.advanceBy(3_000)
        val firstSession = FakeSession()
        // activeHarness 用的是自己的 session；換一個可觀察的
        h.engine.attachSession(firstSession)
        h.idle()
        val audio = h.audio.last
        assertSame(firstSession.pcm, audio.source)

        h.engine.detachSession()
        h.idle()
        var active = h.active()
        assertEquals(SceneKind.BRB, active.scene)
        assertFalse(active.hostConnected)
        assertNull(audio.source)
        // 分路歸串流頁管，引擎只放手、不關
        assertFalse(firstSession.pcm.closed)
        assertFalse(h.engine.wantsLocalAudioMuted.value)

        h.scheduler.advanceBy(170_000)
        val second = FakeSession()
        h.engine.attachSession(second)
        h.idle()
        active = h.active()
        assertEquals(SceneKind.LIVE, active.scene)
        assertTrue(active.hostConnected)
        assertSame(second.pcm, audio.source)

        // 倒數已取消
        h.scheduler.advanceBy(60_000)
        assertIs<LiveState.Active>(h.engine.state.value)
    }

    @Test
    fun hostGoneForThreeMinutes_endsHostGone() {
        val h = activeHarness()
        h.engine.detachSession()
        h.idle()
        h.scheduler.advanceBy(179_000)
        assertIs<LiveState.Active>(h.engine.state.value)
        h.scheduler.advanceBy(1_000)
        h.scheduler.advanceBy(2_000)
        val ended = assertIs<LiveState.Ended>(h.engine.state.value)
        assertEquals(LiveError.HOST_GONE, ended.summary.endedBy)
        assertEquals(listOf("lt5m|host_gone"), h.analytics.values(AnalyticsEvents.LIVE_END))
    }

    @Test
    fun hostLostDuringStartingCountdown_returnsToLive() {
        val h = activeHarness()
        h.engine.detachSession()
        h.idle()
        h.scheduler.advanceBy(5_000)
        assertEquals(SceneKind.BRB, h.active().scene)
        h.engine.attachSession(FakeSession())
        h.idle()
        assertEquals(SceneKind.LIVE, h.active().scene)
    }

    @Test
    fun background_endsAfter15sUnlessForegrounded() {
        val h = activeHarness()
        h.engine.onHostBackgrounded()
        h.idle()
        h.scheduler.advanceBy(14_000)
        h.engine.onHostForegrounded()
        h.idle()
        h.scheduler.advanceBy(30_000)
        assertIs<LiveState.Active>(h.engine.state.value)

        h.engine.onHostBackgrounded()
        h.idle()
        h.scheduler.advanceBy(15_000)
        h.scheduler.advanceBy(2_000)
        val ended = assertIs<LiveState.Ended>(h.engine.state.value)
        assertEquals(LiveError.BACKGROUNDED, ended.summary.endedBy)
    }

    @Test
    fun backgroundAllowed_skipsCountdown() {
        val h = activeHarness()
        h.engine.backgroundAllowed = true
        h.engine.onHostBackgrounded()
        h.idle()
        h.scheduler.advanceBy(60_000)
        assertIs<LiveState.Active>(h.engine.state.value)
    }

    @Test
    fun end_releasesInOrder_tapNullBeforeCompositorRelease() {
        val h = activeHarness(record = true)
        val compositor = h.compositors.last
        val tap = h.engine.videoTap.value!!
        tap.setDisplaySurface(fakeSurface())
        assertEquals(DisplayMode.GAME_ONLY, compositor.displayMode)
        var tapAtRelease: Any? = "unset"
        compositor.onRelease = { tapAtRelease = h.engine.videoTap.value }
        h.scheduler.advanceBy(65_000)

        h.engine.end()
        h.idle()
        assertEquals(LiveState.Ending, h.engine.state.value)
        assertTrue(h.publishers.created.single().closed)
        assertTrue(h.recorders.created.single().stopped)
        assertTrue(h.audio.last.stopped)
        assertTrue(h.encoders.created.single().stopped)
        assertTrue(compositor.outputs.isEmpty())
        // 合成器先同步放開螢幕，再發 null；合成器還沒釋放
        assertNull(compositor.displaySurface)
        assertEquals(listOf("display:GAME_ONLY", "display:null"), compositor.events.filter { it.startsWith("display") })
        assertNull(h.engine.videoTap.value)
        assertFalse(compositor.released)

        // 串流頁收到 null 後還會呼叫舊 tap 的 setDisplaySurface，不能再碰合成器
        tap.setDisplaySurface(fakeSurface())
        assertNull(compositor.displaySurface)
        h.scheduler.advanceBy(300)
        assertFalse(compositor.released)

        h.scheduler.advanceBy(200)
        assertTrue(compositor.released)
        assertNull(tapAtRelease)
        val ended = assertIs<LiveState.Ended>(h.engine.state.value)
        assertNull(ended.summary.endedBy)
        assertEquals(65_000, ended.summary.durationMs)
        assertNotNull(ended.summary.recordingPath)
        assertEquals(listOf(65_000L), h.entitlements.ended)
        assertEquals(listOf("lt5m|user"), h.analytics.values(AnalyticsEvents.LIVE_END))
        assertEquals(listOf("lt5m"), h.analytics.values(AnalyticsEvents.REC_END))
        assertEquals(1, h.scenes.released)

        h.engine.acknowledgeEnd()
        h.idle()
        assertEquals(LiveState.Idle, h.engine.state.value)
    }

    @Test
    fun endWhilePreparing_cancelsToIdle() {
        val h = EngineHarness()
        h.destinations.put("d1")
        h.engine.attachSession(FakeSession())
        h.engine.start(plan)
        h.engine.end()
        h.idle()
        h.scheduler.advanceBy(2_000)
        assertTrue(h.engine.state.value is LiveState.Idle || h.engine.state.value is LiveState.Ended)
        assertNull(h.engine.videoTap.value)
    }

    @Test
    fun armedStartsWhenSessionAttaches() {
        val h = EngineHarness()
        h.destinations.put("d1")
        h.engine.updateSettings { it.copy(audio = AudioMixSettings(micToLive = true)) }
        h.engine.arm(plan)
        h.idle()
        assertIs<LiveState.Armed>(h.engine.state.value)
        // Armed 只是在等畫面：還沒開始準備就不要麥克風（指示燈不該在這時候亮）
        assertFalse(h.engine.wantsMicrophone.value)
        h.engine.attachSession(FakeSession())
        h.idle()
        assertIs<LiveState.Active>(h.engine.state.value)
        assertTrue(h.engine.wantsMicrophone.value)
    }

    @Test
    fun gains_followSettingsPrivacyAndCalls() {
        val h = activeHarness {
            engine.updateSettings { it.copy(audio = AudioMixSettings(gameGain = 0.8f, micGain = 1.5f, micToLive = true)) }
        }
        val audio = h.audio.last
        assertEquals(0.8f to 1.5f, audio.gains)

        h.engine.setPrivacyCover(true, muteAudio = true)
        h.idle()
        assertEquals(0f to 0f, audio.gains)
        assertTrue(h.active().privacyCover)
        h.engine.setPrivacyCover(false)
        h.idle()
        assertEquals(0.8f to 1.5f, audio.gains)

        h.device.callListener!!.invoke(true)
        h.idle()
        assertEquals(0.8f to 0f, audio.gains)
        h.device.callListener!!.invoke(false)
        h.idle()
        assertEquals(0.8f to 1.5f, audio.gains)

        h.engine.updateSettings { it.copy(audio = it.audio.copy(micToLive = false)) }
        h.idle()
        assertEquals(0.8f to 0f, audio.gains)
        assertFalse(h.engine.wantsMicrophone.value)
    }

    @Test
    fun micFramesGoStraightToMixer() {
        val h = activeHarness()
        h.engine.pushMicFrame(ShortArray(480))
        assertEquals(1, h.audio.last.micFrames)
    }

    @Test
    fun captureMode_usesProgramDisplayAndMutesLocalAudio() {
        val h = activeHarness {
            engine.updateSettings { it.copy(captureMode = true) }
        }
        assertTrue(h.engine.captureMode.value)
        assertTrue(h.engine.wantsLocalAudioMuted.value)
        h.engine.videoTap.value!!.setDisplaySurface(fakeSurface())
        assertEquals(DisplayMode.PROGRAM, h.compositors.last.displayMode)
        h.engine.updateSettings { it.copy(captureMode = false) }
        h.idle()
        assertEquals(DisplayMode.GAME_ONLY, h.compositors.last.displayMode)
        assertFalse(h.engine.captureMode.value)
    }

    @Test
    fun camera_startsWhenEnabledAndStopsOnEnd() {
        val h = activeHarness {
            engine.updateSettings { it.copy(layoutId = "pip", camera = CameraSettings(enabled = true, front = true)) }
        }
        assertEquals(listOf(true to false), h.camera.starts)
        assertTrue(h.compositors.last.cameraOpen)
        h.idle()
        assertTrue(h.scenes.inputs.last().cameraActive)

        // 換後鏡頭 = 重開
        h.engine.updateSettings { it.copy(camera = it.camera.copy(front = false)) }
        h.idle()
        assertEquals(listOf(true to false, false to false), h.camera.starts)
        assertEquals(1, h.camera.stops)

        h.engine.end()
        h.idle()
        assertEquals(2, h.camera.stops)
        assertFalse(h.compositors.last.cameraOpen)
    }

    @Test
    fun camera_notStartedWhenLayoutHasNoCameraSlot() {
        val h = activeHarness {
            engine.updateSettings { it.copy(layoutId = "full", camera = CameraSettings(enabled = true)) }
        }
        assertTrue(h.camera.starts.isEmpty())
        h.engine.updateSettings { it.copy(layoutId = "pip") }
        h.idle()
        assertEquals(1, h.camera.starts.size)
    }

    @Test
    fun camera_closesInputOnlyAfterCameraReleasesSurface() {
        val h = activeHarness {
            engine.updateSettings { it.copy(layoutId = "pip", camera = CameraSettings(enabled = true, front = true)) }
        }
        h.camera.slowRelease = true
        val compositor = h.compositors.last
        h.engine.updateSettings { it.copy(camera = it.camera.copy(front = false)) }
        h.idle()
        assertEquals(1, h.camera.stops)
        // 相機還沒放掉 Surface：輸入不關、新鏡頭也不開
        assertTrue(compositor.cameraOpen)
        assertEquals(1, h.camera.starts.size)
        assertFalse(h.scenes.inputs.last().cameraActive)

        h.scheduler.advanceBy(500)
        h.camera.running.value = false
        h.scheduler.advanceBy(100)
        assertEquals(listOf("openCamera", "closeCamera", "openCamera"), compositor.events.filter { it.contains("Camera") })
        assertEquals(listOf(true to false, false to false), h.camera.starts)
    }

    @Test
    fun camera_releaseTimesOutAndEndWaitsForIt() {
        val h = activeHarness {
            engine.updateSettings { it.copy(layoutId = "pip", camera = CameraSettings(enabled = true)) }
        }
        h.camera.slowRelease = true
        val compositor = h.compositors.last
        h.engine.end()
        h.idle()
        h.scheduler.advanceBy(1_000)
        // tap 早就發 null 了，但鏡頭還沒放完，合成器不能釋放
        assertNull(h.engine.videoTap.value)
        assertTrue(compositor.cameraOpen)
        assertFalse(compositor.released)
        h.scheduler.advanceBy(1_100)
        assertFalse(compositor.cameraOpen)
        assertTrue(compositor.released)
        assertIs<LiveState.Ended>(h.engine.state.value)
    }

    @Test
    fun camera_onStoppedMeansGaveUpAndIsNotRestarted() {
        val h = activeHarness {
            engine.updateSettings { it.copy(layoutId = "pip", camera = CameraSettings(enabled = true)) }
        }
        // running 暫時變 false（被別的 app 搶走）不算停
        h.camera.running.value = false
        h.idle()
        h.engine.setScene(SceneKind.LIVE)
        h.idle()
        assertTrue(h.scenes.inputs.last().cameraActive)

        h.camera.lastOnStopped!!.invoke()
        h.idle()
        assertFalse(h.scenes.inputs.last().cameraActive)
        assertFalse(h.compositors.last.cameraOpen)
        h.scheduler.advanceBy(5_000)
        assertEquals(1, h.camera.starts.size)
    }

    @Test
    fun camera_compositorGivesNoSurface_treatedAsCameraFailure() {
        val h = activeHarness()
        h.compositors.last.cameraInputFails = true
        h.engine.updateSettings { it.copy(layoutId = "pip", camera = CameraSettings(enabled = true)) }
        h.idle()
        assertEquals(1, h.camera.starts.size)
        assertFalse(h.compositors.last.cameraOpen)
        assertFalse(h.scenes.inputs.last().cameraActive)
        // 跟鏡頭自己放棄一樣：不一直重開
        h.scheduler.advanceBy(5_000)
        assertEquals(1, h.camera.starts.size)
        assertIs<LiveState.Active>(h.engine.state.value)
    }

    @Test
    fun attachWhileIdle_buildsNothing_andDetachIsQuiet() {
        val h = EngineHarness()
        h.engine.detachSession()
        h.engine.attachSession(FakeSession())
        h.engine.attachSession(FakeSession())
        h.idle()
        assertEquals(LiveState.Idle, h.engine.state.value)
        assertTrue(h.compositors.created.isEmpty())
        assertTrue(h.audio.created.isEmpty())
        h.engine.detachSession()
        h.engine.detachSession()
        h.idle()
        assertEquals(LiveState.Idle, h.engine.state.value)
    }

    @Test
    fun repeatedAttachWithSameSession_isNoOp() {
        val session = FakeSession()
        val h = EngineHarness()
        h.destinations.put("d1")
        h.engine.attachSession(session)
        h.engine.start(plan)
        h.idle()
        val audio = h.audio.last
        repeat(3) { h.engine.attachSession(session) }
        h.idle()
        assertSame(session.pcm, audio.source)
        assertEquals(1, h.compositors.created.size)
        assertTrue(h.active().hostConnected)
    }

    @Test
    fun congestion_lowersEncoderBitrate() {
        val h = activeHarness()
        val publisher = h.publishers.created.single()
        publisher.emit(PublishPhase.PUBLISHING)
        h.idle()
        val encoder = h.encoders.created.single()
        publisher.stats.value = PublishStats(sentKbps = 2000, queuedMs = 1500)
        h.scheduler.advanceBy(1_000)
        // 起始 2100 → min(0.7×0.8, 2000×0.9/3000)=0.56 → 1680
        assertEquals(1680, encoder.bitrates.last())
        assertEquals(1500, h.engine.stats.value.queuedMs)
        assertEquals(com.dylan.remotepad.core.live.api.DegradeStep.BITRATE_REDUCED, h.engine.stats.value.degradeStep)
    }

    @Test
    fun thermal_halvesOutputFps() {
        val h = activeHarness()
        h.device.thermal = com.dylan.remotepad.core.live.api.ThermalLevel.HOT
        h.scheduler.advanceBy(1_000)
        assertEquals(15, h.compositors.last.outputs["main"])
        assertEquals(15, h.engine.stats.value.targetFps)
    }

    @Test
    fun settings_queuedUntilLoadedThenPersisted() {
        val h = EngineHarness(stored = LiveSettings(layoutId = "pip"), deferLoad = true)
        h.engine.updateSettings { it.copy(recordWhileLive = true) }
        h.idle()
        assertEquals("full", h.engine.settings.value.layoutId)
        h.settingsStore.completeLoad()
        h.idle()
        assertEquals("pip", h.engine.settings.value.layoutId)
        assertTrue(h.engine.settings.value.recordWhileLive)
        assertEquals(h.engine.settings.value, h.settingsStore.saved.last())
    }

    @Test
    fun effective_clampsForFreeTier() {
        val h = EngineHarness(allowAll = false, stored = LiveSettings(quality = LiveQuality.Q1080P60, layoutId = "pip", watermarkEnabled = false))
        assertEquals(LiveQuality.Q1080P60, h.engine.settings.value.quality)
        // 畫質不收費（docs/28 §9.2）：沒有任何權益也照使用者選的檔位
        assertEquals(LiveQuality.Q1080P60, h.engine.effective.value.quality)
        assertEquals("full", h.engine.effective.value.layoutId)
        assertTrue(h.engine.effective.value.watermarkEnabled)
    }

    @Test
    fun preflight_cachedSuggestionCapsStartQuality() {
        val h = EngineHarness(stored = LiveSettings(quality = LiveQuality.Q1080P60))
        h.destinations.put("d1")
        h.device.network = NetworkInfo(uplinkHintKbps = 4000, cellular = false, connected = true)
        val result = kotlinx.coroutines.runBlocking {
            val deferred = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined).async { h.engine.preflight(listOf("d1")) }
            h.idle()
            deferred.await()
        }
        assertEquals(LiveQuality.Q720P30, result.suggestedQuality)
        h.engine.attachSession(FakeSession())
        h.engine.start(plan)
        h.idle()
        assertEquals(720, h.encoders.created.single().spec.size.height)
        assertEquals(com.dylan.remotepad.core.live.api.DegradeStep.RESOLUTION_REDUCED, run {
            h.scheduler.advanceBy(1_000)
            h.engine.stats.value.degradeStep
        })
    }
}

class SinkFanoutTest {

    private class Recording : MediaSink {
        val seen = mutableListOf<Int>()
        var videoConfigs = 0
        var audioConfigs = 0
        var consume = false
        var throwIt = false
        override fun onVideoConfig(config: VideoTrackConfig) {
            videoConfigs++
        }

        override fun onAudioConfig(config: AudioTrackConfig) {
            audioConfigs++
        }

        override fun onVideoSample(data: ByteBuffer, ptsUs: Long, keyFrame: Boolean) {
            if (throwIt) throw IllegalStateException()
            seen += data.remaining()
            if (consume) data.position(data.limit())
        }

        override fun onAudioSample(data: ByteBuffer, ptsUs: Long) {
            seen += -data.remaining()
            if (consume) data.position(data.limit())
        }
    }

    @Test
    fun everySinkSeesFullBufferEvenIfOthersConsumeOrThrow() {
        val errors = mutableListOf<Exception>()
        val fanout = SinkFanout { _, e -> errors += e }
        val a = Recording().apply { consume = true }
        val b = Recording().apply { throwIt = true }
        val c = Recording()
        listOf(a, b, c).forEach(fanout::add)
        val buffer = ByteBuffer.wrap(ByteArray(100))
        buffer.position(10)
        fanout.onVideoSample(buffer, 0, true)
        assertEquals(listOf(90), a.seen)
        assertEquals(listOf(90), c.seen)
        assertEquals(1, errors.size)
        assertEquals(10, buffer.position())
        assertEquals(90L, fanout.videoBytes.get())
        assertEquals(1L, fanout.videoFrames.get())
    }

    @Test
    fun lateSinkGetsCachedConfigs() {
        val fanout = SinkFanout()
        fanout.onVideoConfig(VideoTrackConfig(1280, 720, 30, byteArrayOf(1), byteArrayOf(2)))
        fanout.onAudioConfig(AudioTrackConfig(48000, 2, byteArrayOf(1)))
        val late = Recording()
        fanout.add(late)
        assertEquals(1, late.videoConfigs)
        assertEquals(1, late.audioConfigs)
        fanout.remove(late)
        fanout.onVideoSample(ByteBuffer.wrap(ByteArray(4)), 0, false)
        assertTrue(late.seen.isEmpty())
    }
}
