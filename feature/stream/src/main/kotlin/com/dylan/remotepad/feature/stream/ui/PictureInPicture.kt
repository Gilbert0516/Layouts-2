package com.dylan.remotepad.feature.stream.ui

import android.app.PictureInPictureParams
import android.content.pm.PackageManager
import android.graphics.Rect
import android.os.Build
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.PictureInPictureModeChangedInfo
import androidx.core.util.Consumer
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.dylan.remotepad.core.ui.insets.findActivity
import kotlin.math.roundToInt

/**
 * 串流頁拿到的 PiP 把手。
 *
 * 只有一件事要從外面告訴它：**我們自己**要開別的畫面（麥克風權限、分享面板、USB 授權）。
 * 那些畫面會讓 Activity 退到背景，系統分不出是使用者按了 Home 還是 app 自己開的，
 * 不先關掉的話一按分享畫面就縮成小窗。
 */
internal class PictureInPictureHandle {
    internal var suppressor: (() -> Unit)? = null

    /** 這一次離開不縮成小窗；回到前景（ON_RESUME）後自動恢復。 */
    fun suppressUntilResume() {
        suppressor?.invoke()
    }
}

/**
 * 串流進行中的子母畫面（01 §4.3；曾是 Pro 權益，17 D10 起免費）。
 *
 * API 31 以上交給系統的 `autoEnterEnabled`（手勢回首頁時的轉場最順）；26 到 30 沒有這個參數，
 * 改在離開提示（onUserLeaveHint）時手動進入。離開串流頁一定把自動進入關掉，
 * 否則在首頁按 Home 也會縮成一個空白小窗。
 *
 * @param enabled 串流路由進行中、Pro、且偏好開啟時才為 true。
 * @param aspectRatio 影片實際比例；超出系統允許範圍時夾到邊界。
 * @param sourceRectHint 畫面在視窗裡的位置，讓進 PiP 的轉場從畫面本身縮下去。
 * @param onDismissed 使用者把小窗關掉（不是放大回來）。
 */
@Composable
internal fun PictureInPictureEffect(
    enabled: Boolean,
    aspectRatio: Float,
    sourceRectHint: Rect?,
    onDismissed: () -> Unit,
): PictureInPictureHandle {
    val activity = LocalContext.current.findActivity() as? ComponentActivity
    val handle = remember { PictureInPictureHandle() }
    val controller = remember(activity) { activity?.let(::PipController) }
    val supported = remember(activity) {
        activity?.packageManager?.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE) == true
    }
    val latestOnDismissed by rememberUpdatedState(onDismissed)

    val wanted = enabled && supported
    LaunchedEffect(controller, wanted, aspectRatio, sourceRectHint) {
        val target = controller ?: return@LaunchedEffect
        target.enabled = wanted
        target.aspectRatio = aspectRatio
        target.sourceRectHint = sourceRectHint
        target.push()
    }

    DisposableEffect(controller) {
        val target = controller ?: return@DisposableEffect onDispose {}
        val host = target.activity
        handle.suppressor = {
            target.suppressed = true
            target.push()
        }

        /*
         * 「關掉小窗」與「放大回來」都會先收到離開 PiP 的回呼，差別在之後的生命週期：
         * 放大會接著 ON_RESUME，關掉則是 Activity 停掉（ON_STOP）。兩者的先後在各版本不一致，
         * 所以回呼當下已經停掉就直接判定，否則先記下來等 ON_STOP。
         * 關螢幕時 Activity 也會停掉，但那時還在 PiP 裡、沒有離開回呼，不會被誤判成關掉。
         */
        var leftPip = false
        val pipListener = Consumer<PictureInPictureModeChangedInfo> { info ->
            if (info.isInPictureInPictureMode) {
                leftPip = false
                return@Consumer
            }
            val state = host.lifecycle.currentState
            when {
                !state.isAtLeast(Lifecycle.State.STARTED) -> {
                    leftPip = false
                    latestOnDismissed()
                }

                !state.isAtLeast(Lifecycle.State.RESUMED) -> leftPip = true
            }
        }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    leftPip = false
                    if (target.suppressed) {
                        target.suppressed = false
                        target.push()
                    }
                }

                Lifecycle.Event.ON_STOP -> if (leftPip) {
                    leftPip = false
                    latestOnDismissed()
                }

                else -> Unit
            }
        }
        val leaveHint = Runnable { target.enterOnLeaveHint() }

        host.addOnUserLeaveHintListener(leaveHint)
        host.addOnPictureInPictureModeChangedListener(pipListener)
        host.lifecycle.addObserver(observer)
        onDispose {
            host.removeOnUserLeaveHintListener(leaveHint)
            host.removeOnPictureInPictureModeChangedListener(pipListener)
            host.lifecycle.removeObserver(observer)
            handle.suppressor = null
            target.enabled = false
            target.suppressed = false
            target.push()
        }
    }
    return handle
}

