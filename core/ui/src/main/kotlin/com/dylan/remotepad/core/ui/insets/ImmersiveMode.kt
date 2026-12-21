package com.dylan.remotepad.core.ui.insets

import android.app.Activity
import android.os.Build
import android.view.View
import android.view.WindowManager
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/**
 * 沉浸模式（04 §5.2）：控制器與串流頁進入時隱藏系統列，離開時還原。
 *
 * 系統列以滑動暫時喚出（`BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE`），
 * 並讓畫面填滿挖孔區；疊層與手柄元素以 [Modifier.avoidCutoutAndGestures] 避讓。
 */
object ImmersiveMode {

    /**
     * 進入沉浸：隱藏系統列 + 暫時喚出行為 + 內容延伸到挖孔區。
     *
     * 多視窗（分割畫面、自由視窗、PiP）下不藏系統列：那時系統列屬於整個螢幕而不是這個視窗，
     * 硬藏會被系統馬上叫回來，畫面跟著閃。挖孔設定照做，回到全螢幕時再由呼叫端重跑一次。
     */
    fun enter(activity: Activity) {
        val window = activity.window
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        if (activity.isInMultiWindowMode) {
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_DEFAULT
            controller.show(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        }
        applyCutoutMode(activity, always = true)
    }

    /** 離開沉浸：還原系統列與挖孔行為。 */
    fun exit(activity: Activity) {
        val window = activity.window
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_DEFAULT
        controller.show(WindowInsetsCompat.Type.systemBars())
        applyCutoutMode(activity, always = false)
    }

    /**
     * 挖孔模式：API 30 以上用 `ALWAYS` 讓內容填滿挖孔區，
     * API 28／29 只有 `SHORT_EDGES`，更低版本沒有挖孔 API。
     */
    private fun applyCutoutMode(activity: Activity, always: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        val attributes = activity.window.attributes
        attributes.layoutInDisplayCutoutMode = when {
            !always -> WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R ->
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS

            else -> WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        activity.window.attributes = attributes
    }

    /** 讓螢幕在沉浸期間不自動熄滅。 */
    fun keepScreenOn(activity: Activity, keepOn: Boolean) {
        val view: View = activity.window.decorView
        view.keepScreenOn = keepOn
    }
}
