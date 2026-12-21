package com.dylan.remotepad.core.media.gl

import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * FSR 的 GL 渲染路徑（02 §4）。
 *
 * 只在使用者（Pro）打開 FSR 時才建起來；沒打開時畫面走 SurfaceView 直出，這支完全不參與。
 * 管線是：
 *
 * ```
 * MediaCodec → （本類別的 inputSurface = SurfaceTexture 的 Surface）
 *            → pass 1 把 external texture 畫進 inputSize 的 RGBA8 離屏 target
 *            → pass 2 EASU 放大到 outputSize
 *            → pass 3 RCAS 銳化後畫到螢幕
 * ```
 *
 * **以 `Surface` 為輸入輸出**（06 §7）：建構子吃螢幕的 [Surface]，對外只多給一個
 * [inputSurface] 讓解碼器綁。SurfaceView 留在 feature-stream，core-media 不認得它。
 *
 * pass 1 是必要的，不是偷懶：EASU 要對一般 2D texture 做多次帶明確 LOD 的取樣，
 * `samplerExternalOES` 不保證支援。多這一份拷貝就是 02 §4 說的「GL 路徑多一次拷貝」。
 *
 * 不做 mipmap、不做色彩空間轉換，AMD 原版 FSR 兩者都不做。
 *
 * **swap interval 設 0**：串流在意的是延遲，不是畫面撕裂。跟直出路徑一樣由影格驅動，
 * 不排進 vsync，代價是可能會有 tearing；換到的是一個 vsync（16.7ms）的延遲。
 *
 * **需要 GLES 3.1**：FSR 的 EASU 用 `textureGather`（GLSL ES 3.10），AMD 官方的 GLSL 版也是。
 * 要不到 3.1 就 [create] 回 null，呼叫端退回直出並提示，不會留黑畫面。
 */
