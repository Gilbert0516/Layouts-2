package com.dylan.remotepad.core.live.engine

import android.view.Surface
import com.dylan.remotepad.core.data.analytics.AppAnalytics
import com.dylan.remotepad.core.live.api.CanvasSize
import com.dylan.remotepad.core.live.api.LiveOrientation
import com.dylan.remotepad.core.live.api.LiveSessionHost
import com.dylan.remotepad.core.live.api.LiveSettings
import com.dylan.remotepad.core.live.api.NormRect
import com.dylan.remotepad.core.live.api.ThermalLevel
import com.dylan.remotepad.core.live.audio.AudioEncoderCallback
import com.dylan.remotepad.core.live.audio.AudioLevels
import com.dylan.remotepad.core.live.audio.LiveAudioPipeline
import com.dylan.remotepad.core.live.audio.LiveAudioPipelineFactory
import com.dylan.remotepad.core.live.audio.PcmSource
import com.dylan.remotepad.core.live.output.AudioTrackConfig
import com.dylan.remotepad.core.live.output.LiveRecorder
import com.dylan.remotepad.core.live.output.LiveRecorderFactory
import com.dylan.remotepad.core.live.output.PublishStats
import com.dylan.remotepad.core.live.output.PublishStatus
import com.dylan.remotepad.core.live.output.RecordingResult
import com.dylan.remotepad.core.live.output.ReplayBuffer
import com.dylan.remotepad.core.live.output.ReplayBufferFactory
import com.dylan.remotepad.core.live.output.RtmpPublisher
import com.dylan.remotepad.core.live.output.RtmpPublisherFactory
import com.dylan.remotepad.core.live.output.StreamEndpoint
import com.dylan.remotepad.core.live.output.VideoTrackConfig
import com.dylan.remotepad.core.live.platform.DestinationStore
import com.dylan.remotepad.core.live.platform.LiveDestination
import com.dylan.remotepad.core.live.platform.PlatformCatalog
import com.dylan.remotepad.core.live.platform.PlatformEntry
import com.dylan.remotepad.core.live.platform.PlatformTier
import com.dylan.remotepad.core.live.video.DisplayMode
import com.dylan.remotepad.core.live.video.LiveCompositor
import com.dylan.remotepad.core.live.video.LiveCompositorFactory
import com.dylan.remotepad.core.live.video.LiveVideoEncoder
import com.dylan.remotepad.core.live.video.LiveVideoEncoderFactory
import com.dylan.remotepad.core.live.video.SceneSnapshot
import com.dylan.remotepad.core.live.video.VideoEncodeSpec
import com.dylan.remotepad.core.live.video.VideoEncoderCallback
import com.dylan.remotepad.core.session.ProFeature
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.nio.ByteBuffer
import java.util.PriorityQueue

/**
 * 引擎測試用的假實作。全部單執行緒、虛擬時間：[FakeScheduler] 是唯一的時鐘，
 * 測試用 [FakeScheduler.runUntilIdle]／[FakeScheduler.advanceBy] 推進。
 */

/** android.view.Surface 在 JVM 單元測試裡建不起來（建構子是 stub），跳過建構子配一個空殼。 */
internal fun fakeSurface(): Surface {
    val field = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe")
    field.isAccessible = true
    val unsafe = field.get(null)
    return unsafe.javaClass.getMethod("allocateInstance", Class::class.java).invoke(unsafe, Surface::class.java) as Surface
}

internal class FakeScheduler : EngineScheduler {
    var now = 0L
        private set
    private var seq = 0L

    private class Task(val at: Long, val seq: Long, val block: () -> Unit) {
        var cancelled = false
    }

    private val queue = PriorityQueue<Task>(compareBy<Task>({ it.at }, { it.seq }))

    override fun post(task: () -> Unit) {
        queue += Task(now, seq++, task)
    }

    override fun postDelayed(delayMs: Long, task: () -> Unit): Cancellable {
        val t = Task(now + delayMs.coerceAtLeast(0), seq++, task)
        queue += t
        return Cancellable { t.cancelled = true }
    }

    override fun nowMs(): Long = now

    override fun isEngineThread(): Boolean = true

    fun runUntilIdle() {
        while (true) {
            val t = queue.peek() ?: return
            if (t.at > now) return
            queue.poll()
            if (!t.cancelled) t.block()
        }
    }

    fun advanceBy(ms: Long) {
        val target = now + ms
        while (true) {
            val t = queue.peek() ?: break
            if (t.at > target) break
            queue.poll()
            if (t.at > now) now = t.at
            if (!t.cancelled) t.block()
        }
        now = target
        runUntilIdle()
    }
}