/** 把目前想要的 PiP 參數推給系統；參數沒變就不再跨行程呼叫一次。 */
private class PipController(val activity: ComponentActivity) {
    var enabled: Boolean = false
    var suppressed: Boolean = false
    var aspectRatio: Float = DEFAULT_ASPECT_RATIO
    var sourceRectHint: Rect? = null

    private var lastPushed: PushedParams? = null

    private val autoEnter: Boolean get() = enabled && !suppressed

    fun push() {
        // 複製一份：Rect 是可變物件，拿參考比對會把「後來被改掉的同一個物件」當成沒變
        val next = PushedParams(autoEnter, aspectRatio, sourceRectHint?.let { Rect(it) })
        if (next == lastPushed) return
        // 從來沒開過就不必去關：免費使用者整場串流都不碰 PiP 的系統介面
        if (lastPushed == null && !next.autoEnter) return
        lastPushed = next
        // 裝置不支援 PiP 或比例被系統拒絕時會丟例外；PiP 是附加功能，不能讓串流頁崩
        runCatching { activity.setPictureInPictureParams(build(next.autoEnter)) }
    }

    /** API 26 到 30：系統沒有自動進入，離開提示時手動進。31 以上交給 autoEnterEnabled。 */
    fun enterOnLeaveHint() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) return
        if (!autoEnter || activity.isInPictureInPictureMode) return
        runCatching { activity.enterPictureInPictureMode(build(autoEnter = true)) }
    }

    private fun build(autoEnter: Boolean): PictureInPictureParams {
        val builder = PictureInPictureParams.Builder().setAspectRatio(rationalOf(aspectRatio))
        sourceRectHint?.takeIf { !it.isEmpty }?.let { builder.setSourceRectHint(it) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setAutoEnterEnabled(autoEnter)
            // 影片內容縮放時不要系統的交叉淡化，官方對影片類建議關掉
            builder.setSeamlessResizeEnabled(false)
        }
        return builder.build()
    }

    private data class PushedParams(val autoEnter: Boolean, val aspectRatio: Float, val hint: Rect?)
}

/** 系統允許的 PiP 比例是 1:2.39 到 2.39:1；兩端各留一點，免得浮點誤差剛好踩線被拒。 */
private fun rationalOf(ratio: Float): Rational {
    val safe = if (ratio.isFinite() && ratio > 0f) ratio else DEFAULT_ASPECT_RATIO
    val clamped = safe.coerceIn(MIN_PIP_RATIO, MAX_PIP_RATIO)
    return Rational((clamped * RATIO_DENOMINATOR).roundToInt(), RATIO_DENOMINATOR)
}

private const val DEFAULT_ASPECT_RATIO = 16f / 9f
private const val MIN_PIP_RATIO = 0.42f
private const val MAX_PIP_RATIO = 2.38f
private const val RATIO_DENOMINATOR = 1000
