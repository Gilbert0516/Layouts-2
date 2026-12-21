package com.dylan.remotepad.core.live.engine

import com.dylan.remotepad.core.data.analytics.AnalyticsEvents
import com.dylan.remotepad.core.live.api.CameraSettings
import com.dylan.remotepad.core.live.api.DegradeStep
import com.dylan.remotepad.core.live.api.LiveError
import com.dylan.remotepad.core.live.api.LivePlan
import com.dylan.remotepad.core.live.api.LiveSettings
import com.dylan.remotepad.core.live.api.LiveState
import com.dylan.remotepad.core.live.api.PublishError
import com.dylan.remotepad.core.live.api.PublishPhase
import com.dylan.remotepad.core.live.api.ThermalLevel
import com.dylan.remotepad.core.live.output.LiveRecorder
import com.dylan.remotepad.core.live.output.PublishStatus
import com.dylan.remotepad.core.live.output.RecordingResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** docs/28 第四輪審查（F3）的引擎修正。 */
class LiveEngineReviewFixesTest {

    private val plan = LivePlan(destinationIds = listOf("d1"), record = false)

    private fun activeHarness(
        destinations: List<String> = listOf("d1"),
        record: Boolean = false,
        stored: LiveSettings? = null,
        configure: EngineHarness.() -> Unit = {},
    ): EngineHarness {
        val h = EngineHarness(stored = stored)
        destinations.forEach { h.destinations.put(it) }
        h.configure()
        h.engine.attachSession(FakeSession())
        h.engine.start(LivePlan(destinations.take(1), record))
        h.idle()
        return h
    }

    private fun EngineHarness.active(): LiveState.Active = assertIs(engine.state.value)

    private fun FakePublisher.emit(phase: PublishPhase, error: PublishError? = null) {
        status.value = PublishStatus(phase, error)
    }

    // ---- 1. 開播準備時所有輸出同步失敗 ----

    @Test
    fun mainMissingKeyAndDualCannotRun_failsDestinationMissingInsteadOfEmptyLive() {
        val h = EngineHarness(stored = LiveSettings(dualDestinationId = "d2"))
        h.destinations.put("d1", withKey = false)
        h.destinations.put("d2")
        h.encoders.concurrent = false
        h.engine.attachSession(FakeSession())
        h.engine.start(plan)
        h.idle()
        h.scheduler.advanceBy(1_000)
        assertEquals(LiveState.Failed(LiveError.DESTINATION_MISSING), h.engine.state.value)
        assertNull(h.engine.videoTap.value)
        assertTrue(h.compositors.last.released)
        assertTrue(h.publishers.created.isEmpty())
        assertEquals(listOf("destination_missing"), h.analytics.values(AnalyticsEvents.LIVE_START_FAILED))
        assertTrue(h.analytics.values(AnalyticsEvents.LIVE_START).isEmpty())
    }

    @Test
    fun publisherCannotBeCreated_failsAllOutputsFailed() {
        val h = EngineHarness()
        h.destinations.put("d1")
        h.publishers.onCreate = { throw IllegalStateException("no socket") }
        h.engine.attachSession(FakeSession())
        h.engine.start(plan)
        h.idle()
        h.scheduler.advanceBy(1_000)
        assertEquals(LiveState.Failed(LiveError.ALL_OUTPUTS_FAILED), h.engine.state.value)
    }

    @Test
    fun dualCanvasFailsButMainPublishes_staysLiveWithErrorOnDual() {
        val h = activeHarness(destinations = listOf("d1", "d2"), stored = LiveSettings(dualDestinationId = "d2")) {
            encoders.concurrent = false
        }
        val outputs = h.active().outputs
        assertEquals(PublishPhase.CONNECTING, outputs.first { it.destinationId == "d1" }.phase)
        val dual = outputs.first { it.destinationId == "d2" }
        assertEquals(PublishPhase.FAILED, dual.phase)
        assertEquals(PublishError.UNKNOWN, dual.error)
    }

    // ---- 3. leave() 的競態 ----

    @Test
    fun attachThenHostLeftInSameQueue_leavesNothingRunning() {
        val h = EngineHarness()
        h.destinations.put("d1")
        h.engine.arm(plan)
        h.idle()
        assertIs<LiveState.Armed>(h.engine.state.value)
        // 主執行緒讀到的是 Armed，但佇列裡 attach 排在 hostLeft 前面
        h.engine.attachSession(FakeSession())
        h.engine.hostLeft()
        h.idle()
        h.scheduler.advanceBy(5_000)
        assertEquals(LiveState.Idle, h.engine.state.value)
        assertNull(h.engine.videoTap.value)
        assertTrue(h.publishers.created.all { it.closed })
        assertTrue(h.compositors.created.all { it.released })
        assertFalse(h.engine.wantsMicrophone.value)
    }

