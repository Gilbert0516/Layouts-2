package com.dylan.remotepad.core.live.api

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * 串流頁與直播面板之間的畫面訊號（docs/28 §4.1、§4.4）。
 *
 * 兩邊分屬 feature-stream 與 feature-live，互不依賴：串流頁的 QuickPanel 只會說「使用者要開直播面板」，
 * 面板自己決定顯示設定流程還是直播中的控制項。這裡只放畫面狀態，跟引擎的 [LiveController] 無關。
 * 另一件事是「串流頁的疊層在不在」，App 根部的總結卡靠它避開重複（docs/28 §7.8）。
 */
@Singleton
class LiveUiSignals @Inject constructor() {

    private val _panelOpen = MutableStateFlow(false)

    /** 直播面板是不是開著。 */
    val panelOpen: StateFlow<Boolean> = _panelOpen.asStateFlow()

    fun openPanel() {
        _panelOpen.value = true
    }

    fun closePanel() {
        _panelOpen.value = false
    }

    // ---- 麥克風權限 ----

    private val _micPermissionTick = MutableStateFlow(0)

    /**
     * 直播面板每拿到一次 RECORD_AUDIO 就加一（計數不用布林：同一個值連發兩次 StateFlow 不會再通知）。
     * 串流頁收這個去補開麥克風：權限是在 `wantsMicrophone` 已經是 true 之後才拿到的話，
     * `wantsMicrophone` 不會再變，沒人叫的話整場沒有麥克風。起始值 0 不代表任何事。
     */
    val micPermissionTick: StateFlow<Int> = _micPermissionTick.asStateFlow()

    /** 直播面板的麥克風權限請求成功（或本來就有）時呼叫。任何執行緒都可以。 */
    fun notifyMicPermissionGranted() {
        _micPermissionTick.update { it + 1 }
    }

    // ---- 串流頁的直播疊層在不在畫面上 ----

    /** 掛進串流頁的疊層數（導航轉場時新舊兩頁會短暫同時組合，所以用計數不用布林）。只在主執行緒動。 */
    private var overlayCount = 0

    private val _streamOverlayPresent = MutableStateFlow(false)

    /**
     * 串流頁的直播疊層正在組合中。true 時總結卡與失敗提示由串流頁那一份畫（`LiveOverlayHook`），
     * App 根部的全域那一份（`LiveGlobalHost`）讓位，免得疊兩張。
     */
    val streamOverlayPresent: StateFlow<Boolean> = _streamOverlayPresent.asStateFlow()

    fun onStreamOverlayShown() {
        overlayCount++
        _streamOverlayPresent.value = overlayCount > 0
    }

    fun onStreamOverlayHidden() {
        overlayCount = (overlayCount - 1).coerceAtLeast(0)
        _streamOverlayPresent.value = overlayCount > 0
    }
}
