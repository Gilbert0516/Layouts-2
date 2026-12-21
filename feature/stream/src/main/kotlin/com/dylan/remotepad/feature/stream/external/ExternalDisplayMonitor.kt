package com.dylan.remotepad.feature.stream.external

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.view.Display
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

/**
 * 目前可以拿來放內容的外接螢幕（13 §2.4）。
 *
 * `DISPLAY_CATEGORY_PRESENTATION` 回傳帶 `Display.FLAG_PRESENTATION` 的那些 display，
 * 系統已經判斷過「這個 display 適合放內容嗎」。**有線 HDMI 與系統的無線投影都會出現在
 * 這裡**，而我們刻意不去分辨兩者：Android 沒有可靠的公開 API 做這件事（`Display.getType()`
 * 是 hidden API），猜錯比不猜更糟。差異只在提示文案那一層講（13 §5）。
 *
 * 同時接了兩個（例如插著 HDMI 又開了投影）時取第一個，這是極罕見的情況，不值得為它做選擇 UI。
 */
internal fun DisplayManager.presentationDisplay(): Display? =
    runCatching { getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION) }
        .getOrNull()
        ?.firstOrNull { it.isValid }

/**
 * 外接螢幕的接上與拔除（13 §6 批次 1）。
 *
 * **不能只靠 `onDisplayAdded`**：使用者完全可能先把線插好才打開 app，那時 listener 還沒註冊，
 * 事件早就發完了。所以每次 `ON_RESUME` 都主動掃一次現況。
 *
 * @param enabled false 時一律回 null 且不註冊 listener（TV 形態本身就接在電視上，見
 *   `ExternalDisplayPolicy.supports`）。
 */
@Composable
internal fun rememberExternalDisplay(enabled: Boolean): Display? {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var display by remember { mutableStateOf<Display?>(null) }

    DisposableEffect(enabled, context, lifecycleOwner) {
        if (!enabled) {
            display = null
            return@DisposableEffect onDispose { }
        }
        val manager = context.getSystemService(DisplayManager::class.java)
        if (manager == null) {
            display = null
            return@DisposableEffect onDispose { }
        }
        val handler = Handler(Looper.getMainLooper())
        fun refresh() {
            val next = manager.presentationDisplay()
            // 比 displayId 而不是物件：Display 實例每次查詢都是新的，直接比會一直觸發重組
            if (next?.displayId != display?.displayId) display = next
        }
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = refresh()
            override fun onDisplayRemoved(displayId: Int) = refresh()

            /**
             * 解析度或更新率變了。這裡也要重掃：有些機型在鏡像剛建立時先報一個尚未就緒的
             * display，`isValid` 要等 changed 才為 true。
             */
            override fun onDisplayChanged(displayId: Int) = refresh()
        }
        manager.registerDisplayListener(listener, handler)
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) refresh()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        refresh()
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            manager.unregisterDisplayListener(listener)
            display = null
        }
    }
    return display
}