    @Test
    fun hostLeftWhileArmed_disarmsAndNextAttachDoesNotStart() {
        val h = EngineHarness()
        h.destinations.put("d1")
        h.engine.arm(plan)
        h.engine.hostLeft()
        h.idle()
        assertEquals(LiveState.Idle, h.engine.state.value)
        h.engine.attachSession(FakeSession())
        h.idle()
        assertEquals(LiveState.Idle, h.engine.state.value)
        assertTrue(h.compositors.created.isEmpty())
    }

    @Test
    fun hostLeftWhileActive_endsAsUserEnded() {
        val h = activeHarness()
        h.engine.hostLeft()
        h.idle()
        h.scheduler.advanceBy(1_000)
        val ended = assertIs<LiveState.Ended>(h.engine.state.value)
        assertNull(ended.summary.endedBy)
        // 會話也清掉了：之後的 start 要說「先連主機」
        h.engine.acknowledgeEnd()
        h.engine.start(plan)
        h.idle()
        assertEquals(LiveState.Failed(LiveError.NO_HOST), h.engine.state.value)
    }

    @Test
    fun hostLeftWhileIdle_isQuiet() {
        val h = EngineHarness()
        h.engine.attachSession(FakeSession())
        h.engine.hostLeft()
        h.engine.detachSession()
        h.idle()
        assertEquals(LiveState.Idle, h.engine.state.value)
        assertTrue(h.compositors.created.isEmpty())
        assertTrue(h.analytics.events.isEmpty())
    }

    // ---- 5. 每場各自記 sink 錯誤 ----

    @Test
    fun sinkErrorsAreReportedOncePerRun() {
        val h = activeHarness()
        h.publishers.created.single().throwOnSample = true
        repeat(3) { h.encoders.created.single().emitSample() }
        assertEquals(1, h.logs.count { it.startsWith("sink ") })
        h.engine.end()
        h.idle()
        h.scheduler.advanceBy(1_000)
        h.engine.acknowledgeEnd()
        h.engine.attachSession(FakeSession())
        h.engine.start(plan)
        h.idle()
        h.publishers.created.last().throwOnSample = true
        h.encoders.created.last().emitSample()
        assertEquals(2, h.logs.count { it.startsWith("sink ") })
    }

    // ---- 6. 降級階梯看版面有沒有鏡頭位置 ----

    @Test
    fun thermalLadderSkipsCameraRungsWhenLayoutHasNoCameraSlot() {
        val h = activeHarness {
            engine.updateSettings { it.copy(layoutId = "full", camera = CameraSettings(enabled = true)) }
        }
        h.device.thermal = ThermalLevel.HOT
        h.scheduler.advanceBy(1_000)
        assertEquals(DegradeStep.FPS_HALVED, h.engine.stats.value.degradeStep)
        h.scheduler.advanceBy(30_000)
        assertEquals(DegradeStep.OVERHEATED, h.engine.stats.value.degradeStep)
    }

    @Test
    fun thermalLadderSlowsCameraWhenLayoutHasCameraSlot() {
        val h = activeHarness {
            engine.updateSettings { it.copy(layoutId = "pip", camera = CameraSettings(enabled = true)) }
        }
        h.device.thermal = ThermalLevel.HOT
        h.scheduler.advanceBy(31_000)
        assertEquals(DegradeStep.CAMERA_SLOWED, h.engine.stats.value.degradeStep)
    }

    // ---- 7. 讀檔逾時後真正的存檔照樣套用 ----

    @Test
    fun settingsLoadTimeout_lateValueIsAppliedAndChangesReplayed_noSaveBeforeLoad() {
        val h = EngineHarness(stored = LiveSettings(layoutId = "pip", watermarkEnabled = false), deferLoad = true)
        h.engine.updateSettings { it.copy(recordWhileLive = true) }
        h.idle()
        h.scheduler.advanceBy(3_000)
        // 逾時：先用預設值讓畫面能動，但不存檔
        assertEquals("full", h.engine.settings.value.layoutId)
        assertTrue(h.engine.settings.value.recordWhileLive)
        h.engine.updateSettings { it.copy(captureMode = true) }
        h.idle()
        assertTrue(h.engine.settings.value.captureMode)
        assertTrue(h.settingsStore.saved.isEmpty())

        h.settingsStore.completeLoad()
        h.idle()
        val s = h.engine.settings.value
        assertEquals("pip", s.layoutId)
        assertFalse(s.watermarkEnabled)
        assertTrue(s.recordWhileLive)
        assertTrue(s.captureMode)
        assertEquals(listOf(s), h.settingsStore.saved)
    }

