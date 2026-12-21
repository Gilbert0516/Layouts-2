package com.dylan.remotepad.core.live.video

import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLUtils
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import com.dylan.remotepad.core.live.api.CameraShape
import com.dylan.remotepad.core.live.api.CanvasSize
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.inject.Inject

/**
 * GLES 2.0 的直播合成器（docs/28 §7.2、§8.1）。
 *
 * ```
 * 解碼器 ─→ gameInputSurface（SurfaceTexture＋OES）─┐
 * CameraX ─→ 鏡頭 Surface（SurfaceTexture＋OES）────┼─→ GL 執行緒 ─→ 螢幕（GAME_ONLY／PROGRAM）
 * 點陣圖圖層（2D 紋理，版本變了才上傳）──────────────┘              ─→ 編碼器 A／B 的 input surface
 * ```
 *
 * **一個 context、多個 EGLSurface**：螢幕與每個輸出各一個 window surface，靠 `eglMakeCurrent` 切換。
 * 紋理、program、FBO 都是 context 的狀態，切 surface 不用重傳。一個 surface 都沒有的時候 current 在
 * 1×1 的 pbuffer 上（不支援就用 surfaceless），因為 `updateTexImage` 與刪 GL 物件都要有 current context。
 *
 * **config 要 `EGL_RECORDABLE_ANDROID`**：沒有它，畫進 MediaCodec input surface 的 buffer 格式
 * 編碼器不一定吃得下（有的直接黑畫面，有的 swap 失敗）。同一個 context 的所有 surface 都得用同一個
 * config，所以螢幕也用這個。
 *
 * **兩條出幀規則**照 [LiveCompositor] 的 KDoc：
 * 1. 遊戲的 `onFrameAvailable` 一到就先畫螢幕（GAME_ONLY）並 swap，不等編碼器。
 * 2. 每個輸出各自一個 [FrameTicker]，到點取最新一張來畫，`eglPresentationTimeANDROID` 標目標時間；
 *    晚了一整拍以上就跳過並回報 `onFrameDropped`。
 *
 * **所有 surface 的 swap interval 都是 0**。螢幕那一路跟 `GlVideoRenderer` 一樣是為了延遲；編碼器那幾路
 * 是為了「畫不完就跳過、不排隊」：interval 0 會讓 BufferQueue 進 async 模式，編碼器還沒消化完的那一張
 * 會被新的取代，而不是讓 `eglSwapBuffers` 卡住 GL 執行緒、連帶卡住螢幕。少數裝置上 async 模式沒生效
 * （槽位不夠時靜默失敗），swap 仍會等：每一路量 swap 耗時，連續偏慢就讓那一路跳拍（[SwapStallDetector]）。
 *
 * 狀態全部只在 GL 執行緒上讀寫；公開方法一律 post 過去。會牽涉到 Surface 生死的幾個方法
 * （`setDisplay(null)`、[removeOutput]、[openCameraInput]、[release]）會等 GL 執行緒做完才返回，
 * 呼叫端返回後就可以放心銷毀或交出那個 Surface。
 */
