package com.dylan.remotepad.core.ui.insets

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext

/**
 * 沉浸頁要求的方向。
 *
 * 以前只有 `landscape: Boolean`，false 等於「跟感測器轉」，表達不了「鎖直向」；
 * 直向佈局編輯（19 B2b）需要第三種狀態。
 */
enum class ImmersiveOrientation {
    /** 鎖橫向，允許 180° 翻轉（[ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE]）。 */
    LANDSCAPE,

    /** 鎖直向，允許 180° 翻轉（[ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT]）。 */
    PORTRAIT,

    /** 不鎖，交給系統與感測器（[ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED]）；TV 串流用。 */
    UNLOCKED,
    ;

    internal val requested: Int
        get() = when (this) {
            LANDSCAPE -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            PORTRAIT -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            UNLOCKED -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
}

/**
 * 進入沉浸頁（控制器、串流、佈局編輯器）的一站式效果（04 §5.2）：隱藏系統列、填滿挖孔區、
 * 保持螢幕常亮、鎖橫向；最後一個沉浸頁離開組合時全部還原。
 *
 * 保留給既有呼叫端的寫法：[landscape] 為 true 鎖橫向、false 不鎖方向（行為與加入
 * [ImmersiveOrientation] 之前完全一樣）。要鎖直向請用帶 `orientation` 的版本。
 *
 * @param releasedOrientation 最後一個沉浸頁離開時要交還的方向；`null` 表示依裝置尺寸自動決定
 *   （見 [releasedOrientationFor]）。
 */
@Composable
fun ImmersiveEffect(
    enabled: Boolean = true,
    landscape: Boolean = true,
    keepScreenOn: Boolean = true,
    releasedOrientation: Int? = null,
) {
    ImmersiveEffect(
        enabled = enabled,
        orientation = if (landscape) ImmersiveOrientation.LANDSCAPE else ImmersiveOrientation.UNLOCKED,
        keepScreenOn = keepScreenOn,
        releasedOrientation = releasedOrientation,
    )
}

/**
 * 同上，方向用 [ImmersiveOrientation] 指定（可鎖直向）。
 *
 * [orientation] 刻意沒有預設值：兩個版本其他參數都有預設，這裡再給預設的話
 * `ImmersiveEffect()` 會變成多載不明確。
 */
@Composable
fun ImmersiveEffect(
    orientation: ImmersiveOrientation,
    enabled: Boolean = true,
    keepScreenOn: Boolean = true,
    releasedOrientation: Int? = null,
) {
    val activity = LocalContext.current.findActivity()
    DisposableEffect(enabled, orientation, keepScreenOn, activity, releasedOrientation) {
        if (activity == null || !enabled) return@DisposableEffect onDispose {}
        val owner = ImmersiveOwners.Owner(orientation.requested, keepScreenOn)
        ImmersiveOwners.push(activity, owner)
        // 交還方向的值在 onDispose 當下才算：離場前可能已經摺開或轉向，那時的螢幕尺寸才是對的
        onDispose {
            ImmersiveOwners.pop(activity, owner, releasedOrientation ?: releasedOrientationFor(activity))
        }
    }

    // 進出多視窗（含 PiP）時只重跑系統列那一段，**不碰方向**：多視窗與 PiP 裡系統本來就不理
    // requestedOrientation，反覆設定只會在放大回全螢幕的那一刻多一次轉向請求。
    // 不把這個值放進上面的 key：換 key 等於 pop 再 push，最後一個沉浸頁 pop 時會把方向交還出去。
    val inMultiWindow = rememberIsInMultiWindowMode()
    LaunchedEffect(activity, enabled, inMultiWindow) {
        if (activity != null && enabled) ImmersiveOwners.refreshSystemBars(activity)
    }
}

/**
 * 離開沉浸頁時要交還的方向（實機回饋 一-5、09 §4-4 決策）。
 *
 * 手機（`smallestScreenWidthDp < 600`）一律回 [ActivityInfo.SCREEN_ORIENTATION_PORTRAIT]：
 * 交還給感測器等於讓使用者回到首頁時還停在橫屏、得自己轉回來。
 *
 * 平板與摺疊機（`>= 600`）交還給感測器（[ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED]）：
 * 這類裝置橫放本來就是常態，強制轉直向等同在 manifest 鎖死方向，而 v1.1 刻意避開了那個做法。
 *
 * 用 `smallestScreenWidthDp` 而不是當下的寬度：當下寬度在沉浸頁裡永遠是橫向的長邊，
 * 任何手機都會被判成平板。`smallestScreenWidthDp` 與資源限定詞 `sw600dp` 同一個定義，
 * 與裝置當下怎麼拿著無關。
 */
private fun releasedOrientationFor(activity: Activity): Int =
    if (activity.resources.configuration.smallestScreenWidthDp >= TABLET_MIN_WIDTH_DP) {
        ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    } else {
        ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
    }

/** 大螢幕的門檻，與資源限定詞 `sw600dp` 一致。 */
private const val TABLET_MIN_WIDTH_DP = 600

/**
 * 目前還在組合裡的沉浸頁，後進入的在最上面。
 *
 * 沉浸頁之間互相導航（控制器 → 佈局編輯器 → 返回）時，新頁面的 effect 先執行、舊頁面的
 * onDispose 後執行。以前每一頁離開時都直接把方向還成豎屏，於是舊頁的還原蓋掉新頁剛設的橫向，
 * 進出編輯器時畫面來回跳橫豎屏（實機回饋）。改成堆疊：還有別的沉浸頁在，就套用最上面那一頁的設定；
 * 堆疊清空才真的離開沉浸、交還方向。
 *
 * 只在主執行緒被 Compose 呼叫，不需要同步。
 */
private object ImmersiveOwners {
    /** 用參考相等區分每一次進入：同一頁重組後換參數，會先 pop 舊的再 push 新的。 */
    class Owner(val requestedOrientation: Int, val keepScreenOn: Boolean)

    private val owners = ArrayList<Owner>()

    fun push(activity: Activity, owner: Owner) {
        owners += owner
        apply(activity, owner)
    }

    fun pop(activity: Activity, owner: Owner, releasedOrientation: Int) {
        owners.remove(owner)
        val top = owners.lastOrNull()
        if (top != null) {
            apply(activity, top)
        } else {
            ImmersiveMode.exit(activity)
            ImmersiveMode.keepScreenOn(activity, false)
            activity.requestedOrientation = releasedOrientation
        }
    }

    /** 多視窗狀態變了：還有沉浸頁在才重設系統列，方向與常亮不動。 */
    fun refreshSystemBars(activity: Activity) {
        if (owners.isEmpty()) return
        ImmersiveMode.enter(activity)
    }

    private fun apply(activity: Activity, owner: Owner) {
        ImmersiveMode.enter(activity)
        ImmersiveMode.keepScreenOn(activity, owner.keepScreenOn)
        val wanted = owner.requestedOrientation
        // 方向沒變就不重設：重設同一個值雖然無害，但少一次 Activity 的方向請求
        if (activity.requestedOrientation != wanted) activity.requestedOrientation = wanted
    }
}

/** 從 Compose 的 Context 找回 Activity；找不到回 null。 */
tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