    @Test
    fun settingsLoadedWithoutChanges_doesNotSave() {
        val h = EngineHarness(stored = LiveSettings(layoutId = "pip"), deferLoad = true)
        h.settingsStore.completeLoad()
        h.idle()
        assertEquals("pip", h.engine.settings.value.layoutId)
        assertTrue(h.settingsStore.saved.isEmpty())
        h.scheduler.advanceBy(5_000)
        assertEquals("pip", h.engine.settings.value.layoutId)
    }

    // ---- 8. live_start 的層級 ----

    @Test
    fun liveStartTierComesFromEntitlements() {
        val unsold = activeHarness { entitlements.tier = EntitlementTier.NOT_SELLING }
        assertEquals(listOf("unsold_720p30_play"), unsold.analytics.values(AnalyticsEvents.LIVE_START))
        val trial = activeHarness { entitlements.tier = EntitlementTier.TRIAL }
        assertEquals(listOf("trial_720p30_play"), trial.analytics.values(AnalyticsEvents.LIVE_START))
        val early = activeHarness { entitlements.tier = EntitlementTier.EARLY }
        assertEquals(listOf("early_720p30_play"), early.analytics.values(AnalyticsEvents.LIVE_START))
    }

    // ---- 權益變了要重算生效設定，不能只看試用場數 ----

    /**
     * 早期用戶（進階免費、浮水印在收）買 Pro：試用場數買前買後都是 null，引擎要靠 revision 才知道該重算，
     * 不然買完浮水印還在。
     */
    @Test
    fun entitlementRevisionRecomputesWatermarkEvenWhenTrialCountStaysNull() {
        val h = EngineHarness(allowAll = false, stored = LiveSettings(watermarkEnabled = false))
        h.idle()
        assertTrue(h.engine.effective.value.watermarkEnabled)
        assertNull(h.entitlements.trialStreamsLeft.value)

        h.entitlements.allowAll = true
        h.entitlements.revision.value += 1
        h.idle()
        assertFalse(h.engine.effective.value.watermarkEnabled)
        assertNull(h.entitlements.trialStreamsLeft.value)
    }

    // ---- 11. 錄影起不來要收掉那個實例 ----

    @Test
    fun recorderThatCannotStartIsStoppedAndStreamContinues() {
        val h = activeHarness(record = true) { recorders.startOk = false }
        val active = h.active()
        assertFalse(active.recording)
        assertTrue(h.recorders.created.single().stopped)
    }

    // ---- 12. 合成器單一輸出壞掉 ----

    @Test
    fun compositorOutputError_secondCanvasOnlyDropsThatOne_mainEndsRun() {
        val h = activeHarness(destinations = listOf("d1", "d2"), stored = LiveSettings(dualDestinationId = "d2"))
        val compositor = h.compositors.last
        assertEquals(listOf("main", "second"), compositor.outputs.keys.toList())
        val secondEncoder = h.encoders.created[1]
        val callback = assertNotNull(compositor.onOutputError)

        callback("second", "BAD_SURFACE")
        h.idle()
        val outputs = h.active().outputs
        val dual = outputs.first { it.destinationId == "d2" }
        assertEquals(PublishPhase.FAILED, dual.phase)
        assertEquals(PublishError.UNKNOWN, dual.error)
        assertEquals(PublishPhase.CONNECTING, outputs.first { it.destinationId == "d1" }.phase)
        assertTrue(secondEncoder.stopped)
        assertEquals(listOf("main"), compositor.outputs.keys.toList())

        callback("main", "BAD_SURFACE")
        h.idle()
        h.scheduler.advanceBy(1_000)
        val ended = assertIs<LiveState.Ended>(h.engine.state.value)
        assertEquals(LiveError.PIPELINE_UNAVAILABLE, ended.summary.endedBy)
    }

    // ---- 13. 編碼器的幀率等於合成器實際餵的 ----

