package com.dylan.remotepad.core.live.engine.camera

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.Range
import android.util.Size
import android.view.Display
import android.view.Surface
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceRequest
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.Observer
import com.dylan.remotepad.core.live.engine.LiveCamera
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.Executor
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 直播的鏡頭小窗（docs/28 §7.5）：CameraX 的 Preview 直接畫進合成器的 SurfaceTexture。
 *
 * **不綁 Activity**：直播引擎是 app 層級的單例，活得比串流頁久（docs/28 §7.6），所以這裡自己持有一個
 * [LifecycleOwner]，開鏡頭時推到 RESUMED、關的時候推到 DESTROYED，下次開再換一個新的
 * （LifecycleRegistry 到了 DESTROYED 就回不去）。
 *
 * **執行緒**：[start]／[stop] 可以在任何執行緒呼叫（引擎執行緒），內部全部切到主執行緒做——
 * `ProcessCameraProvider` 的 bind／unbind、`Preview.setSurfaceProvider`、LifecycleRegistry 都要求主執行緒。
 * 每次 [start] 都換一個 [Session]，舊 session 的回呼一律對不上就丟掉，快速開關或切前後鏡頭不會亂。
 *
 * **[running] 的意思**：鏡頭真的開著在出畫面（CameraState.OPEN）。[stop] 之後要等相機把 Surface 放掉
 * （SurfaceRequest 的結果回來，最多等 [SURFACE_RELEASE_TIMEOUT_MS]）才變回 false——呼叫端要
 * `closeCameraInput` 的話，等它變 false 再關最安全；直接關也不會崩，只是相機那邊可能印幾行 abandoned。
 * 鏡頭被別的 app 暫時搶走（可恢復的錯誤）時 [running] 是 false，CameraX 會自己等它回來。
 *
 * **前後鏡頭切換**：呼叫端 stop 再 start 就好。新鏡頭要等舊鏡頭把同一個 Surface 放掉才綁，
 * 否則同一個 BufferQueue 還連著舊的 producer，新的 capture session 會設定失敗。
 */