internal class FakeCompositor : LiveCompositor {
    private val input = fakeSurface()

    /** 跟真的一樣：釋放之後再讀算違約（getter 丟例外）。 */
    override val gameInputSurface: Surface
        get() {
            check(!released) { "compositor released" }
            return input
        }
    val events = mutableListOf<String>()
    val outputs = linkedMapOf<String, Int>()
    val scenes = mutableMapOf<String, SceneSnapshot>()
    var displaySurface: Surface? = null
    var displayMode: DisplayMode? = null
    var released = false
    var cameraOpen = false
    var onRelease: (() -> Unit)? = null
    var gameSize: Pair<Int, Int>? = null
    private val dropCallbacks = mutableMapOf<String, (() -> Unit)?>()

    override fun setGameVideoSize(width: Int, height: Int) {
        gameSize = width to height
    }

    /** true 時 [openCameraInput] 回 null（模擬合成器已釋放或開不起來）。 */
    var cameraInputFails = false

    override fun openCameraInput(width: Int, height: Int, rotationDegrees: Int): Surface? {
        events += "openCamera"
        if (cameraInputFails) return null
        cameraOpen = true
        return fakeSurface()
    }

    override fun closeCameraInput() {
        cameraOpen = false
        events += "closeCamera"
    }

    override fun setDisplay(surface: Surface?, mode: DisplayMode, programOutputId: String?) {
        displaySurface = surface
        displayMode = mode
        events += if (surface == null) "display:null" else "display:$mode"
    }

    override fun addOutput(id: String, surface: Surface, size: CanvasSize, fps: Int, onFrameDropped: (() -> Unit)?) {
        outputs[id] = fps
        dropCallbacks[id] = onFrameDropped
        events += "addOutput:$id"
    }

    override fun setOutputFps(id: String, fps: Int) {
        outputs[id] = fps
    }

    override fun removeOutput(id: String) {
        outputs.remove(id)
        events += "removeOutput:$id"
    }

    override fun setScene(outputId: String, scene: SceneSnapshot) {
        scenes[outputId] = scene
    }

    override var onError: ((String) -> Unit)? = null

    override var onOutputError: ((outputId: String, message: String) -> Unit)? = null

    override fun release() {
        onRelease?.invoke()
        released = true
        events += "release"
    }

    fun dropFrame(id: String) = dropCallbacks[id]?.invoke()
}

internal class FakeCompositorFactory : LiveCompositorFactory {
    var fail = false
    val created = mutableListOf<FakeCompositor>()
    override fun create(): LiveCompositor? {
        if (fail) return null
        return FakeCompositor().also { created += it }
    }
    val last get() = created.last()
}

internal class FakeEncoder(override val spec: VideoEncodeSpec, val callback: VideoEncoderCallback) : LiveVideoEncoder {
    override val inputSurface: Surface = fakeSurface()
    var started = false
    var stopped = false
    var keyFrameRequests = 0
    val bitrates = mutableListOf<Int>()

    override fun start() {
        started = true
    }

    override fun setBitrateKbps(kbps: Int) {
        bitrates += kbps
    }

    override fun requestKeyFrame() {
        keyFrameRequests++
    }

    override fun stop() {
        stopped = true
    }

    fun emitConfig() = callback.onConfig(VideoTrackConfig(spec.size.width, spec.size.height, spec.fps, byteArrayOf(1), byteArrayOf(2)))

    fun emitSample(bytes: Int = 1000, keyFrame: Boolean = false) =
        callback.onSample(ByteBuffer.wrap(ByteArray(bytes)), 0L, keyFrame)
}

internal class FakeEncoderFactory : LiveVideoEncoderFactory {
    var fail = false
    var concurrent = true
    val created = mutableListOf<FakeEncoder>()
    override fun create(spec: VideoEncodeSpec, callback: VideoEncoderCallback): LiveVideoEncoder? {
        if (fail) return null
        return FakeEncoder(spec, callback).also { created += it }
    }

    override fun supportsConcurrent(first: VideoEncodeSpec, second: VideoEncodeSpec): Boolean = concurrent
}

internal class FakeAudio : LiveAudioPipeline {
    var source: PcmSource? = null
    var gains = -1f to -1f
    var callback: AudioEncoderCallback? = null
    var stopped = false
    var micFrames = 0

    override fun setGameSource(source: PcmSource?) {
        this.source = source
    }

    override fun pushMicFrame(frame: ShortArray) {
        micFrames++
    }