    @Test
    fun secondCanvasRebuiltWhileFpsHalved_encoderSpecUsesHalvedFps() {
        val h = activeHarness(destinations = listOf("d1", "d2"), stored = LiveSettings(dualDestinationId = "d2"))
        assertEquals(30, h.encoders.created[0].spec.fps)
        h.device.thermal = ThermalLevel.HOT
        h.scheduler.advanceBy(1_000)
        assertEquals(DegradeStep.FPS_HALVED, h.engine.stats.value.degradeStep)
        h.scheduler.advanceBy(30_000)
        assertEquals(DegradeStep.SECOND_CANVAS_OFF, h.engine.stats.value.degradeStep)
        assertEquals(2, h.encoders.created.size)

        // 冷下來 60 秒升回一階：第二張畫布重建，這時幀率還在減半
        h.device.thermal = ThermalLevel.NORMAL
        h.scheduler.advanceBy(62_000)
        assertEquals(3, h.encoders.created.size)
        assertEquals(15, h.encoders.created.last().spec.fps)
        assertEquals(15, h.compositors.last.outputs["second"])
    }

    // ---- 14. saveReplay 優先回 content URI ----

    @Test
    fun saveReplay_prefersContentUriThenPath() {
        val h = activeHarness { engine.updateSettings { it.copy(replayBuffer = true) } }
        val replay = h.replays.created.single()
        replay.result = RecordingResult("/movies/clip.mp4", "content://media/clip/7", 30_000, 10)
        assertEquals("content://media/clip/7", saveReplay(h))
        replay.result = RecordingResult("/data/app/Movies/clip.mp4", null, 30_000, 10)
        assertEquals("/data/app/Movies/clip.mp4", saveReplay(h))
    }

    private fun saveReplay(h: EngineHarness): String? = runBlocking {
        val deferred = CoroutineScope(Dispatchers.Unconfined).async { h.engine.saveReplay() }
        h.idle()
        deferred.await()
    }

    // ---- 15. 錄影收尾不卡引擎執行緒 ----

    @Test
    fun recorderStopRunsOffEngineThread_endingHoldsUntilDone_andBlocksStart() {
        val h = activeHarness(destinations = emptyList(), record = true)
        val recorder = h.recorders.created.single()
        val encoder = h.encoders.created.single()
        encoder.emitSample()
        h.io.hold = true

        h.engine.end()
        h.idle()
        h.scheduler.advanceBy(2_000)
        // 合成器已經收完，但錄影還在 IO 上收尾：停在 Ending
        assertTrue(h.compositors.last.released)
        assertEquals(LiveState.Ending, h.engine.state.value)
        assertFalse(recorder.stopped)
        assertEquals(1, h.io.pending)
        // sink 先從 fanout 拿掉了：之後的樣本不會再進來
        encoder.emitSample()
        assertEquals(1, recorder.videoSamples)
        // Ending 期間不能開新的一場
        h.engine.start(plan)
        h.idle()
        assertEquals(LiveState.Ending, h.engine.state.value)
        assertEquals(1, h.compositors.created.size)

        h.io.runAll()
        h.idle()
        assertTrue(recorder.stopped)
        assertEquals(1, recorder.samplesAtStop)
        val ended = assertIs<LiveState.Ended>(h.engine.state.value)
        assertEquals("/movies/${recorder.baseName}.mp4", ended.summary.recordingPath)
        assertEquals("content://media/fake/${recorder.baseName}", ended.summary.recordingContentUri)
    }

    @Test
    fun recorderFinalizeThatNeverReturns_endingGivesUpAfterTimeout() {
        val h = activeHarness(destinations = emptyList(), record = true)
        h.io.hold = true
        h.engine.end()
        h.idle()
        h.scheduler.advanceBy(14_000)
        assertEquals(LiveState.Ending, h.engine.state.value)
        h.scheduler.advanceBy(1_000)
        val ended = assertIs<LiveState.Ended>(h.engine.state.value)
        assertNull(ended.summary.recordingPath)
        // 晚到的收尾不會把引擎弄壞
        h.io.runAll()
        h.idle()
        assertIs<LiveState.Ended>(h.engine.state.value)
    }

    // ---- 16. 推成功過的那一路被 REJECTED 可以再試 ----

    @Test
    fun rejectedAfterHavingPublished_retriesUpToThreeTimes() {
        val h = activeHarness(record = true)
        val first = h.publishers.created.single()
        first.emit(PublishPhase.PUBLISHING)
        h.idle()
        h.publishers.onCreate = { p -> p.statusOnConnect = PublishStatus(PublishPhase.FAILED, PublishError.REJECTED) }
        first.emit(PublishPhase.FAILED, PublishError.NETWORK_LOST)
        h.idle()
        // 1 + 2 + 4 + 8 秒：網路那一次重連被拒，之後再被拒三次就停
        h.scheduler.advanceBy(20_000)
        assertEquals(5, h.publishers.created.size)
        val out = h.active().outputs.single()
        assertEquals(PublishPhase.FAILED, out.phase)
        assertEquals(PublishError.REJECTED, out.error)
        h.scheduler.advanceBy(60_000)
        assertEquals(5, h.publishers.created.size)
    }