class GlVideoRenderer private constructor(
    private val display: EGLDisplay,
    private val config: EGLConfig,
    private val context: EGLContext,
    private val thread: HandlerThread,
    private val handler: Handler,
    private val inputSurfaceRef: Surface,
    private val surfaceTexture: SurfaceTexture,
    private val programs: Programs,
) {

    /** 給解碼器綁的 Surface。MediaCodec 的輸出畫格會餵進這裡。 */
    val inputSurface: Surface get() = inputSurfaceRef

    /**
     * 這一格畫面從 `updateTexImage` 到 `eglSwapBuffers` 回來的時間（ns）。
     *
     * 在 render 執行緒上呼叫，實作要自己跳回主執行緒（見 feature-stream 的用法）。
     */
    @Volatile
    var onRenderTimeNanos: ((Long) -> Unit)? = null

    /**
     * 出了沒辦法自己復原的錯（Surface 被抽掉、target 配置失敗）。
     *
     * 呼叫端應該退回 SurfaceView 直出並提示使用者，不要留著黑畫面。
     * **在 render 執行緒上呼叫**。
     */
    @Volatile
    var onError: ((String) -> Unit)? = null

    private val released = AtomicBoolean(false)

    private var windowSurface: EGLSurface = EGL14.EGL_NO_SURFACE

    /** 解碼器實際輸出尺寸，EASU 的輸入端。 */
    private var inputWidth = 0
    private var inputHeight = 0

    /** 螢幕尺寸，EASU 的輸出端。 */
    private var outputWidth = 0
    private var outputHeight = 0

    /** pass 1 的目的地，大小 = [inputWidth] × [inputHeight]。 */
    private var sourceFbo = 0
    private var sourceTexture = 0

    /** EASU 的目的地，大小 = [outputWidth] × [outputHeight]。 */
    private var scaledFbo = 0
    private var scaledTexture = 0

    private val texMatrix = FloatArray(16)

    /** 同一時間只排一格：`onFrameAvailable` 可能在上一格還沒畫完時又來。 */
    private var frameScheduled = false

    private val renderTick = Runnable {
        frameScheduled = false
        renderFrame()
    }

    /** 畫一格。三個 pass 在同一個 context 上跑，所以三張 texture 的內容在這一格內是連貫的。 */
    private fun renderFrame() {
        if (released.get()) return
        if (outputWidth <= 0 || outputHeight <= 0) return
        if (sourceTexture == 0 || scaledTexture == 0) return
        val startedAt = System.nanoTime()
        try {
            surfaceTexture.updateTexImage()
            surfaceTexture.getTransformMatrix(texMatrix)

            GLES30.glBindVertexArray(programs.vao)

            // pass 1：external texture → inputSize 的 RGBA8
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, sourceFbo)
            GLES30.glViewport(0, 0, inputWidth, inputHeight)
            GLES30.glUseProgram(programs.blit)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, programs.sourceTextureId)
            GLES30.glUniform1i(programs.blitTexture, 0)
            GLES30.glUniformMatrix4fv(programs.blitMatrix, 1, false, texMatrix, 0)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, VERTEX_COUNT)

            // pass 2：EASU 放大。輸入就是 pass 1 的輸出，所以 con 的 inputSize 等於剛剛的 viewport。
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, scaledFbo)
            GLES30.glViewport(0, 0, outputWidth, outputHeight)
            GLES30.glUseProgram(programs.easu)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, sourceTexture)
            GLES30.glUniform1i(programs.easuTexture, 0)
            GLES30.glUniform4fv(programs.easuCon0, 1, programs.easuCon, 0)
            GLES30.glUniform4fv(programs.easuCon1, 1, programs.easuCon, 4)
            GLES30.glUniform4fv(programs.easuCon2, 1, programs.easuCon, 8)
            GLES30.glUniform4fv(programs.easuCon3, 1, programs.easuCon, 12)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, VERTEX_COUNT)

            // pass 3：RCAS 銳化後上螢幕
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            GLES30.glViewport(0, 0, outputWidth, outputHeight)
            GLES30.glUseProgram(programs.rcas)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, scaledTexture)
            GLES30.glUniform1i(programs.rcasTexture, 0)
            GLES30.glUniform4fv(programs.rcasConLocation, 1, programs.rcasCon, 0)
            GLES30.glUniform2f(programs.rcasOutputSize, outputWidth.toFloat(), outputHeight.toFloat())
            GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, VERTEX_COUNT)

            GLES30.glBindVertexArray(0)
            if (!EGL14.eglSwapBuffers(display, windowSurface)) {
                val error = EGL14.eglGetError()
                Log.w(TAG, "eglSwapBuffers failed: 0x${Integer.toHexString(error)}")
                // EGL_BAD_SURFACE / EGL_CONTEXT_LOST 之外多半是暫時的，下一格再試。
                if (error == EGL14.EGL_BAD_SURFACE || error == EGL14.EGL_BAD_DISPLAY) {
                    onError?.invoke("eglSwapBuffers failed: 0x${Integer.toHexString(error)}")
                }
            }
            onRenderTimeNanos?.invoke(System.nanoTime() - startedAt)
        } catch (e: Exception) {
            Log.w(TAG, "render frame failed", e)
            onError?.invoke(e.message ?: e::class.java.simpleName)
        }
    }

    /**
     * 換螢幕 Surface（SurfaceView 尺寸變更時會重新給一個）。
     *
     * 刻意不重建整個 renderer：`inputSurface` 一旦換掉，解碼器就得重新綁，畫面會閃一下。
     */
    fun setOutputSurface(surface: Surface) {
        handler.post {
            if (released.get()) return@post
            val previous = windowSurface
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            if (previous != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, previous)
            windowSurface = EGL14.eglCreateWindowSurface(
                display, config, surface, intArrayOf(EGL14.EGL_NONE), 0,
            ) ?: EGL14.EGL_NO_SURFACE
            if (windowSurface == EGL14.EGL_NO_SURFACE) {
                onError?.invoke("eglCreateWindowSurface failed")
                return@post
            }
            if (!EGL14.eglMakeCurrent(display, windowSurface, windowSurface, context)) {
                onError?.invoke("eglMakeCurrent failed")
                return@post
            }
            // 換 Surface 等於換一個 swap interval 的狀態，所以要重設。
            EGL14.eglSwapInterval(display, 0)
            if (readOutputSize()) recreateScaledTarget()
        }
    }

    /** 解碼器實際輸出尺寸。EASU 的放大倍率就是從這裡算出來的。 */
    fun setInputSize(width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        handler.post {
            if (released.get()) return@post
            if (width == inputWidth && height == inputHeight) return@post
            inputWidth = width
            inputHeight = height
            surfaceTexture.setDefaultBufferSize(width, height)
            recreateSourceTarget()
            updateEasuCon()
        }
    }

    /** 銳化強度，語意照 AMD：0 最銳、2 最鈍。 */
    fun setSharpness(sharpness: Float) {
        handler.post {
            if (released.get()) return@post
            programs.rcasCon = FsrConstants.rcasCon(sharpness)
        }
    }

    /**
     * 停止渲染並釋放所有 GL 與 EGL 資源。
     *
     * **呼叫端必須先讓解碼器 detach**，否則 Surface 會在 producer 還綁著的時候被釋放。
     */
    fun release() {
        if (!released.compareAndSet(false, true)) return
        val done = CountDownLatch(1)
        handler.post {
            runCatching {
                surfaceTexture.setOnFrameAvailableListener(null)
                EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                if (windowSurface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, windowSurface)
                windowSurface = EGL14.EGL_NO_SURFACE
                if (sourceFbo != 0) GLES30.glDeleteFramebuffers(1, intArrayOf(sourceFbo), 0)
                if (scaledFbo != 0) GLES30.glDeleteFramebuffers(1, intArrayOf(scaledFbo), 0)
                if (sourceTexture != 0) GLES30.glDeleteTextures(1, intArrayOf(sourceTexture), 0)
                if (scaledTexture != 0) GLES30.glDeleteTextures(1, intArrayOf(scaledTexture), 0)
                if (programs.sourceTextureId != 0) {
                    GLES30.glDeleteTextures(1, intArrayOf(programs.sourceTextureId), 0)
                }
                programs.destroy()
                surfaceTexture.release()
                inputSurfaceRef.release()
                EGL14.eglDestroyContext(display, context)
                EGL14.eglTerminate(display)
            }.onFailure { Log.w(TAG, "release failed", it) }
            done.countDown()
        }
        // 等 GL 解構真的跑完再退出執行緒，否則它會在一個已經死掉的 looper 上排隊。
        runCatching { done.await(RELEASE_TIMEOUT_MS, TimeUnit.MILLISECONDS) }
        thread.quitSafely()
    }

    // ---- 內部：尺寸與 render target ----

    /** @return 螢幕尺寸是否有效。 */
    private fun readOutputSize(): Boolean {
        val width = IntArray(1)
        val height = IntArray(1)
        EGL14.eglQuerySurface(display, windowSurface, EGL14.EGL_WIDTH, width, 0)
        EGL14.eglQuerySurface(display, windowSurface, EGL14.EGL_HEIGHT, height, 0)
        outputWidth = width[0]
        outputHeight = height[0]
        return outputWidth > 0 && outputHeight > 0
    }

    private fun recreateSourceTarget() {
        deleteTarget(sourceFbo, sourceTexture)
        sourceFbo = 0
        sourceTexture = 0
        val target = createTarget(inputWidth, inputHeight, "input") ?: return
        sourceFbo = target[0]
        sourceTexture = target[1]
    }

    private fun recreateScaledTarget() {
        deleteTarget(scaledFbo, scaledTexture)
        scaledFbo = 0
        scaledTexture = 0
        val target = createTarget(outputWidth, outputHeight, "scaled") ?: return
        scaledFbo = target[0]
        scaledTexture = target[1]
        updateEasuCon()
    }

    private fun deleteTarget(framebuffer: Int, texture: Int) {
        if (framebuffer != 0) GLES30.glDeleteFramebuffers(1, intArrayOf(framebuffer), 0)
        if (texture != 0) GLES30.glDeleteTextures(1, intArrayOf(texture), 0)
    }

    /**
     * EASU 的常數由輸入與輸出尺寸決定，任一邊變了就要重算。
     *
     * viewport 與 input size 傳同一個值：這條路徑不做 letterbox，
     * 黑邊是 SurfaceView 的縮放模式處理的（02 §4）。
     */
    private fun updateEasuCon() {
        if (inputWidth <= 0 || inputHeight <= 0 || outputWidth <= 0 || outputHeight <= 0) return
        programs.easuCon = FsrConstants.easuCon(
            inputWidth = inputWidth,
            inputHeight = inputHeight,
            outputWidth = outputWidth,
            outputHeight = outputHeight,
        )
    }

    /**
     * 建一張 RGBA8 的離屏 render target，回傳 `[framebuffer, texture]`。
     *
     * 尺寸用 `GL_MAX_TEXTURE_SIZE` 先擋：超過就是配置失敗，早一點回 null
     * 比讓 GL 靜靜地畫黑畫面好。
     */
    private fun createTarget(width: Int, height: Int, label: String): IntArray? {
        if (width <= 0 || height <= 0) return null
        val maxSize = IntArray(1)
        GLES30.glGetIntegerv(GLES30.GL_MAX_TEXTURE_SIZE, maxSize, 0)
        if (width > maxSize[0] || height > maxSize[0]) {
            onError?.invoke("$label target ${width}x$height exceeds GL_MAX_TEXTURE_SIZE ${maxSize[0]}")
            return null
        }
        val textures = IntArray(1)
        GLES30.glGenTextures(1, textures, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, textures[0])
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, width, height, 0,
            GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null,
        )
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        val framebuffers = IntArray(1)
        GLES30.glGenFramebuffers(1, framebuffers, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, framebuffers[0])
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0,
            GLES30.GL_TEXTURE_2D, textures[0], 0,
        )
        val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        if (status != GLES30.GL_FRAMEBUFFER_COMPLETE) {
            onError?.invoke("$label framebuffer incomplete: 0x${Integer.toHexString(status)}")
            GLES30.glDeleteFramebuffers(1, framebuffers, 0)
            GLES30.glDeleteTextures(1, textures, 0)
            return null
        }
        return intArrayOf(framebuffers[0], textures[0])
    }

    /**
     * GL context 已經 current 之後才能跑。@return 是否成功。
     *
     * 尺寸還沒從解碼器拿到之前，先讓輸入等於輸出：EASU 退化成 1:1、只剩 RCAS 生效。
     * 畫面是對的，只是放大還沒開始，等 [setInputSize] 進來就會重算 con。
     */
    private fun setupFirstFrame(): Boolean {
        if (!readOutputSize()) {
            onError?.invoke("output surface has no size")
            return false
        }
        if (inputWidth <= 0 || inputHeight <= 0) {
            inputWidth = outputWidth
            inputHeight = outputHeight
        }
        surfaceTexture.setDefaultBufferSize(inputWidth, inputHeight)
        recreateSourceTarget()
        recreateScaledTarget()
        return sourceTexture != 0 && scaledTexture != 0
    }

    companion object {
        private const val TAG = "RemotePadGlRenderer"
        private const val VERTEX_COUNT = 4
        private const val RELEASE_TIMEOUT_MS = 2_000L
        private const val READY_TIMEOUT_MS = 5_000L
        private const val DEFAULT_INPUT_WIDTH = 1280
        private const val DEFAULT_INPUT_HEIGHT = 720

        /** 從 `GL_VERSION` 撈 major/minor，例如 `OpenGL ES 3.2 v1.r1p0`。 */
        private val VERSION_PATTERN = Regex("""OpenGL ES (\d+)\.(\d+)""")

        /**
         * 建立 renderer 並完成 GL 初始化。
         *
         * 回傳 null 代表這台裝置走不了 GL 路徑（沒有 GLES 3.0、EGL 設定失敗、FBO 不完整、
         * shader 編不過）。呼叫端要退回 SurfaceView 直出並提示使用者。
         *
         * @param inputWidth 已知的解碼尺寸；未知時傳 0，初始化會先用螢幕尺寸頂著。
         */
        fun create(
            outputSurface: Surface,
            sharpness: Float,
            inputWidth: Int = 0,
            inputHeight: Int = 0,
        ): GlVideoRenderer? {
            val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            if (display == EGL14.EGL_NO_DISPLAY) {
                Log.w(TAG, "eglGetDisplay failed")
                return null
            }
            val version = IntArray(2)
            if (!EGL14.eglInitialize(display, version, 0, version, 1)) {
                Log.w(TAG, "eglInitialize failed")
                return null
            }
            val config = chooseConfig(display)
            if (config == null) {
                EGL14.eglTerminate(display)
                return null
            }
            // 要 ES 3.1 而不是 3.0：FSR 的 EASU 用 textureGather，那是 GLSL ES 3.10 才有的
            // （AMD 官方的 GLSL 版就是這樣寫的）。要不到就當這台裝置走不了 GL 路徑。
            val context = EGL14.eglCreateContext(
                display, config, EGL14.EGL_NO_CONTEXT,
                intArrayOf(
                    EGLExt.EGL_CONTEXT_MAJOR_VERSION_KHR, 3,
                    EGLExt.EGL_CONTEXT_MINOR_VERSION_KHR, 1,
                    EGL14.EGL_NONE,
                ),
                0,
            )
            if (context == EGL14.EGL_NO_CONTEXT) {
                Log.w(TAG, "eglCreateContext failed (no GLES 3.1?)")
                EGL14.eglTerminate(display)
                return null
            }
            val window = EGL14.eglCreateWindowSurface(
                display, config, outputSurface, intArrayOf(EGL14.EGL_NONE), 0,
            )
            if (window == null || window == EGL14.EGL_NO_SURFACE) {
                Log.w(TAG, "eglCreateWindowSurface failed")
                EGL14.eglDestroyContext(display, context)
                EGL14.eglTerminate(display)
                return null
            }
            if (!EGL14.eglMakeCurrent(display, window, window, context)) {
                Log.w(TAG, "eglMakeCurrent failed")
                EGL14.eglDestroySurface(display, window)
                EGL14.eglDestroyContext(display, context)
                EGL14.eglTerminate(display)
                return null
            }
            if (!supportsGles31()) {
                // 有些驅動無視 minor version 直接給 3.0，所以還是要自己查一次。
                Log.w(TAG, "context is below GLES 3.1; FSR needs textureGather")
                EGL14.eglMakeCurrent(
                    display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT,
                )
                EGL14.eglDestroySurface(display, window)
                EGL14.eglDestroyContext(display, context)
                EGL14.eglTerminate(display)
                return null
            }
            EGL14.eglSwapInterval(display, 0)

            val thread = HandlerThread("RemotePadGlRender").apply { start() }
            val handler = Handler(thread.looper)
            val ready = CountDownLatch(1)
            // 在 render 執行緒上建 GL 物件（SurfaceTexture 與 program 都綁那個 context）。
            val holder = arrayOfNulls<GlVideoRenderer>(1)
            handler.post {
                holder[0] = buildOnRenderThread(
                    display = display,
                    config = config,
                    context = context,
                    window = window,
                    thread = thread,
                    handler = handler,
                    outputSurface = outputSurface,
                    sharpness = sharpness,
                    inputWidth = inputWidth,
                    inputHeight = inputHeight,
                )
                ready.countDown()
            }
            val settled = runCatching { ready.await(READY_TIMEOUT_MS, TimeUnit.MILLISECONDS) }.getOrDefault(false)
            val renderer = holder[0]
            if (!settled || renderer == null) {
                Log.w(TAG, "GL renderer init failed (settled=$settled)")
                // 初始化失敗或逾時：renderer 若已經建起來（逾時的情況）就交給它自己收。
                renderer?.release()
                if (renderer == null) {
                    handler.post {
                        EGL14.eglMakeCurrent(
                            display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT,
                        )
                        EGL14.eglDestroySurface(display, window)
                        EGL14.eglDestroyContext(display, context)
                        EGL14.eglTerminate(display)
                        thread.quitSafely()
                    }
                }
                return null
            }
            return renderer
        }

        /** 在 render 執行緒上把所有 GL 物件建起來。失敗回 null。 */
        private fun buildOnRenderThread(
            display: EGLDisplay,
            config: EGLConfig,
            context: EGLContext,
            window: EGLSurface,
            thread: HandlerThread,
            handler: Handler,
            outputSurface: Surface,
            sharpness: Float,
            inputWidth: Int,
            inputHeight: Int,
        ): GlVideoRenderer? {
            val programs = runCatching { Programs.build() }
                .onFailure { Log.w(TAG, "shader build failed", it) }
                .getOrNull() ?: return null

            val textures = IntArray(1)
            GLES30.glGenTextures(1, textures, 0)
            GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textures[0])
            GLES30.glTexParameteri(
                GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR,
            )
            GLES30.glTexParameteri(
                GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR,
            )
            GLES30.glTexParameteri(
                GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE,
            )
            GLES30.glTexParameteri(
                GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE,
            )

            val resolvedWidth = if (inputWidth > 0) inputWidth else DEFAULT_INPUT_WIDTH
            val resolvedHeight = if (inputHeight > 0) inputHeight else DEFAULT_INPUT_HEIGHT
            val surfaceTexture = SurfaceTexture(textures[0]).apply {
                setDefaultBufferSize(resolvedWidth, resolvedHeight)
            }
            val renderer = GlVideoRenderer(
                display = display,
                config = config,
                context = context,
                thread = thread,
                handler = handler,
                inputSurfaceRef = Surface(surfaceTexture),
                surfaceTexture = surfaceTexture,
                programs = programs,
            )
            renderer.windowSurface = window
            renderer.inputWidth = resolvedWidth
            renderer.inputHeight = resolvedHeight
            programs.sourceTextureId = textures[0]
            programs.rcasCon = FsrConstants.rcasCon(sharpness)
            if (!renderer.setupFirstFrame()) {
                runCatching {
                    programs.destroy()
                    surfaceTexture.release()
                    renderer.inputSurfaceRef.release()
                }
                return null
            }
            surfaceTexture.setOnFrameAvailableListener({
                if (!renderer.frameScheduled) {
                    renderer.frameScheduled = true
                    handler.post(renderer.renderTick)
                }
            }, handler)
            return renderer
        }

        /**
         * 目前 current 的 context 是不是至少 GLES 3.1。
         *
         * 只在 `eglMakeCurrent` 之後呼叫。`GL_MAJOR_VERSION`／`GL_MINOR_VERSION` 是 ES 3.0
         * 才有的 query，理論上一定問得到；問不到（回 0）就退回去解析 `GL_VERSION` 字串。
         */
        private fun supportsGles31(): Boolean {
            val major = IntArray(1)
            val minor = IntArray(1)
            GLES30.glGetIntegerv(GLES30.GL_MAJOR_VERSION, major, 0)
            GLES30.glGetIntegerv(GLES30.GL_MINOR_VERSION, minor, 0)
            if (major[0] > 0) return major[0] > 3 || (major[0] == 3 && minor[0] >= 1)
            val version = GLES30.glGetString(GLES30.GL_VERSION).orEmpty()
            val match = VERSION_PATTERN.find(version) ?: return false
            val parsedMajor = match.groupValues[1].toIntOrNull() ?: return false
            val parsedMinor = match.groupValues[2].toIntOrNull() ?: return false
            return parsedMajor > 3 || (parsedMajor == 3 && parsedMinor >= 1)
        }

        private fun chooseConfig(display: EGLDisplay): EGLConfig? {
            val attributes = intArrayOf(
                EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_NONE,
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val count = IntArray(1)
            val ok = EGL14.eglChooseConfig(display, attributes, 0, configs, 0, 1, count, 0)
            if (!ok || count[0] <= 0) {
                Log.w(TAG, "eglChooseConfig found no ES3 window config")
                return null
            }
            return configs[0]
        }

        /**
         * 三個 program、共用的 VAO／VBO，以及所有 uniform 位置。
         *
         * GL 的 handle 是裸 int，散在 renderFrame 裡很容易拿錯，所以集中在這裡。
         */
        private class Programs private constructor(
            val blit: Int,
            val easu: Int,
            val rcas: Int,
            val vao: Int,
            val vbo: Int,
        ) {
            /** SurfaceTexture 綁的 external texture id，由 `buildOnRenderThread` 事後填入。 */
            var sourceTextureId = 0

            val blitTexture = GLES30.glGetUniformLocation(blit, "uTexture")
            val blitMatrix = GLES30.glGetUniformLocation(blit, "uTexMatrix")
            val easuTexture = GLES30.glGetUniformLocation(easu, "uTexture")
            val easuCon0 = GLES30.glGetUniformLocation(easu, "uCon0")
            val easuCon1 = GLES30.glGetUniformLocation(easu, "uCon1")
            val easuCon2 = GLES30.glGetUniformLocation(easu, "uCon2")
            val easuCon3 = GLES30.glGetUniformLocation(easu, "uCon3")
            val rcasTexture = GLES30.glGetUniformLocation(rcas, "uTexture")
            val rcasConLocation = GLES30.glGetUniformLocation(rcas, "uCon")
            val rcasOutputSize = GLES30.glGetUniformLocation(rcas, "uOutputSize")

            var easuCon = FloatArray(CON_ARRAY_SIZE)
            var rcasCon = FloatArray(4)

            fun destroy() {
                GLES30.glDeleteProgram(blit)
                GLES30.glDeleteProgram(easu)
                GLES30.glDeleteProgram(rcas)
                GLES30.glDeleteVertexArrays(1, intArrayOf(vao), 0)
                GLES30.glDeleteBuffers(1, intArrayOf(vbo), 0)
            }

            companion object {
                private const val CON_ARRAY_SIZE = 16
                private const val STRIDE_BYTES = 4 * Float.SIZE_BYTES

                /** 三角形帶的四個頂點：位置 xy 與 texture 座標 uv 交錯。 */
                private val QUAD_COORDS = floatArrayOf(
                    -1f, -1f, 0f, 0f,
                    1f, -1f, 1f, 0f,
                    -1f, 1f, 0f, 1f,
                    1f, 1f, 1f, 1f,
                )

                fun build(): Programs {
                    val blit = link(BLIT_VERTEX, BLIT_FRAGMENT, "blit", bindLocations = true)
                    val easu = link(QUAD_VERTEX, FsrShaders.EASU_FRAGMENT, "easu", bindLocations = false)
                    val rcas = link(QUAD_VERTEX, FsrShaders.RCAS_FRAGMENT, "rcas", bindLocations = false)

                    val vao = IntArray(1)
                    GLES30.glGenVertexArrays(1, vao, 0)
                    GLES30.glBindVertexArray(vao[0])
                    val vbo = IntArray(1)
                    GLES30.glGenBuffers(1, vbo, 0)
                    GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo[0])
                    GLES30.glBufferData(
                        GLES30.GL_ARRAY_BUFFER,
                        QUAD_COORDS.size * Float.SIZE_BYTES,
                        quadBuffer(),
                        GLES30.GL_STATIC_DRAW,
                    )
                    GLES30.glEnableVertexAttribArray(0)
                    GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, STRIDE_BYTES, 0)
                    GLES30.glEnableVertexAttribArray(1)
                    GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, STRIDE_BYTES, 2 * Float.SIZE_BYTES)
                    GLES30.glBindVertexArray(0)
                    return Programs(blit, easu, rcas, vao[0], vbo[0])
                }

                private fun quadBuffer() = ByteBuffer
                    .allocateDirect(QUAD_COORDS.size * Float.SIZE_BYTES)
                    .order(ByteOrder.nativeOrder())
                    .asFloatBuffer()
                    .apply {
                        put(QUAD_COORDS)
                        position(0)
                    }

                private fun link(vertex: String, fragment: String, label: String, bindLocations: Boolean): Int {
                    val vs = compile(GLES30.GL_VERTEX_SHADER, vertex, "$label vertex")
                    val fs = compile(GLES30.GL_FRAGMENT_SHADER, fragment, "$label fragment")
                    val program = GLES30.glCreateProgram()
                    GLES30.glAttachShader(program, vs)
                    GLES30.glAttachShader(program, fs)
                    if (bindLocations) {
                        // ESSL1 沒有 layout(location =)，只能在連結前綁。
                        GLES30.glBindAttribLocation(program, 0, "aPosition")
                        GLES30.glBindAttribLocation(program, 1, "aTexCoord")
                    }
                    GLES30.glLinkProgram(program)
                    val status = IntArray(1)
                    GLES30.glGetProgramiv(program, GLES30.GL_LINK_STATUS, status, 0)
                    if (status[0] == 0) {
                        val log = GLES30.glGetProgramInfoLog(program)
                        GLES30.glDeleteProgram(program)
                        GLES30.glDeleteShader(vs)
                        GLES30.glDeleteShader(fs)
                        throw IllegalStateException("$label link failed: $log")
                    }
                    GLES30.glDeleteShader(vs)
                    GLES30.glDeleteShader(fs)
                    return program
                }

                private fun compile(type: Int, source: String, label: String): Int {
                    val shader = GLES30.glCreateShader(type)
                    GLES30.glShaderSource(shader, source)
                    GLES30.glCompileShader(shader)
                    val status = IntArray(1)
                    GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, status, 0)
                    if (status[0] == 0) {
                        val log = GLES30.glGetShaderInfoLog(shader)
                        GLES30.glDeleteShader(shader)
                        throw IllegalStateException("$label compile failed: $log")
                    }
                    return shader
                }

                /**
                 * pass 1：external texture 帶著 SurfaceTexture 的 transform matrix 畫進離屏 target。
                 *
                 * uv 變換放在 shader 裡而不是搬動頂點，這是最常見也最少出錯的寫法：
                 * 之後每個 pass 都用同一組 quad 座標，方向才會一路一致到螢幕。
                 */
                private val BLIT_VERTEX = """
                    #version 100
                    uniform mat4 uTexMatrix;
                    attribute vec2 aPosition;
                    attribute vec2 aTexCoord;
                    varying vec2 vUv;
                    void main() {
                        vUv = (uTexMatrix * vec4(aTexCoord, 0.0, 1.0)).xy;
                        gl_Position = vec4(aPosition, 0.0, 1.0);
                    }
                """.trimIndent()

                /**
                 * blit 用 ESSL 1.00 是刻意的：`samplerExternalOES` 在 ESSL 3.00 要額外的
                 * `GL_OES_EGL_image_external_essl3`，而 ESSL 1.00 的 `GL_OES_EGL_image_external`
                 * 從 API 11 起就一定有。同一個 ES 3.0 context 可以同時編譯兩種版本的著色器。
                 */
                private val BLIT_FRAGMENT = """
                    #version 100
                    #extension GL_OES_EGL_image_external : require
                    precision mediump float;
                    uniform samplerExternalOES uTexture;
                    varying vec2 vUv;
                    void main() {
                        gl_FragColor = texture2D(uTexture, vUv);
                    }
                """.trimIndent()

                private val QUAD_VERTEX = """
                    #version 310 es
                    layout(location = 0) in vec2 aPosition;
                    layout(location = 1) in vec2 aTexCoord;
                    out vec2 vUv;
                    void main() {
                        vUv = aTexCoord;
                        gl_Position = vec4(aPosition, 0.0, 1.0);
                    }
                """.trimIndent()
            }
        }
    }
}