    override fun setGains(game: Float, mic: Float) {
        gains = game to mic
    }

    override fun levels(): AudioLevels = AudioLevels(0.5f, 0.25f)

    override fun start(callback: AudioEncoderCallback) {
        this.callback = callback
    }

    override fun stop() {
        stopped = true
    }

    fun emitConfig() = callback!!.onConfig(AudioTrackConfig(48000, 2, byteArrayOf(0x11, 0x90.toByte())))
}

internal class FakeAudioFactory : LiveAudioPipelineFactory {
    val created = mutableListOf<FakeAudio>()
    override fun create(bitrateKbps: Int): LiveAudioPipeline = FakeAudio().also { created += it }
    val last get() = created.last()
}

internal class FakePublisher : RtmpPublisher {
    override val status = MutableStateFlow(PublishStatus())
    override val stats = MutableStateFlow(PublishStats())
    var endpoint: StreamEndpoint? = null
    var closed = false
    var videoSamples = 0
    var videoConfigs = 0
    var audioConfigs = 0
    var throwOnSample = false

    /** 非 null 時 connect 直接進這個狀態（模擬連不上）。 */
    var statusOnConnect: PublishStatus? = null

    override var onKeyFrameWanted: (() -> Unit)? = null

    override fun connect(endpoint: StreamEndpoint) {
        this.endpoint = endpoint
        status.value = statusOnConnect ?: PublishStatus(com.dylan.remotepad.core.live.api.PublishPhase.CONNECTING)
    }

    override fun close() {
        closed = true
        status.value = PublishStatus(com.dylan.remotepad.core.live.api.PublishPhase.CLOSED)
    }

    override fun onVideoConfig(config: VideoTrackConfig) {
        videoConfigs++
    }

    override fun onAudioConfig(config: AudioTrackConfig) {
        audioConfigs++
    }

    override fun onVideoSample(data: ByteBuffer, ptsUs: Long, keyFrame: Boolean) {
        if (throwOnSample) throw IllegalStateException("boom")
        // 模仿真實 sink 讀資料會推進 position
        data.position(data.limit())
        videoSamples++
    }

    override fun onAudioSample(data: ByteBuffer, ptsUs: Long) = Unit
}

internal class FakePublisherFactory : RtmpPublisherFactory {
    val created = mutableListOf<FakePublisher>()
    /** 每建一個 publisher 就呼叫，測試可以在這裡預設它的行為。 */
    var onCreate: (FakePublisher) -> Unit = {}
    override fun create(): RtmpPublisher = FakePublisher().also {
        created += it
        onCreate(it)
    }
}

internal class FakeRecorder : LiveRecorder {
    var startOk = true
    var baseName: String? = null
    var stopped = false
    var videoSamples = 0
    /** stop 時已經收到的視訊樣本數（驗證「先從 fanout 拿掉才 stop」）。 */
    var samplesAtStop = -1
    override var onError: ((String) -> Unit)? = null

    override fun start(baseName: String): Boolean {
        this.baseName = baseName
        return startOk
    }

    override fun stop(): RecordingResult? {
        stopped = true
        samplesAtStop = videoSamples
        if (!startOk) return null
        return RecordingResult("/movies/$baseName.mp4", "content://media/fake/$baseName", 1000, 1000)
    }

    override fun onVideoConfig(config: VideoTrackConfig) = Unit
    override fun onAudioConfig(config: AudioTrackConfig) = Unit
    override fun onVideoSample(data: ByteBuffer, ptsUs: Long, keyFrame: Boolean) {
        // 前一個 sink 讀過之後 position 要被還原，這裡才看得到完整資料
        if (data.remaining() > 0) videoSamples++
    }

    override fun onAudioSample(data: ByteBuffer, ptsUs: Long) = Unit
}

internal class FakeRecorderFactory : LiveRecorderFactory {
    var startOk = true
    val created = mutableListOf<FakeRecorder>()
    override fun create(): LiveRecorder = FakeRecorder().also {
        it.startOk = startOk
        created += it
    }
}

internal class FakeReplay : ReplayBuffer {
    var cleared = false
    var result: RecordingResult? = null
    override fun save(baseName: String): RecordingResult? = result
    override fun clear() {
        cleared = true
    }

    override fun onVideoConfig(config: VideoTrackConfig) = Unit
    override fun onAudioConfig(config: AudioTrackConfig) = Unit
    override fun onVideoSample(data: ByteBuffer, ptsUs: Long, keyFrame: Boolean) = Unit
    override fun onAudioSample(data: ByteBuffer, ptsUs: Long) = Unit
}

