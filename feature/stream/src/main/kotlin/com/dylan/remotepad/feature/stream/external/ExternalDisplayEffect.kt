package com.dylan.remotepad.feature.stream.external

import android.util.Log
import android.view.Display
import android.view.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.dylan.remotepad.core.data.prefs.VideoScaling
import com.dylan.remotepad.core.media.StreamSurfaceView
import com.dylan.remotepad.core.media.VideoScaleMode
import com.dylan.remotepad.core.ui.insets.findActivity

/**
 * 把串流畫面搬到外接螢幕，並在拔線時搬回來（13 §4.3）。
 *
 * [takeOver] 是 ViewModel 算出來的結論（偵測到螢幕 **且** 外接顯示已解鎖：不收費或已購買，17 D10 起免費），
 * 這一層只負責執行。不接管時這個 effect 什麼都不做，系統鏡像照常把整個手機畫面送到電視上——使用者看得到
 * 畫面，只是虛擬手柄也一起過去了（13 §4.4）。
 *
 * 畫面回收走的是既有路徑：Presentation 消失 → `surfaceDestroyed` → ViewModel 改綁回手機的
 * Surface，會話不中斷。
 */
@Composable
internal fun ExternalDisplayEffect(
    display: Display?,
    takeOver: Boolean,
    aspectRatio: Float,
    scaling: VideoScaling,
    onSurfaceAvailable: (Surface) -> Unit,
    onSurfaceDestroyed: () -> Unit,
    onTakeOverFailed: () -> Unit,
    /** 電視上那個 View 建好時給 View、收掉時給 null（AI 副駕駛取幀，docs/23/06 §3.1）。 */
    onViewReady: (StreamSurfaceView?) -> Unit = {},
) {
    val context = LocalContext.current
    // Presentation 要一個有 window token 的視覺 Context；Application context 會拋 BadTokenException
    val activity = remember(context) { context.findActivity() }
    val available by rememberUpdatedState(onSurfaceAvailable)
    val destroyed by rememberUpdatedState(onSurfaceDestroyed)
    val failed by rememberUpdatedState(onTakeOverFailed)
    val viewReady by rememberUpdatedState(onViewReady)
    var presentation by remember { mutableStateOf<StreamPresentation?>(null) }

    DisposableEffect(display, takeOver, activity) {
        if (display == null || !takeOver || activity == null) {
            return@DisposableEffect onDispose { }
        }
        val created = StreamPresentation(activity, display)
        created.aspectRatio = aspectRatio
        created.scaleMode = scaling.toPresentationScaleMode()
        created.onSurfaceAvailable = { surface -> available(surface) }
        created.onSurfaceDestroyed = { destroyed() }
        created.onViewReady = { view -> viewReady(view) }
        val shown = runCatching { created.show() }
            .onFailure { error ->
                // display 在 show 的這一刻剛好被拔掉，或系統拒絕在它上面放內容
                Log.w(TAG, "could not show presentation on display ${display.displayId}", error)
            }
            .isSuccess
        if (!shown) {
            created.onViewReady = null
            viewReady(null)
            failed()
            return@DisposableEffect onDispose { }
        }
        presentation = created
        onDispose {
            presentation = null
            created.onSurfaceAvailable = null
            created.onViewReady = null
            viewReady(null)
            runCatching { created.dismiss() }
            // dismiss 通常會觸發 surfaceDestroyed，但 display 已經無效時不一定跑得到。
            // ViewModel 那邊是冪等的，多呼叫一次只是再確認畫面已經交還手機
            created.onSurfaceDestroyed = null
            destroyed()
        }
    }

    // 比例與縮放模式變了不重建 Presentation：重建會讓電視黑一下
    LaunchedEffect(presentation, aspectRatio, scaling) {
        presentation?.let { active ->
            active.aspectRatio = aspectRatio
            active.scaleMode = scaling.toPresentationScaleMode()
        }
    }
}

/**
 * 比例模式在 `Presentation` 裡的對應。
 *
 * **不能沿用 feature-stream 那個 `VideoScaling.toScaleMode()`**：那一版把 FIT 映射成
 * `STRETCH`，因為 Compose 版的外框已經套好比例、View 只要填滿它。Presentation 裡沒有
 * Compose，等比置中要由 `StreamSurfaceView.onMeasure` 自己算，照抄會得到拉伸變形的畫面。
 */
private fun VideoScaling.toPresentationScaleMode(): VideoScaleMode = when (this) {
    VideoScaling.FIT -> VideoScaleMode.FIT
    VideoScaling.STRETCH -> VideoScaleMode.STRETCH
    VideoScaling.CROP -> VideoScaleMode.CROP
}

private const val TAG = "ExternalDisplay"