@Singleton
class CameraXLiveCamera @Inject constructor(
    @ApplicationContext private val context: Context,
) : LiveCamera {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val mainExecutor: Executor = ContextCompat.getMainExecutor(context)

    /** 轉角度更新是在主執行緒上觸發的（Preview.setTargetRotation），直接在當下處理就好。 */
    private val directExecutor = Executor { it.run() }

    /** 只用來等 ProcessCameraProvider 初始化；跑在主執行緒，回來時直接 bind。 */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _running = MutableStateFlow(false)
    override val running: StateFlow<Boolean> = _running.asStateFlow()

    // ---- 以下只在主執行緒讀寫 ----
    private var active: Session? = null
    private var pending: StartArgs? = null

    /** 上一個 session 交出去的 Surface 還沒被相機放掉。 */
    private var releasing: Session? = null
    private val releaseTimeout = Runnable { releasing?.let { finishRelease(it) } }

    override fun available(): Boolean {
        val pm = context.packageManager
        if (!pm.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)) return false
        return ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    }

    override fun start(
        front: Boolean,
        lowFps: Boolean,
        surfaceProvider: (width: Int, height: Int, rotationDegrees: Int) -> Surface?,
        onStopped: () -> Unit,
    ) {
        onMain {
            pending = StartArgs(front, lowFps, surfaceProvider, onStopped)
            active?.let { teardown(it) }
            if (releasing == null) launchPending()
        }
    }

    override fun stop() {
        onMain {
            pending = null
            active?.let { teardown(it) }
        }
    }

    // ---- 生命週期 ----

    private class StartArgs(
        val front: Boolean,
        val lowFps: Boolean,
        val surfaceProvider: (Int, Int, Int) -> Surface?,
        val onStopped: () -> Unit,
    )

    private inner class Session(val args: StartArgs) {
        val owner = CameraLifecycleOwner()
        var provider: ProcessCameraProvider? = null
        var preview: Preview? = null
        var camera: Camera? = null
        var request: SurfaceRequest? = null
        var surfaceProvided = false
        var surfaceReleased = false
        var lastRotation = -1
        var dead = false
        var stoppedNotified = false
        var providerJob: Job? = null
        var stateObserver: Observer<CameraState>? = null
        var displayListener: DisplayManager.DisplayListener? = null
    }

    private fun launchPending() {
        val args = pending ?: return
        pending = null
        if (!available()) {
            // 沒權限或沒鏡頭：照契約回報停止，不丟例外
            Log.w(TAG, "camera unavailable (feature or permission)")
            _running.value = false
            args.onStopped()
            return
        }
        val session = Session(args)
        active = session
        // 用 awaitInstance 而不是 getInstance：後者回傳的 ListenableFuture 不在這個模組的編譯 classpath 上。
        // 第一次初始化要列舉相機，幾十到幾百毫秒；之後是同一個單例，幾乎立刻回來。
        session.providerJob = scope.launch {
            val provider = try {
                ProcessCameraProvider.awaitInstance(context)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fail(session, "provider: ${e.javaClass.simpleName}")
                return@launch
            }
            if (session.dead || active !== session) return@launch
            bind(session, provider)
        }
    }

    private fun bind(session: Session, provider: ProcessCameraProvider) {
        session.provider = provider
        val selector = chooseSelector(provider, session) ?: run {
            fail(session, "no matching lens")
            return
        }
        val displayRotation = currentDisplayRotation()
        val preview = Preview.Builder()
            .setResolutionSelector(
                ResolutionSelector.Builder()
                    // 小窗最大也就畫布的四分之一寬，720p 綽綽有餘；更高只是多耗電、多發熱（docs/28 §7.5）
                    .setResolutionStrategy(
                        ResolutionStrategy(Size(1280, 720), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER),
                    )
                    .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
                    .build(),
            )
            // 發熱降級時壓到 15 fps（docs/28 §8.2 第 4 階）；平常上限 30，暗處讓 AE 降到 15 換亮度。
            // 裝置沒有剛好的範圍時 CameraX 取最接近的，不會綁定失敗。
            .setTargetFrameRate(if (session.args.lowFps) Range(15, 15) else Range(15, 30))
            .setTargetRotation(displayRotation)
            .build()
        session.preview = preview
        preview.setSurfaceProvider(mainExecutor) { request -> onSurfaceRequested(session, request) }

        session.owner.start()
        val camera = try {
            provider.bindToLifecycle(session.owner, selector, preview)
        } catch (e: Exception) {
            // IllegalArgumentException（沒有可用的解析度組合）、IllegalStateException、SecurityException 都走這裡
            fail(session, "bind: ${e.javaClass.simpleName}")
            return
        }
        session.camera = camera
        val observer = Observer<CameraState> { state -> onCameraState(session, state) }
        session.stateObserver = observer
        camera.cameraInfo.cameraState.observe(session.owner, observer)
        watchDisplayRotation(session)
    }

    /**
     * 要求的鏡頭沒有就退到另一顆（例如只有前鏡頭的平板、只有 USB 外接鏡頭的電視盒），
     * 總比整個鏡頭功能打不開好。退過去時鏡像判斷（場景那邊依設定的前後鏡頭算）會反過來，少見，先接受。
     */
    private fun chooseSelector(provider: ProcessCameraProvider, session: Session): CameraSelector? {
        val wanted = if (session.args.front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
        val other = if (session.args.front) CameraSelector.DEFAULT_BACK_CAMERA else CameraSelector.DEFAULT_FRONT_CAMERA
        fun has(selector: CameraSelector): Boolean = try {
            provider.hasCamera(selector)
        } catch (_: Exception) {
            false
        }
        return when {
            has(wanted) -> wanted
            has(other) -> other
            else -> provider.availableCameraInfos.firstOrNull()?.cameraSelector
        }
    }

    private fun onCameraState(session: Session, state: CameraState) {
        if (session.dead || active !== session) return
        val error = state.error
        if (error != null && error.type == CameraState.ErrorType.CRITICAL) {
            // 被系統停用、相機服務掛了、串流設定失敗、勿擾模式擋相機：CameraX 不會自己恢復
            fail(session, "camera error ${error.code}")
            return
        }
        // 可恢復的錯誤（被別的 app 搶走、同時開太多）時 CameraX 會停在 PENDING_OPEN 等它回來
        _running.value = state.type == CameraState.Type.OPEN
    }

    // ---- Surface ----

    private fun onSurfaceRequested(session: Session, request: SurfaceRequest) {
        if (session.dead || active !== session) {
            request.willNotProvideSurface()
            return
        }
        session.request = request
        session.surfaceProvided = false
        session.lastRotation = -1
        // TransformationInfo 在送出 SurfaceRequest 之前就備好了，設 listener 時會立刻回呼一次；
        // 之後螢幕轉向（setTargetRotation）會再回呼。都在主執行緒上，所以用 direct executor 當下處理。
        request.setTransformationInfoListener(directExecutor) { info ->
            onTransformation(session, request, info)
        }
    }

    private fun onTransformation(session: Session, request: SurfaceRequest, info: SurfaceRequest.TransformationInfo) {
        if (session.dead || active !== session || session.request !== request) return
        val displayDegrees = CameraRotation.surfaceRotationToDegrees(session.preview?.targetRotation ?: Surface.ROTATION_0)
        val rotation = CameraRotation.compositorRotation(
            transformRotationDegrees = info.rotationDegrees,
            hasCameraTransform = info.hasCameraTransform(),
            displayRotationDegrees = displayDegrees,
        )
        if (session.surfaceProvided && rotation == session.lastRotation) return
        val resolution = request.resolution
        val surface = try {
            // 第一次是要 Surface；之後是旋轉變了，合成器回同一個 Surface，只更新角度（契約：重複呼叫回傳同一個）
            session.args.surfaceProvider(resolution.width, resolution.height, rotation)
        } catch (e: Exception) {
            if (!session.surfaceProvided) request.willNotProvideSurface()
            fail(session, "surfaceProvider: ${e.javaClass.simpleName}")
            return
        }
        if (surface == null) {
            // 合成器已經釋放或開不起來（契約 LiveCompositor.openCameraInput）：跟丟例外同一條路。
            // 已經交出去過的 Surface 不動，CameraX 還在用它；只是這次轉向更新不到角度，接著整個收掉
            if (!session.surfaceProvided) request.willNotProvideSurface()
            fail(session, "surfaceProvider: no surface")
            return
        }
        session.lastRotation = rotation
        if (!session.surfaceProvided) {
            session.surfaceProvided = true
            session.surfaceReleased = false
            request.provideSurface(surface, mainExecutor) { _ ->
                // 不管結果是用完、被取消還是早就給過，這個 request 都不再碰這個 Surface 了
                onSurfaceReleased(session, request)
            }
        }
    }

    private fun onSurfaceReleased(session: Session, request: SurfaceRequest) {
        // CameraX 換 request（重新設定 session）時，舊 request 的結果也會走到這裡；
        // 只有 session 已經關掉、而且是最後交出去的那個 request 才算真的放掉了
        if (session.request !== request && !session.dead) return
        session.surfaceReleased = true
        if (session.dead && releasing === session) finishRelease(session)
    }

    // ---- 轉向 ----

    /**
     * 跟著螢幕轉：用 DisplayListener 而不是 configuration change，因為 90 → 270（橫的翻過來）
     * 不會觸發 configuration change，但鏡頭畫面要轉 180 度。
     */
    private fun watchDisplayRotation(session: Session) {
        val dm = context.getSystemService(DisplayManager::class.java) ?: return
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayChanged(displayId: Int) {
                if (displayId != Display.DEFAULT_DISPLAY || session.dead) return
                val preview = session.preview ?: return
                val rotation = currentDisplayRotation()
                // setTargetRotation 會讓 CameraX 重送 TransformationInfo → onTransformation 算新角度
                if (preview.targetRotation != rotation) preview.targetRotation = rotation
            }

            override fun onDisplayAdded(displayId: Int) = Unit
            override fun onDisplayRemoved(displayId: Int) = Unit
        }
        dm.registerDisplayListener(listener, mainHandler)
        session.displayListener = listener
    }

    private fun currentDisplayRotation(): Int {
        val dm = context.getSystemService(DisplayManager::class.java)
        return dm?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: Surface.ROTATION_0
    }

    // ---- 收尾 ----

    private fun fail(session: Session, reason: String) {
        if (session.dead) return
        Log.w(TAG, "camera stopped: $reason")
        teardown(session)
        if (!session.stoppedNotified) {
            session.stoppedNotified = true
            session.args.onStopped()
        }
    }

    private fun teardown(session: Session) {
        if (session.dead) return
        session.dead = true
        if (active === session) active = null
        session.providerJob?.cancel()
        session.providerJob = null
        session.displayListener?.let { l ->
            context.getSystemService(DisplayManager::class.java)?.unregisterDisplayListener(l)
        }
        session.displayListener = null
        session.stateObserver?.let { o -> session.camera?.cameraInfo?.cameraState?.removeObserver(o) }
        session.stateObserver = null
        try {
            session.preview?.let { p -> session.provider?.unbind(p) }
        } catch (e: Exception) {
            Log.w(TAG, "unbind: ${e.javaClass.simpleName}")
        }
        // 推到 DESTROYED 時 CameraX 也會把綁在這個 owner 上的 use case 全部解掉，unbind 是雙保險
        session.owner.destroy()

        val request = session.request
        if (session.surfaceProvided && !session.surfaceReleased) {
            // 等相機把 Surface 放掉：provideSurface 的結果回來或逾時
            releasing = session
            mainHandler.removeCallbacks(releaseTimeout)
            mainHandler.postDelayed(releaseTimeout, SURFACE_RELEASE_TIMEOUT_MS)
        } else {
            // 還沒交出 Surface：把 request 收掉，相機才不會等著
            request?.willNotProvideSurface()
            _running.value = false
        }
    }

    private fun finishRelease(session: Session) {
        if (releasing !== session) return
        releasing = null
        mainHandler.removeCallbacks(releaseTimeout)
        if (active == null) _running.value = false
        launchPending()
    }

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else mainHandler.post(block)
    }

    /** 不依賴 Activity 的 LifecycleOwner；一個 session 一個，用完即丟。 */
    private class CameraLifecycleOwner : LifecycleOwner {
        private val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = registry

        fun start() {
            registry.currentState = Lifecycle.State.RESUMED
        }

        fun destroy() {
            // 還在 INITIALIZED（provider 還沒回來就被關）時 LifecycleRegistry 不准直接跳 DESTROYED，
            // 會丟 IllegalStateException；那時也還沒綁任何 use case，什麼都不用做
            if (registry.currentState == Lifecycle.State.INITIALIZED) return
            registry.currentState = Lifecycle.State.DESTROYED
        }
    }

    private companion object {
        const val TAG = "LiveCamera"
        const val SURFACE_RELEASE_TIMEOUT_MS = 1_500L
    }
}
