package com.dylan.remotepad.feature.stream.external

import android.app.Presentation
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.view.Display
import android.view.Gravity
import android.view.Surface
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import com.dylan.remotepad.core.media.StreamSurfaceView
import com.dylan.remotepad.core.media.VideoScaleMode

/**
 * 外接螢幕上的串流畫面（13 §4.1、§4.2）。
 *
 * `Presentation` 本質上是一個 `Dialog`，只是它的 `Window` 被掛到非預設的 `Display` 上：
 * 建構時用 `createDisplayContext(display)` 造一個綁定到目標螢幕的 Context，所以裡面的佈局
 * 是照**電視的尺寸**量的，不是手機的。外接螢幕接上後系統預設會鏡像主畫面，而一旦這個
 * Presentation show 出來，它的內容就取代鏡像。
 *
 * **裡面刻意只放純 View，不放 Compose**（13 §4.2）：ComposeView 進 Presentation 要自己補
 * `ViewTreeLifecycleOwner`／`SavedStateRegistryOwner`／`ViewModelStoreOwner`，不補就崩，
 * 而我們根本不需要——電視上只要遊戲畫面，重連遮罩、HUD、快捷面板、付費牆全部留在手機上。
 *
 * 另一個容易踩的差異：feature-stream 的 `StreamSurface`（Compose 版）把 FIT 交給 Compose
 * 決定外框、View 那層走 STRETCH。這裡沒有 Compose，**必須用 View 自己的
 * [VideoScaleMode.FIT]**，照抄 Compose 那層的參數會得到拉伸變形的畫面。
 */
internal class StreamPresentation(
    outerContext: Context,
    display: Display,
) : Presentation(outerContext, display) {

    private var surfaceView: StreamSurfaceView? = null

    /** Surface 可用（含尺寸變更後重新可用）。在主執行緒回呼。 */
    var onSurfaceAvailable: ((Surface) -> Unit)? = null

    /** Surface 即將銷毀，必須在回呼返回前停止使用。 */
    var onSurfaceDestroyed: (() -> Unit)? = null

    /**
     * 交出電視上那個 View（AI 副駕駛取幀用，docs/23/06 §3.1）；建好時給 View、[onStop] 時給 null。
     * 要在 `show()` 之前設：View 是在 [onCreate] 裡建的。
     */
    var onViewReady: ((StreamSurfaceView?) -> Unit)? = null

    /** 畫面寬高比，由解碼器實際輸出決定。 */
    var aspectRatio: Float = DEFAULT_ASPECT_RATIO
        set(value) {
            field = value
            surfaceView?.aspectRatio = value
        }

    /** 比例模式，跟著快捷面板的設定走。 */
    var scaleMode: VideoScaleMode = VideoScaleMode.FIT
        set(value) {
            field = value
            surfaceView?.scaleMode = value
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Dialog 預設 cancelable，遙控器或手機的返回鍵會把畫面關掉
        setCancelable(false)
        window?.apply {
            // FIT 的黑邊要真的是黑的，不是 dialog 的預設底色
            setBackgroundDrawable(ColorDrawable(Color.BLACK))
            setLayout(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
            )
        }
        val view = StreamSurfaceView(context).apply {
            aspectRatio = this@StreamPresentation.aspectRatio
            scaleMode = this@StreamPresentation.scaleMode
            onSurfaceAvailable = { surface -> this@StreamPresentation.onSurfaceAvailable?.invoke(surface) }
            onSurfaceDestroyed = { this@StreamPresentation.onSurfaceDestroyed?.invoke() }
        }
        surfaceView = view
        onViewReady?.invoke(view)
        // FIT 時 SurfaceView 會在 onMeasure 把自己量小，要靠父容器置中，
        // 直接 setContentView 會把縮小後的畫面貼在左上角
        val container = FrameLayout(context).apply {
            setBackgroundColor(Color.BLACK)
            addView(
                view,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    Gravity.CENTER,
                ),
            )
        }
        setContentView(container)
    }

    override fun onStop() {
        // display 被移除時系統會自己 dismiss，這裡確保回收路徑一定跑到：
        // 畫面要能回到手機上，不能留一個還綁著已銷毀 Surface 的解碼器
        surfaceView?.onSurfaceAvailable = null
        surfaceView?.onSurfaceDestroyed = null
        if (surfaceView != null) onViewReady?.invoke(null)
        surfaceView = null
        super.onStop()
    }

    private companion object {
        const val DEFAULT_ASPECT_RATIO = 16f / 9f
    }
}