internal class FakeReplayFactory : ReplayBufferFactory {
    val created = mutableListOf<FakeReplay>()
    override fun create(seconds: Int): ReplayBuffer = FakeReplay().also { created += it }
}

internal class FakeCatalog : PlatformCatalog {
    private val list = listOf(
        PlatformEntry(id = "twitch", name = "Twitch", tier = PlatformTier.ONE_CLICK, maxBitrateKbps = 6000, maxShortSide = 1080, maxFps = 60),
        PlatformEntry(id = "slow", name = "Slow", tier = PlatformTier.TEMPLATE, maxBitrateKbps = 2500, maxShortSide = 720, maxFps = 30),
    )
    override val entries: StateFlow<List<PlatformEntry>> = MutableStateFlow(list)
    override fun byId(id: String): PlatformEntry? = list.firstOrNull { it.id == id }
    override fun refresh() = Unit
}

internal class FakeDestinations : DestinationStore {
    private val keys = mutableMapOf<String, StreamEndpoint?>()
    override val destinations = MutableStateFlow<List<LiveDestination>>(emptyList())

    fun put(id: String, platformId: String = "twitch", withKey: Boolean = true) {
        destinations.value = destinations.value + LiveDestination(id = id, platformId = platformId, label = id, url = "rtmp://ingest/$id")
        keys[id] = if (withKey) StreamEndpoint("rtmp://ingest/app", "secret-$id") else null
    }

    /** 每個目的地被查了幾次 [endpoint]（retryOutput 要重新查）。 */
    val endpointCalls = mutableMapOf<String, Int>()

    /** 模擬使用者重貼金鑰；null 是金鑰不見了。 */
    fun setKey(id: String, key: String?) {
        keys[id] = key?.let { StreamEndpoint("rtmp://ingest/app", it) }
    }

    override suspend fun save(destination: LiveDestination, streamKey: String?): LiveDestination = destination
    override suspend fun delete(id: String) = Unit
    override suspend fun hasKey(id: String): Boolean = keys[id] != null
    override suspend fun endpoint(id: String): StreamEndpoint? {
        endpointCalls[id] = (endpointCalls[id] ?: 0) + 1
        return keys[id]
    }
}

internal class FakeSceneComposer : SceneComposer {
    val inputs = mutableListOf<SceneInput>()
    var released = 0
    override fun compose(input: SceneInput): SceneSnapshot {
        inputs += input
        return SceneSnapshot(emptyList())
    }

    override fun release() {
        released++
    }
}

internal class FakeLayouts : LayoutCatalog {
    override fun templates(orientation: LiveOrientation): List<LayoutTemplate> = listOf(
        LayoutTemplate("full", orientation, needsOverlays = false),
        LayoutTemplate("pip", orientation, needsOverlays = true),
    )

    override fun sketch(settings: LiveSettings, orientation: LiveOrientation, watermarkForced: Boolean): SceneSketch =
        SceneSketch(NormRect.FULL, gameBackdrop = false, camera = null, cameraShape = settings.camera.shape, chat = null, watermark = null)
}

internal class FakeCamera : LiveCamera {
    var available = true
    val starts = mutableListOf<Pair<Boolean, Boolean>>()
    var stops = 0
    var lastOnStopped: (() -> Unit)? = null
    override val running = MutableStateFlow(false)

    override fun available(): Boolean = available

    override fun start(
        front: Boolean,
        lowFps: Boolean,
        surfaceProvider: (width: Int, height: Int, rotationDegrees: Int) -> Surface?,
        onStopped: () -> Unit,
    ) {
        starts += front to lowFps
        lastOnStopped = onStopped
        // 照 CameraXLiveCamera：合成器回 null 等同開鏡頭失敗，直接回報停止
        if (surfaceProvider(1280, 720, 0) == null) {
            onStopped()
            return
        }
        running.value = true
    }

    /** true 時 stop() 不會馬上把 running 設回 false（模擬相機要一段時間才放掉 Surface）。 */
    var slowRelease = false

    override fun stop() {
        stops++
        if (!slowRelease) running.value = false
    }
}

internal class FakeEntitlements(var allowAll: Boolean = true) : LiveEntitlements {
    override var tier: EntitlementTier = if (allowAll) EntitlementTier.OWNED else EntitlementTier.FREE
    var started = 0
    val ended = mutableListOf<Long>()
    var trial = false
    override val trialStreamsLeft = MutableStateFlow<Int?>(null)
    override val revision = MutableStateFlow(0L)
    override fun allows(feature: ProFeature): Boolean = allowAll
    override fun onStreamStarted(): Boolean {
        started++
        return trial
    }