    @Test
    fun rejectedNeverPublished_doesNotRetry() {
        val h = activeHarness(record = true)
        h.publishers.created.single().emit(PublishPhase.FAILED, PublishError.REJECTED)
        h.idle()
        h.scheduler.advanceBy(30_000)
        assertEquals(1, h.publishers.created.size)
        assertEquals(PublishPhase.FAILED, h.active().outputs.single().phase)
    }

    @Test
    fun reconnectPolicy_rejectedRules() {
        assertFalse(ReconnectPolicy.retryable(PublishError.REJECTED))
        assertTrue(ReconnectPolicy.retryable(PublishError.REJECTED, publishedBefore = true, rejectedRetries = 0))
        assertTrue(ReconnectPolicy.retryable(PublishError.REJECTED, publishedBefore = true, rejectedRetries = 2))
        assertFalse(ReconnectPolicy.retryable(PublishError.REJECTED, publishedBefore = true, rejectedRetries = 3))
        // 其他設定類錯誤照舊不重試
        assertFalse(ReconnectPolicy.retryable(PublishError.BAD_URL, publishedBefore = true))
        assertTrue(ReconnectPolicy.retryable(PublishError.NETWORK_LOST))
    }

    // ---- 17. Tap 的 inputSurface 收播後照樣拿得到 ----

    @Test
    fun tapInputSurfaceStillReadableAfterCompositorReleased() {
        val h = activeHarness()
        val tap = h.engine.videoTap.value!!
        val compositor = h.compositors.last
        val surface = compositor.gameInputSurface
        h.engine.end()
        h.idle()
        h.scheduler.advanceBy(1_000)
        assertTrue(compositor.released)
        assertSame(surface, tap.inputSurface)
    }

    // ---- 18. 4GB 上限續錄 ----

    @Test
    fun sizeLimit_rollsOverToNewFileAndSummaryPointsAtLast() {
        val h = activeHarness(destinations = emptyList(), record = true)
        val first = h.recorders.created.single()
        val encoder = h.encoders.created.single()
        val keys = encoder.keyFrameRequests
        first.onError!!(LiveRecorder.ERROR_SIZE_LIMIT)
        h.idle()
        assertTrue(h.active().recording)
        assertTrue(first.stopped)
        assertEquals(2, h.recorders.created.size)
        val second = h.recorders.created.last()
        assertTrue(second.baseName!!.endsWith("_part2"))
        assertTrue(encoder.keyFrameRequests > keys)
        encoder.emitSample()
        assertEquals(1, second.videoSamples)

        h.engine.end()
        h.idle()
        h.scheduler.advanceBy(1_000)
        val ended = assertIs<LiveState.Ended>(h.engine.state.value)
        assertEquals("/movies/${second.baseName}.mp4", ended.summary.recordingPath)
        assertNull(ended.summary.endedBy)
        assertFalse(h.analytics.values(AnalyticsEvents.REC_END).contains("error"))
    }

    @Test
    fun sizeLimit_newFileCannotOpen_recordOnlyEndsStorageFull() {
        val h = activeHarness(destinations = emptyList(), record = true)
        h.recorders.startOk = false
        h.recorders.created.single().onError!!(LiveRecorder.ERROR_SIZE_LIMIT)
        h.idle()
        h.scheduler.advanceBy(1_000)
        val ended = assertIs<LiveState.Ended>(h.engine.state.value)
        assertEquals(LiveError.STORAGE_FULL, ended.summary.endedBy)
        // 第一個檔照樣是總結裡的錄影（第二個開不起來）
        assertEquals("/movies/${h.recorders.created.first().baseName}.mp4", ended.summary.recordingPath)
    }

    @Test
    fun realWriteFailure_withStreamStillUp_onlyStopsRecording() {
        val h = activeHarness(record = true)
        h.recorders.created.single().onError!!("disk full")
        h.idle()
        val active = h.active()
        assertFalse(active.recording)
        assertEquals(1, h.recorders.created.size)
        assertEquals(listOf("error"), h.analytics.values(AnalyticsEvents.REC_END))
    }
}
