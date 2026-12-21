package com.dylan.remotepad.core.live.background

import kotlinx.coroutines.flow.StateFlow

/**
 * 熄屏與背景直播（docs/28 §7.8 第二段、§12 L9）給畫面用的那一面。
 *
 * 實作在 app 模組（`LiveBackgroundCoordinator`）：前景服務、常駐通知、wake lock 都得宣告在 app 的
 * manifest 裡，core-live 碰不到。畫面（feature-live 的設定、精靈、直播面板）只認這個介面。
 *
 * 啟用條件是兩個開關都開：Remote Config `live_background_enabled`（預設關，docs/28 §12.2：
 * 前景服務要過 Play 的宣告，審核結果不能卡住其他功能）＋使用者的「螢幕關閉時繼續直播」。
 * 任一個關著時什麼都不做：不起服務、不建通知頻道、不要通知權限，直播照第一版跟著串流頁走。
 *
 * 所有方法在主執行緒呼叫。
 */
interface LiveBackgroundControl {

    /**
     * 這台、這一版能不能提供背景直播：遠端開關開著，而且 manifest 裡真的有宣告服務
     * （前景服務宣告沒過審、把服務從 manifest 拿掉的那一版，這裡會自動變 false）。
     * false 時畫面不要顯示這個設定。
     */
    val available: StateFlow<Boolean>

    /** 使用者的「螢幕關閉時繼續直播」。 */
    val userEnabled: StateFlow<Boolean>

    fun setUserEnabled(enabled: Boolean)

    /**
     * 功能開著（[available] 且 [userEnabled]）但 Android 13+ 沒有通知權限。
     *
     * 沒有權限時前景服務照樣能跑、直播照樣不會在熄屏時斷，只是常駐通知（時長、結束鍵）看不到。
     * 畫面看到 true 就去請求 `POST_NOTIFICATIONS`，結果交回 [onNotificationPermissionResult]。
     */
    val needsNotificationPermission: StateFlow<Boolean>

    fun onNotificationPermissionResult(granted: Boolean)

    /** 前景服務正在跑：這一刻熄屏或切到別的 app，直播都不會被結束。 */
    val active: StateFlow<Boolean>
}