class GlLiveCompositor private constructor(
    private val thread: HandlerThread,
    private val handler: Handler,
) : LiveCompositor {

    @Volatile
    override var onError: ((String) -> Unit)? = null

    @Volatile
    override var onOutputError: ((outputId: String, message: String) -> Unit)? = null

    @Volatile
    private var released = false

    /**
     * [cleanupOnGl] 跑完（或確定不會跑）時歸零。`released` 已經設了但清理還在排隊或跑到一半時，
     * 同步方法與第二次 [release] 等它，才不會在 EGL surface 還沒銷毀前就返回（契約：`setDisplay(null)`
     * 返回時舊螢幕的 window surface 已經放掉）。
     */
    private val cleanupDone = CountDownLatch(1)

    /**
     * 正在等 GL 執行緒的同步任務。cleanup 開頭的 `removeCallbacksAndMessages(null)` 會把還沒跑的任務
     * 一起清掉，等待端就會空等到逾時；所以 cleanup 跑完時把這裡的 latch 全部放掉。
     */
    private val pendingSync = java.util.concurrent.ConcurrentHashMap.newKeySet<CountDownLatch>()

    /** EGL context 掉了之類整個合成器都畫不了的狀況；之後什麼都不畫，等呼叫端 release。 */
    private var dead = false

    // ---- EGL ----

    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglConfig: EGLConfig? = null
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT

    /** 沒有其他 surface 時讓 context 保持 current 的 1×1 pbuffer；用 surfaceless 時是 NO_SURFACE。 */
    private var idleSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var currentSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var hasCurrent = false

    private var programs: GlLivePrograms? = null

    // ---- 遊戲輸入 ----

    private var gameTexture = 0
    private var gameSurfaceTexture: SurfaceTexture? = null
    /**
     * init 時設一次、之後永遠不清：收播時引擎先發 `videoTap = null` 再隔一段時間 release，主執行緒若晚了
     * 才處理到，重建解碼器時還會來讀這個值。清成 null 的話 getter 會丟例外、直接崩；留著已 release 的
     * Surface，解碼器 `setOutputSurface`／`configure` 會丟「surface has been released」，正好走它既有的
     * 重建退路。init 失敗時 [create] 回 null，呼叫端拿不到還沒設好的實例。
     */
    @Volatile
    private var gameSurface: Surface? = null

    override val gameInputSurface: Surface
        get() = checkNotNull(gameSurface) { "compositor not initialized" }

    /** 解碼器實際輸出的尺寸；還沒拿到前先當 16:9。 */
    private var gameWidth = DEFAULT_GAME_WIDTH
    private var gameHeight = DEFAULT_GAME_HEIGHT

    /** 已經 queue 進來、還沒 `updateTexImage` 的畫格數（GL 執行緒上的 onFrameAvailable 累加）。 */
    private var pendingGameFrames = 0
    private var hasGameFrame = false
    private var screenScheduled = false
    private val gameMatrix = FloatArray(16)

    // ---- 鏡頭輸入 ----

    private var cameraTexture = 0
    private var cameraSurfaceTexture: SurfaceTexture? = null
    private var cameraSurface: Surface? = null
    private var cameraWidth = 0
    private var cameraHeight = 0
    private var cameraRotation = 0
    private var hasCameraFrame = false
    private val cameraStMatrix = FloatArray(16)
    private val rotateMirrorScratch = FloatArray(16)

    /** SurfaceTexture 矩陣 × 旋轉（不鏡像／鏡像各一份），每次取到新的鏡頭畫格或改旋轉才重算。 */
    private val cameraMatrix = FloatArray(16)
    private val cameraMatrixMirrored = FloatArray(16)

    // ---- 螢幕 ----

    private var displaySurface: Surface? = null
    private var displayEgl: EGLSurface = EGL14.EGL_NO_SURFACE
    private var displayMode = DisplayMode.GAME_ONLY
    private var programOutputId: String? = null
    private var displayRetries = 0
    private var displayDrops = 0
    private var displayBlankPending = false
    private var programTicker: FrameTicker? = null

    // ---- 輸出 ----

    private val outputs = HashMap<String, Output>()

    /** 先 [setScene] 後 [addOutput] 的情況：場景先存著，輸出建好時接上。 */
    private val pendingScenes = HashMap<String, SceneSnapshot>()

    // ---- 每拍重用的暫存（docs/28 §8.1：每拍不配置物件） ----

    private val identityMatrix = FloatArray(16).also { TexMatrices.setIdentity(it) }
    private val flipMatrix = FloatArray(16).also { TexMatrices.setFlipVertical(it) }
    private val placement = Placement()
    private val fullPlacement = Placement()
    private val letterboxBox = IntArray(4)
    private val querySize = IntArray(1)
    private val intScratch = IntArray(1)

    private val screenTick = Runnable {
        screenScheduled = false
        if (!released && !dead) guarded("screen frame") { latchGame() }
    }

    private val displayRetry = Runnable { if (!released && !dead) guarded("display retry") { createDisplayEgl() } }

    private val programTick = Runnable { if (!released && !dead) guarded("program frame") { onProgramTick() } }

    private val gameFrameListener = SurfaceTexture.OnFrameAvailableListener {
        // 在 GL 執行緒上（listener 綁了 handler）。同一時間只排一次：解碼器一口氣丟兩張進來時，
        // 第二張的回呼可能在第一次畫之前就到，排兩次只會白畫一次。
        pendingGameFrames++
        if (!screenScheduled) {
            screenScheduled = true
            handler.post(screenTick)
        }
    }

    private val cameraFrameListener = SurfaceTexture.OnFrameAvailableListener { texture ->
        // 鏡頭的畫格一到就取：螢幕（GAME_ONLY）不畫鏡頭、編碼器又是定時取，不立刻取的話
        // 沒有輸出時 CameraX 那邊的佇列會塞住。`updateTexImage` 本身很便宜（只是換綁 EGLImage）。
        if (released || dead || texture !== cameraSurfaceTexture) return@OnFrameAvailableListener
        guarded("camera frame") {
            texture.updateTexImage()
            texture.getTransformMatrix(cameraStMatrix)
            hasCameraFrame = true
            updateCameraMatrices()
        }
    }

    // ================= 公開介面 =================

    override fun setGameVideoSize(width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        post {
            gameWidth = width
            gameHeight = height
            // 解碼器會自己設 buffer 尺寸，這個只影響沒有 producer 尺寸時的預設值，設了無害
            gameSurfaceTexture?.setDefaultBufferSize(width, height)
        }
    }

    override fun openCameraInput(width: Int, height: Int, rotationDegrees: Int): Surface? {
        var result: Surface? = null
        // 已釋放、GL 執行緒死了或等逾時都回 null（契約：不丟例外，呼叫端當成開鏡頭失敗）
        runSync("openCameraInput") { result = openCameraOnGl(width, height, rotationDegrees) }
        return result
    }

    override fun closeCameraInput() {
        post { closeCameraOnGl() }
    }

    /**
     * surface 為 null 時同步（契約要求）：收播時串流頁會立刻把解碼器或 FSR 接回同一個螢幕 Surface，
     * 一個 Surface 同時只能有一個生產者，我們的 EGL window surface 沒放掉的話對方會 connect 失敗。
     * 所以返回前舊的那份一定已經在 GL 執行緒上銷毀；合成器已判死也照做。
     * 非 null 時非同步：建 window surface 若撞到前一個生產者還沒放手，內部自己重試。
     */
    override fun setDisplay(surface: Surface?, mode: DisplayMode, programOutputId: String?) {
        if (surface == null) {
            runSync("setDisplay(null)", DISPLAY_DETACH_TIMEOUT_MS, evenIfDead = true) {
                applyDisplay(null, mode, programOutputId)
            }
        } else {
            post { applyDisplay(surface, mode, programOutputId) }
        }
    }

    private fun applyDisplay(surface: Surface?, mode: DisplayMode, programOutputId: String?) {
        displayMode = mode
        this.programOutputId = programOutputId
        val usable = surface?.takeIf { it.isValid }
        if (usable !== displaySurface) {
            handler.removeCallbacks(displayRetry)
            destroyDisplayEgl()
            displaySurface = usable
            displayRetries = 0
            displayDrops = 0
            if (usable != null && !dead) createDisplayEgl()
        } else if (usable != null && displayEgl == EGL14.EGL_NO_SURFACE && !dead) {
            // 同一個 Surface 再給一次：上次可能建失敗或 swap 失敗被收掉了，重試
            handler.removeCallbacks(displayRetry)
            displayRetries = 0
            displayDrops = 0
            createDisplayEgl()
        }
        if (dead) return
        updateProgramTicker()
        if (displayMode == DisplayMode.GAME_ONLY) drawGameOnlyDisplay()
    }

    override fun addOutput(id: String, surface: Surface, size: CanvasSize, fps: Int, onFrameDropped: (() -> Unit)?) {
        post { addOutputOnGl(id, surface, size, fps, onFrameDropped) }
    }

    override fun setOutputFps(id: String, fps: Int) {
        post {
            val output = outputs[id] ?: return@post
            output.ticker.setFps(fps)
            handler.removeCallbacks(output.tick)
            scheduleTick(output)
        }
    }

    override fun removeOutput(id: String) {
        // 同步：呼叫端接著就會 stop 編碼器、釋放 input surface，GL 執行緒不能還在往裡面畫
        runSync("removeOutput") {
            pendingScenes.remove(id)
            outputs.remove(id)?.let { destroyOutput(it) }
        }
    }

    override fun setScene(outputId: String, scene: SceneSnapshot) {
        post {
            val output = outputs[outputId]
            if (output == null) {
                pendingScenes[outputId] = scene
            } else {
                applyScene(output, scene)
            }
        }
    }

    override fun release() {
        val onGlThread = Looper.myLooper() == thread.looper
        if (!markReleased()) {
            // 第二次 release（例如引擎的收尾與 onError 撞在一起）：等第一次的清理跑完再返回，
            // 呼叫端返回後會當成 Surface 都已經放掉。在 GL 執行緒上不等（清理排在自己後面，等了只會逾時）
            if (!onGlThread) awaitCleanup(RELEASE_TIMEOUT_MS, "release")
            return
        }
        if (onGlThread) {
            // 從 onError 之類的回呼裡直接 release：已經在 GL 執行緒上，不能等自己
            try {
                cleanupOnGl()
            } finally {
                finishCleanup()
            }
            thread.quitSafely()
            return
        }
        val posted = handler.post {
            try {
                cleanupOnGl()
            } finally {
                finishCleanup()
            }
        }
        // 等 GL 解構真的跑完再退出執行緒，否則它會在一個已經死掉的 looper 上排隊（同 GlVideoRenderer）
        if (posted) awaitCleanup(RELEASE_TIMEOUT_MS, "release") else finishCleanup()
        thread.quitSafely()
    }

    /** 第一個呼叫的人拿到 true。`released` 是 @Volatile，check-then-set 要鎖起來才不會兩邊都以為自己是第一個。 */
    private fun markReleased(): Boolean = synchronized(cleanupDone) {
        if (released) return@synchronized false
        released = true
        true
    }

    /** 清理跑完：放掉所有在等的人（包括被 `removeCallbacksAndMessages` 清掉、永遠不會跑的同步任務）。 */
    private fun finishCleanup() {
        cleanupDone.countDown()
        for (latch in pendingSync) latch.countDown()
    }

    private fun awaitCleanup(timeoutMs: Long, label: String) {
        if (timeoutMs <= 0) return
        val finished = runCatching { cleanupDone.await(timeoutMs, TimeUnit.MILLISECONDS) }.getOrDefault(false)
        if (!finished) Log.w(TAG, "$label timed out waiting for cleanup")
    }

    // ================= 初始化 =================

    /** 在 GL 執行緒上把 EGL、program、遊戲輸入建起來。失敗回 false，殘局交給 [cleanupOnGl]。 */
    private fun initOnGlThread(): Boolean {
        val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        if (display == EGL14.EGL_NO_DISPLAY) {
            Log.w(TAG, "eglGetDisplay failed")
            return false
        }
        val version = IntArray(2)
        if (!EGL14.eglInitialize(display, version, 0, version, 1)) {
            Log.w(TAG, "eglInitialize failed: 0x${Integer.toHexString(EGL14.eglGetError())}")
            return false
        }
        eglDisplay = display

        val chosen = chooseConfig(display) ?: return false
        eglConfig = chosen.config

        val context = EGL14.eglCreateContext(
            display, chosen.config, EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0,
        )
        if (context == null || context == EGL14.EGL_NO_CONTEXT) {
            Log.w(TAG, "eglCreateContext failed: 0x${Integer.toHexString(EGL14.eglGetError())}")
            return false
        }
        eglContext = context

        if (chosen.pbuffer) {
            val pbuffer = EGL14.eglCreatePbufferSurface(
                display, chosen.config,
                intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0,
            )
            if (pbuffer == null || pbuffer == EGL14.EGL_NO_SURFACE) {
                Log.w(TAG, "eglCreatePbufferSurface failed: 0x${Integer.toHexString(EGL14.eglGetError())}")
                return false
            }
            idleSurface = pbuffer
        }
        if (!EGL14.eglMakeCurrent(display, idleSurface, idleSurface, context)) {
            Log.w(TAG, "eglMakeCurrent(idle) failed: 0x${Integer.toHexString(EGL14.eglGetError())}")
            return false
        }
        currentSurface = idleSurface
        hasCurrent = true

        programs = runCatching { GlLivePrograms.build() }
            .onFailure { Log.w(TAG, "shader build failed", it) }
            .getOrNull() ?: return false

        gameTexture = createExternalTexture()
        val surfaceTexture = SurfaceTexture(gameTexture).apply {
            setDefaultBufferSize(gameWidth, gameHeight)
            setOnFrameAvailableListener(gameFrameListener, handler)
        }
        gameSurfaceTexture = surfaceTexture
        gameSurface = Surface(surfaceTexture)
        TexMatrices.setIdentity(gameMatrix)

        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        GLES20.glDisable(GLES20.GL_CULL_FACE)
        GLES20.glDisable(GLES20.GL_DITHER)
        // 所有圖層都輸出 premultiplied alpha；目的地的 alpha 經這條式子永遠停在 1
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        fullPlacement.set(0f, 0f, 1f, 1f)
        // 只記 log 不判失敗：有的驅動會在 eglMakeCurrent 之後留一個無害的舊錯誤碼
        logGlError("init")
        return true
    }

    private class ChosenConfig(val config: EGLConfig, val pbuffer: Boolean)

    /**
     * 先找「window＋pbuffer＋recordable」；有些驅動的 recordable config 不帶 pbuffer，
     * 這時退到只要 window，idle 時改用 `EGL_KHR_surfaceless_context`（沒有就放棄）。
     */
    private fun chooseConfig(display: EGLDisplay): ChosenConfig? {
        findConfig(display, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT)?.let { return ChosenConfig(it, pbuffer = true) }
        val extensions = EGL14.eglQueryString(display, EGL14.EGL_EXTENSIONS).orEmpty()
        if (!extensions.contains("EGL_KHR_surfaceless_context")) {
            Log.w(TAG, "no recordable pbuffer config and no surfaceless context")
            return null
        }
        findConfig(display, EGL14.EGL_WINDOW_BIT)?.let { return ChosenConfig(it, pbuffer = false) }
        Log.w(TAG, "eglChooseConfig found no recordable ES2 config")
        return null
    }

    private fun findConfig(display: EGLDisplay, surfaceType: Int): EGLConfig? {
        val attributes = intArrayOf(
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_SURFACE_TYPE, surfaceType,
            EGLExt.EGL_RECORDABLE_ANDROID, 1,
            EGL14.EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val count = IntArray(1)
        if (!EGL14.eglChooseConfig(display, attributes, 0, configs, 0, 1, count, 0) || count[0] <= 0) return null
        return configs[0]
    }

    private fun createExternalTexture(): Int {
        GLES20.glGenTextures(1, intScratch, 0)
        val texture = intScratch[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texture)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        return texture
    }

    // ================= EGL surface 切換 =================

    /** @return 是否成功；context 掉了會順便判死。 */
    private fun makeCurrent(surface: EGLSurface): Boolean {
        if (hasCurrent && surface == currentSurface) return true
        if (!EGL14.eglMakeCurrent(eglDisplay, surface, surface, eglContext)) {
            val error = EGL14.eglGetError()
            Log.w(TAG, "eglMakeCurrent failed: 0x${Integer.toHexString(error)}")
            if (error == EGL14.EGL_CONTEXT_LOST || error == EGL14.EGL_BAD_CONTEXT || error == EGL14.EGL_BAD_DISPLAY) {
                fatal("eglMakeCurrent failed: 0x${Integer.toHexString(error)}")
            } else {
                // 失敗時 EGL 會保持原本的 current，但原本那個可能就是壞掉的 surface：退回 idle 保底
                makeIdleCurrent()
            }
            return false
        }
        currentSurface = surface
        hasCurrent = true
        return true
    }

    private fun makeIdleCurrent() {
        if (hasCurrent && currentSurface == idleSurface) return
        if (EGL14.eglMakeCurrent(eglDisplay, idleSurface, idleSurface, eglContext)) {
            currentSurface = idleSurface
            hasCurrent = true
        } else {
            val error = EGL14.eglGetError()
            // 失敗時 EGL 保持原本的 current，原本那個 surface 就一直被綁著：之後對它 eglDestroySurface
            // 只會被延後（libEGL 的 surface 物件被 current 的 context 持有參照），native window 也一直
            // connect 著，接手的生產者連不上。退一步把 context 整個放掉，讓銷毀能真的生效。
            EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            currentSurface = EGL14.EGL_NO_SURFACE
            hasCurrent = false
            fatal("eglMakeCurrent(idle) failed: 0x${Integer.toHexString(error)}")
        }
    }

    /** 銷毀一個 EGLSurface 前先離開它：銷毀 current 的 surface 要等它不再 current 才真的放掉。 */
    private fun destroyEglSurface(surface: EGLSurface) {
        if (surface == EGL14.EGL_NO_SURFACE) return
        if (currentSurface == surface) makeIdleCurrent()
        EGL14.eglDestroySurface(eglDisplay, surface)
    }

    private fun surfaceSize(surface: EGLSurface, out: IntArray): Boolean {
        EGL14.eglQuerySurface(eglDisplay, surface, EGL14.EGL_WIDTH, querySize, 0)
        out[0] = querySize[0]
        EGL14.eglQuerySurface(eglDisplay, surface, EGL14.EGL_HEIGHT, querySize, 0)
        out[1] = querySize[0]
        return out[0] > 0 && out[1] > 0
    }

    // ================= 遊戲畫面與螢幕 =================

    /**
     * 把排隊中的遊戲畫格全部取完，停在最新的一張。
     *
     * 每次 `updateTexImage` 只前進一張；解碼器一次塞兩張時只取一張的話，畫面會永遠慢一拍
     * （之後每來一張回呼只前進一張）。取到新畫格就先畫螢幕（規則 1），編碼器節拍裡呼叫也一樣。
     */
    private fun latchGame(): Boolean {
        if (pendingGameFrames <= 0) return false
        val texture = gameSurfaceTexture ?: return false
        var count = pendingGameFrames
        pendingGameFrames = 0
        while (count > 0) {
            texture.updateTexImage()
            count--
        }
        texture.getTransformMatrix(gameMatrix)
        hasGameFrame = true
        if (displayMode == DisplayMode.GAME_ONLY) drawGameOnlyDisplay()
        return true
    }

    /** GAME_ONLY：遊戲紋理拉滿整個螢幕 surface，比例由 SurfaceView 的尺寸負責。 */
    private fun drawGameOnlyDisplay() {
        if (displayEgl == EGL14.EGL_NO_SURFACE) return
        if (!hasGameFrame && !displayBlankPending) return
        val programs = programs ?: return
        if (!makeCurrent(displayEgl)) {
            dropDisplayEgl("makeCurrent")
            return
        }
        if (!surfaceSize(displayEgl, letterboxBox)) return
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        GLES20.glViewport(0, 0, letterboxBox[0], letterboxBox[1])
        // 每一格都 clear：tile-based GPU 上 clear 等於告訴驅動不用把上一格的內容讀回 tile
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        if (hasGameFrame) {
            GLES20.glDisable(GLES20.GL_BLEND)
            val program = programs.external
            GLES20.glUseProgram(program.id)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, gameTexture)
            GLES20.glUniform1f(program.alpha, 1f)
            drawQuad(program, fullPlacement, gameMatrix)
        }
        displayBlankPending = false
        swapDisplay()
    }

    private fun swapDisplay() {
        if (EGL14.eglSwapBuffers(eglDisplay, displayEgl)) return
        val error = EGL14.eglGetError()
        when (error) {
            EGL14.EGL_CONTEXT_LOST -> fatal("display eglSwapBuffers: context lost")
            // Surface 被系統收掉（退到背景、SurfaceView 銷毀）：收掉自己這一份就好，編碼器那幾路照常
            EGL14.EGL_BAD_SURFACE, EGL14.EGL_BAD_NATIVE_WINDOW, EGL14.EGL_BAD_ALLOC ->
                dropDisplayEgl("eglSwapBuffers 0x${Integer.toHexString(error)}")
            else -> Log.w(TAG, "display eglSwapBuffers failed: 0x${Integer.toHexString(error)}")
        }
    }

    private fun createDisplayEgl() {
        val surface = displaySurface ?: return
        if (displayEgl != EGL14.EGL_NO_SURFACE) return
        if (!surface.isValid) return
        val egl = EGL14.eglCreateWindowSurface(eglDisplay, eglConfig, surface, SURFACE_ATTRIBUTES, 0)
        if (egl == null || egl == EGL14.EGL_NO_SURFACE) {
            val error = EGL14.eglGetError()
            // 最常見的是 EGL_BAD_ALLOC「already connected」：串流頁剛把解碼器從這個 Surface 換到
            // gameInputSurface，解碼器那邊還沒 disconnect。等一下再試，不要當成錯誤。
            if (displayRetries < DISPLAY_RETRY_MAX) {
                displayRetries++
                handler.postDelayed(displayRetry, DISPLAY_RETRY_DELAY_MS)
            } else {
                Log.w(TAG, "display eglCreateWindowSurface gave up: 0x${Integer.toHexString(error)}")
            }
            return
        }
        displayEgl = egl
        if (makeCurrent(egl)) {
            // swap interval 是跟著 surface 走的，每個新 surface 都要設
            EGL14.eglSwapInterval(eglDisplay, 0)
        }
        displayBlankPending = true
        updateProgramTicker()
        if (displayMode == DisplayMode.GAME_ONLY) drawGameOnlyDisplay()
    }

    private fun destroyDisplayEgl() {
        if (displayEgl == EGL14.EGL_NO_SURFACE) return
        destroyEglSurface(displayEgl)
        displayEgl = EGL14.EGL_NO_SURFACE
        updateProgramTicker()
    }

    /**
     * swap 或 makeCurrent 失敗：螢幕那一份收掉。
     *
     * SurfaceView 銷毀再重建時給的是**同一個** Java `Surface` 物件（底下換了 native window），
     * 串流頁若沒有先給 null 就直接再給一次，舊的 EGLSurface 會在 swap 時失敗。Surface 還有效的話
     * 就自己重建幾次，不必等呼叫端。
     */
    private fun dropDisplayEgl(reason: String) {
        Log.w(TAG, "display surface dropped: $reason")
        destroyDisplayEgl()
        if (displaySurface?.isValid == true && displayDrops < DISPLAY_DROP_MAX) {
            displayDrops++
            displayRetries = 0
            handler.removeCallbacks(displayRetry)
            handler.postDelayed(displayRetry, DISPLAY_RETRY_DELAY_MS)
        }
    }

    private fun updateProgramTicker() {
        val wanted = displayMode == DisplayMode.PROGRAM && displayEgl != EGL14.EGL_NO_SURFACE
        if (wanted && programTicker == null) {
            programTicker = FrameTicker(PROGRAM_FPS, System.nanoTime())
            handler.post(programTick)
        } else if (!wanted && programTicker != null) {
            handler.removeCallbacks(programTick)
            programTicker = null
        }
    }

    /** PROGRAM：把指定輸出的場景再畫一次到螢幕上，等比置中、四周黑。約 15 fps 就夠預覽用。 */
    private fun onProgramTick() {
        val ticker = programTicker ?: return
        if (ticker.onTick(System.nanoTime())) {
            latchGame()
            drawProgramDisplay()
        }
        if (programTicker === ticker) {
            val delay = FrameTicker.delayMillis(ticker.nextTargetNs, System.nanoTime())
            handler.postAtTime(programTick, SystemClock.uptimeMillis() + delay)
        }
    }

    private fun drawProgramDisplay() {
        if (displayEgl == EGL14.EGL_NO_SURFACE) return
        val programs = programs ?: return
        if (!makeCurrent(displayEgl)) {
            dropDisplayEgl("makeCurrent")
            return
        }
        if (!surfaceSize(displayEgl, letterboxBox)) return
        val surfaceWidth = letterboxBox[0]
        val surfaceHeight = letterboxBox[1]
        val output = programOutputId?.let { outputs[it] }
        if (output == null) {
            // 還沒開播（沒有那個輸出）：先放等比置中的遊戲畫面，預覽不要黑著
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            GLES20.glViewport(0, 0, surfaceWidth, surfaceHeight)
            GLES20.glClearColor(0f, 0f, 0f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            if (hasGameFrame) {
                LayerGeometry.place(0f, 0f, 1f, 1f, GameFit.FIT, gameWidth, gameHeight, surfaceWidth, surfaceHeight, placement)
                GLES20.glDisable(GLES20.GL_BLEND)
                val program = programs.external
                GLES20.glUseProgram(program.id)
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
                GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, gameTexture)
                GLES20.glUniform1f(program.alpha, 1f)
                drawQuad(program, placement, gameMatrix)
            }
        } else {
            LayerGeometry.letterbox(output.size.width, output.size.height, surfaceWidth, surfaceHeight, letterboxBox)
            renderScene(
                output = output,
                viewportX = letterboxBox[0],
                viewportY = letterboxBox[1],
                viewportWidth = letterboxBox[2],
                viewportHeight = letterboxBox[3],
                surfaceWidth = surfaceWidth,
                surfaceHeight = surfaceHeight,
            )
        }
        swapDisplay()
    }

    // ================= 鏡頭 =================

    private fun openCameraOnGl(width: Int, height: Int, rotationDegrees: Int): Surface? {
        if (released || dead) return null
        // 重複呼叫是正常的：螢幕轉向時鏡頭那邊會帶新的角度再來一次，Surface 不變、只更新參數
        if (width > 0 && height > 0) {
            cameraWidth = width
            cameraHeight = height
        }
        cameraRotation = rotationDegrees
        var texture = cameraSurfaceTexture
        if (texture == null) {
            cameraTexture = createExternalTexture()
            texture = SurfaceTexture(cameraTexture)
            texture.setOnFrameAvailableListener(cameraFrameListener, handler)
            cameraSurfaceTexture = texture
            cameraSurface = Surface(texture)
            hasCameraFrame = false
            TexMatrices.setIdentity(cameraStMatrix)
        }
        // 鏡頭的 buffer 尺寸是 Camera2 依這個預設值挑的（CameraX 也要求先設好再交出 Surface）
        if (width > 0 && height > 0) texture.setDefaultBufferSize(width, height)
        updateCameraMatrices()
        return cameraSurface
    }

    private fun closeCameraOnGl() {
        val texture = cameraSurfaceTexture ?: return
        texture.setOnFrameAvailableListener(null)
        runCatching { cameraSurface?.release() }
        runCatching { texture.release() }
        if (cameraTexture != 0) {
            intScratch[0] = cameraTexture
            GLES20.glDeleteTextures(1, intScratch, 0)
        }
        cameraSurfaceTexture = null
        cameraSurface = null
        cameraTexture = 0
        hasCameraFrame = false
    }

    /**
     * 鏡頭的最終取樣矩陣 = SurfaceTexture 矩陣 × 旋轉（× 鏡像）。
     *
     * rotationDegrees 的語意是「乘完 SurfaceTexture 矩陣之後還要順時針轉幾度」，所以旋轉放在
     * 矩陣乘法的右邊（先作用在顯示座標上）。鏡像只照 [CameraLayer.mirror]：場景那邊已經把
     * 「前鏡頭被相機服務翻過一次」算進去了，這裡不依前後鏡頭再多翻。
     */
    private fun updateCameraMatrices() {
        TexMatrices.setRotateMirror(cameraRotation, false, rotateMirrorScratch)
        TexMatrices.multiply(cameraMatrix, cameraStMatrix, rotateMirrorScratch)
        TexMatrices.setRotateMirror(cameraRotation, true, rotateMirrorScratch)
        TexMatrices.multiply(cameraMatrixMirrored, cameraStMatrix, rotateMirrorScratch)
    }

    // ================= 輸出 =================

    private inner class Output(
        val id: String,
        val egl: EGLSurface,
        val size: CanvasSize,
        val ticker: FrameTicker,
        val onFrameDropped: (() -> Unit)?,
    ) {
        var scene: SceneSnapshot = EMPTY_SCENE
        val bitmaps = HashMap<String, BitmapTexture>()
        var blur: BlurTargets? = null
        var removed = false

        /** 量這一路的 swap 耗時；卡住就讓 [skipNext] 跳過下一拍（[SwapStallDetector]）。 */
        val stall = SwapStallDetector()
        var skipNext = false
        var stallLogged = false
        val tick = Runnable { if (!released && !dead) guarded("output frame") { onOutputTick(this) } }
    }

    private fun addOutputOnGl(id: String, surface: Surface, size: CanvasSize, fps: Int, onFrameDropped: (() -> Unit)?) {
        outputs.remove(id)?.let { destroyOutput(it) }
        if (size.width <= 0 || size.height <= 0) {
            reportOutputError(id, "output $id has invalid size ${size.width}x${size.height}")
            return
        }
        val egl = EGL14.eglCreateWindowSurface(eglDisplay, eglConfig, surface, SURFACE_ATTRIBUTES, 0)
        if (egl == null || egl == EGL14.EGL_NO_SURFACE) {
            // 雙格式時第二張畫布建不起來，不能把主畫布與螢幕一起拖垮：只報這一路
            reportOutputError(id, "output $id eglCreateWindowSurface failed: 0x${Integer.toHexString(EGL14.eglGetError())}")
            return
        }
        if (makeCurrent(egl)) EGL14.eglSwapInterval(eglDisplay, 0)
        val output = Output(id, egl, size, FrameTicker(fps, System.nanoTime()), onFrameDropped)
        pendingScenes.remove(id)?.let { applyScene(output, it) }
        outputs[id] = output
        scheduleTick(output)
    }

    private fun scheduleTick(output: Output) {
        if (output.removed) return
        val delay = FrameTicker.delayMillis(output.ticker.nextTargetNs, System.nanoTime())
        handler.postAtTime(output.tick, SystemClock.uptimeMillis() + delay)
    }

    private fun onOutputTick(output: Output) {
        if (output.removed) return
        if (output.ticker.onTick(System.nanoTime())) {
            var skipped = output.ticker.lastSkipped
            while (skipped > 0 && !output.removed) {
                output.onFrameDropped?.invoke()
                skipped--
            }
            if (!output.removed) {
                if (output.skipNext) {
                    // 上一次 swap 判定卡住：這一拍讓出 GL 執行緒給螢幕，記成掉幀（docs/28 §7.2 第 3 點）
                    output.skipNext = false
                    output.onFrameDropped?.invoke()
                } else {
                    drawOutput(output, output.ticker.lastFrameNs)
                }
            }
        }
        scheduleTick(output)
    }

    private fun drawOutput(output: Output, presentationNs: Long) {
        // 節拍到了先把還沒取的遊戲畫格取掉；有新的就會先畫螢幕（規則 1）
        latchGame()
        if (output.removed || dead) return
        if (!makeCurrent(output.egl)) {
            breakOutput(output, "eglMakeCurrent")
            return
        }
        renderScene(
            output = output,
            viewportX = 0,
            viewportY = 0,
            viewportWidth = output.size.width,
            viewportHeight = output.size.height,
            surfaceWidth = output.size.width,
            surfaceHeight = output.size.height,
        )
        // Surface 輸入的編碼器會把這個奈秒值換成微秒，從 presentationTimeUs 帶出來（docs/28 §7.3）
        EGLExt.eglPresentationTimeANDROID(eglDisplay, output.egl, presentationNs)
        val swapStartNs = System.nanoTime()
        val swapped = EGL14.eglSwapBuffers(eglDisplay, output.egl)
        if (swapped && output.stall.onSwap(System.nanoTime() - swapStartNs)) {
            // swap interval 0 理應讓 swap 不等編碼器；連續偏慢代表這台的 async 模式沒生效，
            // 這一路主動降一半幀率，螢幕優先（SwapStallDetector 的 KDoc）
            output.skipNext = true
            if (!output.stallLogged) {
                output.stallLogged = true
                Log.w(TAG, "output ${output.id} eglSwapBuffers keeps blocking; skipping frames to protect the display")
            }
        }
        if (!swapped) {
            val error = EGL14.eglGetError()
            when (error) {
                EGL14.EGL_CONTEXT_LOST -> fatal("output eglSwapBuffers: context lost")
                EGL14.EGL_BAD_SURFACE, EGL14.EGL_BAD_NATIVE_WINDOW, EGL14.EGL_BAD_ALLOC ->
                    breakOutput(output, "eglSwapBuffers 0x${Integer.toHexString(error)}")
                else -> Log.w(TAG, "output ${output.id} eglSwapBuffers failed: 0x${Integer.toHexString(error)}")
            }
        }
    }

    /**
     * 輸出的 Surface 壞了（多半是編碼器在 [removeOutput] 之前就被釋放，或編碼器自己出錯）。
     * 這一路停掉並經 [onOutputError] 回報；其他輸出與螢幕照常。
     */
    private fun breakOutput(output: Output, reason: String) {
        if (output.removed) return
        outputs.remove(output.id)
        destroyOutput(output)
        reportOutputError(output.id, "output ${output.id} stopped: $reason")
    }

    private fun destroyOutput(output: Output) {
        output.removed = true
        handler.removeCallbacks(output.tick)
        destroyEglSurface(output.egl)
        output.bitmaps.values.forEach { it.delete() }
        output.bitmaps.clear()
        output.blur?.delete()
        output.blur = null
    }

    /** 換場景時順手刪掉不再用到的點陣圖紋理與模糊用的 FBO（不在每拍做）。 */
    private fun applyScene(output: Output, scene: SceneSnapshot) {
        output.scene = scene
        if (output.bitmaps.isNotEmpty()) {
            val alive = HashSet<String>()
            for (layer in scene.layers) {
                if (layer is BitmapLayer) alive += layer.id
            }
            val iterator = output.bitmaps.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (entry.key !in alive) {
                    entry.value.delete()
                    iterator.remove()
                }
            }
        }
        if (!sceneNeedsBlur(scene)) {
            output.blur?.delete()
            output.blur = null
        }
    }

    // ================= 畫一個場景 =================

    /**
     * 把 [output] 的場景畫到目前 current 的 surface。
     *
     * 模糊底圖的 FBO 先畫完才綁回預設 framebuffer：tile-based GPU 上中途切 FBO 再切回來，
     * 驅動得把螢幕那張的 tile 存出去再讀回來，很貴。
     *
     * 圖層的比例一律用輸出的畫布尺寸算，viewport 只拿來換算像素（鏡頭遮罩的 1px 抗鋸齒、邊框粗細），
     * 所以同一個場景畫到 1080p 的編碼器與縮小的預覽上，構圖一樣。
     */
    private fun renderScene(
        output: Output,
        viewportX: Int,
        viewportY: Int,
        viewportWidth: Int,
        viewportHeight: Int,
        surfaceWidth: Int,
        surfaceHeight: Int,
    ) {
        val programs = programs ?: return
        val scene = output.scene
        val canvasWidth = output.size.width
        val canvasHeight = output.size.height
        val blurReady = hasGameFrame && sceneNeedsBlur(scene) && prepareBlur(output, programs, canvasWidth, canvasHeight)

        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        val letterboxed = viewportX != 0 || viewportY != 0 || viewportWidth != surfaceWidth || viewportHeight != surfaceHeight
        if (letterboxed) {
            GLES20.glViewport(0, 0, surfaceWidth, surfaceHeight)
            GLES20.glClearColor(0f, 0f, 0f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            GLES20.glEnable(GLES20.GL_SCISSOR_TEST)
            GLES20.glScissor(viewportX, viewportY, viewportWidth, viewportHeight)
        }
        GLES20.glViewport(viewportX, viewportY, viewportWidth, viewportHeight)
        val background = scene.backgroundColor
        val alpha = ((background ushr 24) and 0xFF) / 255f
        GLES20.glClearColor(
            ((background shr 16) and 0xFF) / 255f * alpha,
            ((background shr 8) and 0xFF) / 255f * alpha,
            (background and 0xFF) / 255f * alpha,
            1f,
        )
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        if (letterboxed) GLES20.glDisable(GLES20.GL_SCISSOR_TEST)

        val layers = scene.layers
        for (i in layers.indices) {
            when (val layer = layers[i]) {
                is GameLayer -> drawGameLayer(layer, output, programs, blurReady, canvasWidth, canvasHeight)
                is CameraLayer -> drawCameraLayer(layer, programs, canvasWidth, canvasHeight, viewportWidth, viewportHeight)
                is BitmapLayer -> drawBitmapLayer(layer, output, programs)
            }
        }
    }

    private fun sceneNeedsBlur(scene: SceneSnapshot): Boolean {
        val layers = scene.layers
        for (i in layers.indices) {
            val layer = layers[i]
            if (layer is GameLayer && layer.blurredBackdrop && layer.alpha > 0f) return true
        }
        return false
    }

    private fun drawGameLayer(
        layer: GameLayer,
        output: Output,
        programs: GlLivePrograms,
        blurReady: Boolean,
        canvasWidth: Int,
        canvasHeight: Int,
    ) {
        if (!hasGameFrame || layer.alpha <= 0f) return
        val alpha = layer.alpha.coerceAtMost(1f)
        setBlend(alpha < 1f)
        if (layer.blurredBackdrop && blurReady) {
            val blur = output.blur
            if (blur != null) {
                val program = programs.texture
                GLES20.glUseProgram(program.id)
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, blur.textureA)
                GLES20.glUniform1f(program.alpha, alpha)
                drawQuad(program, fullPlacement, identityMatrix)
            }
        }
        LayerGeometry.place(layer.rect, layer.fit, gameWidth, gameHeight, canvasWidth, canvasHeight, placement)
        if (placement.isEmpty) return
        val program = programs.external
        GLES20.glUseProgram(program.id)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, gameTexture)
        GLES20.glUniform1f(program.alpha, alpha)
        drawQuad(program, placement, gameMatrix)
    }

    private fun drawCameraLayer(
        layer: CameraLayer,
        programs: GlLivePrograms,
        canvasWidth: Int,
        canvasHeight: Int,
        viewportWidth: Int,
        viewportHeight: Int,
    ) {
        if (!hasCameraFrame || cameraSurfaceTexture == null || layer.alpha <= 0f) return
        if (layer.shape == CameraShape.CIRCLE) {
            LayerGeometry.centeredSquare(layer.rect, canvasWidth, canvasHeight, placement)
        } else {
            placement.set(layer.rect)
        }
        // 正過來之後的寬高：SurfaceTexture 矩陣自己轉了 90 度、與 rotationDegrees 是 90／270，
        // 兩者恰好一個成立才對調（手機上相機服務常把感光元件方向寫進矩陣，兩個都成立時等於沒轉）
        val swapped = TexMatrices.cameraAxesSwapped(cameraStMatrix, cameraRotation)
        val uprightWidth = if (swapped) cameraHeight else cameraWidth
        val uprightHeight = if (swapped) cameraWidth else cameraHeight
        LayerGeometry.place(
            placement.left, placement.top, placement.right, placement.bottom,
            GameFit.FILL, uprightWidth, uprightHeight, canvasWidth, canvasHeight, placement,
        )
        if (placement.isEmpty) return

        val widthPx = placement.width * viewportWidth
        val heightPx = placement.height * viewportHeight
        val shortSidePx = minOf(widthPx, heightPx)
        val radius = when (layer.shape) {
            CameraShape.RECT -> 0f
            CameraShape.ROUNDED -> shortSidePx * ROUNDED_RADIUS_RATIO
            CameraShape.CIRCLE -> shortSidePx / 2f
        }
        val borderPx = if (layer.borderWidth > 0f) layer.borderWidth * minOf(viewportWidth, viewportHeight) else 0f
        val border = layer.borderColor

        setBlend(true)
        val program = programs.camera
        GLES20.glUseProgram(program.id)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraTexture)
        GLES20.glUniform1f(program.alpha, layer.alpha.coerceAtMost(1f))
        GLES20.glUniform2f(program.sizePx, widthPx, heightPx)
        GLES20.glUniform1f(program.radius, radius)
        GLES20.glUniform1f(program.borderPx, borderPx)
        GLES20.glUniform4f(
            program.borderColor,
            ((border shr 16) and 0xFF) / 255f,
            ((border shr 8) and 0xFF) / 255f,
            (border and 0xFF) / 255f,
            ((border ushr 24) and 0xFF) / 255f,
        )
        drawQuad(program, placement, if (layer.mirror) cameraMatrixMirrored else cameraMatrix)
    }

    private fun drawBitmapLayer(layer: BitmapLayer, output: Output, programs: GlLivePrograms) {
        if (layer.alpha <= 0f) return
        val texture = bindBitmap(output, layer) ?: return
        placement.set(layer.rect)
        if (placement.isEmpty) return
        setBlend(true)
        val program = programs.texture
        GLES20.glUseProgram(program.id)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture.id)
        GLES20.glUniform1f(program.alpha, layer.alpha.coerceAtMost(1f))
        drawQuad(program, placement, flipMatrix)
    }

    private fun setBlend(enabled: Boolean) {
        if (enabled) GLES20.glEnable(GLES20.GL_BLEND) else GLES20.glDisable(GLES20.GL_BLEND)
    }

    private fun drawQuad(program: GlLivePrograms.BaseProgram, at: Placement, texMatrix: FloatArray) {
        GLES20.glUniform4f(program.rect, at.ndcLeft, at.ndcBottom, at.ndcRight, at.ndcTop)
        GLES20.glUniform4f(program.uv, at.u0, at.v0, at.u1, at.v1)
        GLES20.glUniformMatrix4fv(program.texMatrix, 1, false, texMatrix, 0)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, GlLivePrograms.VERTEX_COUNT)
    }

    // ================= 點陣圖紋理 =================

    private class BitmapTexture(val id: Int) {
        var version = Long.MIN_VALUE
        var width = 0
        var height = 0
        var config: Bitmap.Config? = null
        var uploaded = false

        /** 上傳失敗過的 version：同一版不再試、不再印 log，換版本才重試（不用 Long? 免得每拍裝箱）。 */
        var failed = false
        var failedVersion = 0L

        fun delete() {
            GLES20.glDeleteTextures(1, intArrayOf(id), 0)
        }
    }

    /**
     * 只在 (id, version) 變了才上傳（docs/28 §8.1 第 3 點）。尺寸與格式沒變時用 texSubImage2D，
     * 不重新配置紋理記憶體。
     *
     * 紋理快取是每個輸出各一份：雙格式時兩張畫布常用同一個 id（例如浮水印）但內容不同，
     * 共用一份會每一拍來回重傳。
     */
    private fun bindBitmap(output: Output, layer: BitmapLayer): BitmapTexture? {
        val bitmap = layer.bitmap
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return null
        var texture = output.bitmaps[layer.id]
        if (texture == null) {
            GLES20.glGenTextures(1, intScratch, 0)
            texture = BitmapTexture(intScratch[0])
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture.id)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            output.bitmaps[layer.id] = texture
        }
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture.id)
        if (texture.uploaded && texture.version == layer.version) return texture
        if (texture.failed && texture.failedVersion == layer.version) return null

        // 只有 ARGB_8888 與 ALPHA_8 能放心直接上傳，其他先拷一份 8888（只在內容變時發生）：
        // - HARDWARE：像素不在 CPU 記憶體，GLUtils 直接丟例外
        // - RGBA_F16（16-bit PNG）、RGBA_1010102（10-bit HEIF／AVIF）：`inPreferredConfig = ARGB_8888` 擋不住，
        //   解碼器照樣給高精度格式。GLUtils 會用 GL_RGBA16F／GL_RGB10_A2 去呼叫 glTexImage2D，ES 2.0
        //   不認得只記一個 GL error、不丟例外，紋理不完整，取樣出來是不透明的黑塊
        // - config 是 null（非公開格式）、RGB_565、ARGB_4444：一律轉，少一種要猜的情況
        val config = bitmap.config
        val needsCopy = config != Bitmap.Config.ARGB_8888 && config != Bitmap.Config.ALPHA_8
        val source = if (needsCopy) {
            runCatching { bitmap.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull()
                ?: return uploadFailed(texture, layer, "copy from $config to ARGB_8888 failed")
        } else {
            bitmap
        }
        try {
            val sameShape = texture.uploaded &&
                texture.width == source.width &&
                texture.height == source.height &&
                texture.config == source.config
            // 先清掉之前殘留的錯誤碼，上傳後讀到的才是這一次的
            drainGlErrors()
            if (sameShape) {
                GLUtils.texSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, source)
            } else {
                GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, source, 0)
            }
            val error = GLES20.glGetError()
            if (error != GLES20.GL_NO_ERROR) {
                // 紋理內容已不可信：下次換版本時走完整的 texImage2D 重新配置
                texture.uploaded = false
                return uploadFailed(texture, layer, "GL error 0x${Integer.toHexString(error)} (config ${source.config})")
            }
            texture.width = source.width
            texture.height = source.height
            texture.config = source.config
            texture.version = layer.version
            texture.uploaded = true
            texture.failed = false
        } catch (e: IllegalArgumentException) {
            // GLUtils 認不得的格式或已 recycle：這一層不畫，其他照常
            texture.uploaded = false
            return uploadFailed(texture, layer, e.message ?: e::class.java.simpleName)
        } finally {
            if (source !== bitmap) source.recycle()
        }
        return texture
    }

    /**
     * 記下這一版上傳失敗：同一個 version 之後每一拍直接跳過這一層，不再重試、不再印 log
     * （以前每拍重試、每拍印一份 stack trace，30 fps 下 log 會被洗掉）。換版本才再試。
     */
    private fun uploadFailed(texture: BitmapTexture, layer: BitmapLayer, reason: String): BitmapTexture? {
        texture.failed = true
        texture.failedVersion = layer.version
        Log.w(TAG, "bitmap layer ${layer.id} v${layer.version} upload failed: $reason")
        return null
    }

    private fun drainGlErrors() {
        // glGetError 一次只回一個旗標，最多讀幾次就好，免得壞掉的驅動讓這裡停不下來
        for (i in 0 until GL_ERROR_DRAIN_MAX) {
            if (GLES20.glGetError() == GLES20.GL_NO_ERROR) return
        }
    }

    // ================= 模糊底圖 =================

    /** 兩張約 1/8 畫布大小的 RGBA 紋理＋FBO，來回各畫一趟（縮小→橫向模糊→直向模糊）。 */
    private class BlurTargets(
        val width: Int,
        val height: Int,
        val framebufferA: Int,
        val textureA: Int,
        val framebufferB: Int,
        val textureB: Int,
    ) {
        fun delete() {
            GLES20.glDeleteFramebuffers(2, intArrayOf(framebufferA, framebufferB), 0)
            GLES20.glDeleteTextures(2, intArrayOf(textureA, textureB), 0)
        }

        companion object {
            fun create(width: Int, height: Int): BlurTargets? {
                val textures = IntArray(2)
                val framebuffers = IntArray(2)
                GLES20.glGenTextures(2, textures, 0)
                GLES20.glGenFramebuffers(2, framebuffers, 0)
                for (i in 0 until 2) {
                    GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textures[i])
                    GLES20.glTexImage2D(
                        GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, width, height, 0,
                        GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null,
                    )
                    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
                    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
                    // ES 2.0 的 NPOT 紋理只能 CLAMP_TO_EDGE、不能 mipmap
                    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
                    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
                    GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, framebuffers[i])
                    GLES20.glFramebufferTexture2D(
                        GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, textures[i], 0,
                    )
                    val status = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER)
                    if (status != GLES20.GL_FRAMEBUFFER_COMPLETE) {
                        Log.w(TAG, "blur framebuffer incomplete: 0x${Integer.toHexString(status)}")
                        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
                        GLES20.glDeleteFramebuffers(2, framebuffers, 0)
                        GLES20.glDeleteTextures(2, textures, 0)
                        return null
                    }
                }
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
                return BlurTargets(width, height, framebuffers[0], textures[0], framebuffers[1], textures[1])
            }
        }
    }

    /**
     * 直式版面的模糊底圖（docs/28 §5.1）：遊戲畫面以 FILL 蓋滿整張畫布的取樣範圍，縮到約 1/8，
     * 橫直各模糊一趟，結果留在 [BlurTargets.textureA]。FBO 建不起來就回 false，那一層只畫清楚的那張。
     */
    private fun prepareBlur(output: Output, programs: GlLivePrograms, canvasWidth: Int, canvasHeight: Int): Boolean {
        val width = ((canvasWidth + BLUR_DOWNSCALE - 1) / BLUR_DOWNSCALE).coerceAtLeast(1)
        val height = ((canvasHeight + BLUR_DOWNSCALE - 1) / BLUR_DOWNSCALE).coerceAtLeast(1)
        var targets = output.blur
        if (targets == null || targets.width != width || targets.height != height) {
            targets?.delete()
            targets = BlurTargets.create(width, height)
            output.blur = targets
            if (targets == null) return false
        }
        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glViewport(0, 0, width, height)

        // 第一趟：遊戲 → A（縮小）。位置是整個 FBO，取樣範圍是 FILL 蓋滿畫布的那一塊
        LayerGeometry.place(0f, 0f, 1f, 1f, GameFit.FILL, gameWidth, gameHeight, canvasWidth, canvasHeight, placement)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, targets.framebufferA)
        val downsample = programs.downsample
        GLES20.glUseProgram(downsample.id)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, gameTexture)
        // 半個目標像素換成變換前的 uv，再只取矩陣的方向部分轉到紋理空間
        val du = 0.25f * (placement.u1 - placement.u0) / width
        val dv = 0.25f * (placement.v1 - placement.v0) / height
        GLES20.glUniform2f(downsample.offsetX, gameMatrix[0] * du, gameMatrix[1] * du)
        GLES20.glUniform2f(downsample.offsetY, gameMatrix[4] * dv, gameMatrix[5] * dv)
        drawQuad(downsample, placement, gameMatrix)

        // 第二趟：A → B（橫向）
        val blur = programs.blur
        GLES20.glUseProgram(blur.id)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, targets.framebufferB)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, targets.textureA)
        GLES20.glUniform2f(blur.step, BLUR_SPREAD / width, 0f)
        drawQuad(blur, fullPlacement, identityMatrix)

        // 第三趟：B → A（直向）
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, targets.framebufferA)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, targets.textureB)
        GLES20.glUniform2f(blur.step, 0f, BLUR_SPREAD / height)
        drawQuad(blur, fullPlacement, identityMatrix)
        return true
    }

    // ================= 解構 =================

    private fun cleanupOnGl() {
        handler.removeCallbacksAndMessages(null)
        runCatching {
            gameSurfaceTexture?.setOnFrameAvailableListener(null)
            if (eglDisplay != EGL14.EGL_NO_DISPLAY && eglContext != EGL14.EGL_NO_CONTEXT) {
                makeIdleCurrentQuietly()
                outputs.values.forEach { destroyOutput(it) }
                outputs.clear()
                pendingScenes.clear()
                destroyDisplayEgl()
                displaySurface = null
                closeCameraOnGl()
                programs?.destroy()
                programs = null
                if (gameTexture != 0) {
                    intScratch[0] = gameTexture
                    GLES20.glDeleteTextures(1, intScratch, 0)
                    gameTexture = 0
                }
            }
            // gameSurface 只 release 不清 null（見欄位的 KDoc）
            runCatching { gameSurface?.release() }
            runCatching { gameSurfaceTexture?.release() }
            gameSurfaceTexture = null
            if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                hasCurrent = false
                if (idleSurface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(eglDisplay, idleSurface)
                idleSurface = EGL14.EGL_NO_SURFACE
                if (eglContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(eglDisplay, eglContext)
                eglContext = EGL14.EGL_NO_CONTEXT
                EGL14.eglReleaseThread()
                // Android 的 eglTerminate 對 default display 是 ref-count 的，不會影響 HWUI 或其他 GL 使用者
                EGL14.eglTerminate(eglDisplay)
                eglDisplay = EGL14.EGL_NO_DISPLAY
            }
        }.onFailure { Log.w(TAG, "release failed", it) }
    }

    /** 解構時用：失敗也不判死、不回報，能收多少收多少。 */
    private fun makeIdleCurrentQuietly() {
        if (EGL14.eglMakeCurrent(eglDisplay, idleSurface, idleSurface, eglContext)) {
            currentSurface = idleSurface
            hasCurrent = true
        }
    }

    // ================= 執行緒與錯誤 =================

    private fun post(block: () -> Unit) {
        if (released) return
        handler.post { if (!released && !dead) guarded("post") { block() } }
    }

    /**
     * 在 GL 執行緒上跑完才返回。已經在 GL 執行緒上就直接跑（避免自己等自己）。
     * 逾時（GL 執行緒卡住）就放棄等待，寧可讓呼叫端繼續也不要 ANR。
     *
     * **release 進行中**：`released` 已設、清理還沒跑完時，這裡要做的事（銷毀螢幕或輸出的 EGL surface）
     * 會由清理一起做掉，所以不跑 block、改成等清理跑完（同一個逾時）再返回。任務排進去之後才被
     * release 搶先、或被清理的 `removeCallbacksAndMessages` 吃掉，也一樣等到清理跑完（[finishCleanup]
     * 會放掉 [pendingSync] 裡的 latch）。在 GL 執行緒上不等：清理排在自己後面，等了只會逾時。
     */
    private fun runSync(
        label: String,
        timeoutMs: Long = SYNC_TIMEOUT_MS,
        evenIfDead: Boolean = false,
        block: () -> Unit,
    ) {
        val onGlThread = Looper.myLooper() == thread.looper
        if (released) {
            if (!onGlThread) awaitCleanup(timeoutMs, label)
            return
        }
        if (onGlThread) {
            if (evenIfDead || !dead) guarded(label) { block() }
            return
        }
        val startMs = SystemClock.uptimeMillis()
        val done = CountDownLatch(1)
        // 只在 GL 執行緒上寫、等 latch 之後才讀，latch 本身提供 happens-before
        var ran = false
        pendingSync += done
        try {
            val posted = handler.post {
                try {
                    if (!released && (evenIfDead || !dead)) {
                        ran = true
                        guarded(label) { block() }
                    }
                } finally {
                    done.countDown()
                }
            }
            if (!posted) {
                // looper 已經退出：只可能是 release 跑完了，或正在退出的路上
                if (released) awaitCleanup(timeoutMs, label)
                return
            }
            val finished = runCatching { done.await(timeoutMs, TimeUnit.MILLISECONDS) }.getOrDefault(false)
            if (!finished) {
                Log.w(TAG, "$label timed out waiting for GL thread")
                return
            }
            // 任務跑的時候 release 已經搶先（block 沒跑），或任務是被清理放掉的：等清理真的跑完
            if (!ran && released) awaitCleanup(timeoutMs - (SystemClock.uptimeMillis() - startMs), label)
        } finally {
            pendingSync -= done
        }
    }

    private inline fun guarded(label: String, block: () -> Unit) {
        try {
            block()
        } catch (e: RuntimeException) {
            // SurfaceTexture 被 abandon、GLUtils 格式錯之類的例外：記下來回報，但不讓 looper 死掉
            Log.w(TAG, "$label failed", e)
            reportError("$label failed: ${e.message ?: e::class.java.simpleName}")
        }
    }

    /**
     * 回報錯誤。刻意 post 出去而不是當場呼叫：呼叫端常在 onError 裡直接 [release]，
     * 當場呼叫的話 release 會在畫到一半的堆疊裡把 GL 物件全刪掉。
     */
    private fun reportError(message: String) {
        Log.w(TAG, message)
        handler.post { if (!released) onError?.invoke(message) }
    }

    /**
     * 單一輸出壞了：跟 [reportError] 一樣 post 出去。到點時才看 [onOutputError] 有沒有接，
     * 沒接就退回 [onError]（引擎還沒接這條之前行為不變）。
     */
    private fun reportOutputError(outputId: String, message: String) {
        Log.w(TAG, message)
        handler.post {
            if (released) return@post
            val perOutput = onOutputError
            if (perOutput != null) perOutput(outputId, message) else onError?.invoke(message)
        }
    }

    private fun fatal(message: String) {
        if (dead) return
        dead = true
        reportError(message)
    }

    private fun logGlError(label: String) {
        val error = GLES20.glGetError()
        if (error != GLES20.GL_NO_ERROR) Log.w(TAG, "$label GL error 0x${Integer.toHexString(error)}")
    }

    companion object {
        private const val TAG = "RemotePadLiveGl"
        private const val INIT_TIMEOUT_MS = 5_000L
        private const val RELEASE_TIMEOUT_MS = 2_000L
        private const val SYNC_TIMEOUT_MS = 1_000L

        /** setDisplay(null) 等 GL 執行緒放掉螢幕 surface 的上限；正常是一格畫面的時間內。 */
        private const val DISPLAY_DETACH_TIMEOUT_MS = 500L
        private const val DEFAULT_GAME_WIDTH = 1920
        private const val DEFAULT_GAME_HEIGHT = 1080
        private const val PROGRAM_FPS = 15
        private const val DISPLAY_RETRY_MAX = 20
        private const val DISPLAY_RETRY_DELAY_MS = 100L
        private const val DISPLAY_DROP_MAX = 5
        private const val GL_ERROR_DRAIN_MAX = 8

        /** 縮到 1/8 再模糊（docs/28 §7.2 直式版面的上下模糊）。 */
        private const val BLUR_DOWNSCALE = 8

        /** 模糊取樣間距（texel），1 是標準 σ≈2 的九格高斯；縮 8 倍後約等於原尺寸 30px 左右的半徑。 */
        private const val BLUR_SPREAD = 1.5f

        /** ROUNDED 的圓角半徑佔短邊比例。 */
        private const val ROUNDED_RADIUS_RATIO = 0.12f

        private val SURFACE_ATTRIBUTES = intArrayOf(EGL14.EGL_NONE)
        private val EMPTY_SCENE = SceneSnapshot(layers = emptyList())

        /**
         * 建立並完成 GL 初始化；做不到（EGL 設定、shader）回 null。
         *
         * 所有 EGL 與 GL 呼叫都在 GL 執行緒上做：context 只會在那條執行緒上 current，
         * 不會有「在呼叫端執行緒 current 過、忘了放掉」的問題（EGL_BAD_ACCESS）。
         */
        fun create(): GlLiveCompositor? {
            val thread = HandlerThread("RemotePadLiveGl", Process.THREAD_PRIORITY_DISPLAY).apply { start() }
            val handler = Handler(thread.looper)
            val compositor = GlLiveCompositor(thread, handler)
            val ok = java.util.concurrent.atomic.AtomicBoolean(false)
            val ready = CountDownLatch(1)
            handler.post {
                try {
                    ok.set(runCatching { compositor.initOnGlThread() }.onFailure { Log.w(TAG, "init failed", it) }.getOrDefault(false))
                } finally {
                    ready.countDown()
                }
            }
            val settled = runCatching { ready.await(INIT_TIMEOUT_MS, TimeUnit.MILLISECONDS) }.getOrDefault(false)
            if (!settled || !ok.get()) {
                Log.w(TAG, "compositor init failed (settled=$settled)")
                // 逾時的話 release 排在 init 後面，init 跑完才收，不會兩邊同時碰 EGL
                compositor.release()
                return null
            }
            return compositor
        }
    }
}

/** 合成器工廠（docs/28 §7.2）。不需要 Context：EGL 與 GL 都不認得 Android 的 Context。 */
class GlLiveCompositorFactory @Inject constructor() : LiveCompositorFactory {
    override fun create(): LiveCompositor? = GlLiveCompositor.create()
}