    override fun onStreamEnded(durationMs: Long) {
        ended += durationMs
    }
}

internal class FakeAnalytics : AppAnalytics {
    val events = mutableListOf<Pair<String, String?>>()
    override fun log(event: String, value: String?) {
        events += event to value
    }

    fun values(event: String) = events.filter { it.first == event }.map { it.second }
}

internal class FakeDevice : LiveDeviceMonitor {
    var thermal: ThermalLevel? = ThermalLevel.NORMAL
    var battery = BatteryInfo(80, true)
    var network = NetworkInfo(uplinkHintKbps = null, cellular = false, connected = true)
    var callListener: ((Boolean) -> Unit)? = null
    var callWatchStops = 0
    override fun thermal(): ThermalLevel? = thermal
    override fun battery(): BatteryInfo = battery
    override fun network(): NetworkInfo = network
    override fun startCallWatch(onInCall: (Boolean) -> Unit) {
        callListener = onInCall
    }

    override fun stopCallWatch() {
        callWatchStops++
        callListener = null
    }
}

internal class FakeSettingsStore(var stored: LiveSettings? = null, var deferLoad: Boolean = false) : LiveSettingsStore {
    val saved = mutableListOf<LiveSettings>()
    private var pending: ((LiveSettings?) -> Unit)? = null
    override fun load(onLoaded: (LiveSettings?) -> Unit) {
        if (deferLoad) pending = onLoaded else onLoaded(stored)
    }

    fun completeLoad() = pending?.invoke(stored)

    override fun save(settings: LiveSettings) {
        saved += settings
    }
}

internal class FakePcm : PcmSource {
    var closed = false
    override val sampleRate = 48000
    override val channels = 2
    override fun read(dst: ByteBuffer): Int = 0
    override fun close() {
        closed = true
    }
}

internal class FakeSession(override val isRemote: Boolean = false) : LiveSessionHost {
    val pcm = FakePcm()
    override val gameAudio: PcmSource = pcm
    override val isPs5: Boolean = true
}

/**
 * 錄影收尾的 IO。預設丟回 [FakeScheduler]（下一輪才做，模擬換執行緒）；[hold] 為 true 時排著不做，
 * 測試用 [runAll] 決定什麼時候做完。
 */
internal class FakeBlockingIo(private val scheduler: FakeScheduler) : LiveBlockingIo {
    var hold = false
    private val queued = ArrayList<() -> Unit>()

    override fun execute(task: () -> Unit) {
        if (hold) queued += task else scheduler.post(task)
    }

    val pending: Int get() = queued.size

    fun runAll() {
        val tasks = queued.toList()
        queued.clear()
        tasks.forEach { it() }
    }
}

/** 一組接好的引擎與假實作。 */
internal class EngineHarness(
    allowAll: Boolean = true,
    stored: LiveSettings? = null,
    deferLoad: Boolean = false,
) {
    val scheduler = FakeScheduler()
    val compositors = FakeCompositorFactory()
    val encoders = FakeEncoderFactory()
    val audio = FakeAudioFactory()
    val publishers = FakePublisherFactory()
    val recorders = FakeRecorderFactory()
    val replays = FakeReplayFactory()
    val catalog = FakeCatalog()
    val destinations = FakeDestinations()
    val scenes = FakeSceneComposer()
    val layouts = FakeLayouts()
    val camera = FakeCamera()
    val entitlements = FakeEntitlements(allowAll)
    val analytics = FakeAnalytics()
    val device = FakeDevice()
    val settingsStore = FakeSettingsStore(stored, deferLoad)
    val io = FakeBlockingIo(scheduler)
    val logs = mutableListOf<String>()

    val engine = LiveEngine(
        compositorFactory = compositors,
        encoderFactory = encoders,
        audioFactory = audio,
        publisherFactory = publishers,
        recorderFactory = recorders,
        replayFactory = replays,
        platformCatalog = catalog,
        destinationStore = destinations,
        sceneComposer = scenes,
        layoutCatalog = layouts,
        camera = camera,
        entitlements = entitlements,
        overlayFeeds = emptySet(),
        analytics = analytics,
        scheduler = scheduler,
        device = device,
        settingsStore = settingsStore,
        logger = EngineLog { logs += it },
        blockingIo = io,
    )

    init {
        scheduler.runUntilIdle()
    }

    fun idle() = scheduler.runUntilIdle()
}
