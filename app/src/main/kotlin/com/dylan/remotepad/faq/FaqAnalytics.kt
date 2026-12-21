package com.dylan.remotepad.faq

/**
 * FAQ 頁埋點的參數值（01 §4.9）。
 *
 * 事件名本身在 `AnalyticsEvents.FAQ_OPEN` 與 `FAQ_EXPAND`，上報通道是注入的
 * `AppAnalytics`（04 §5.4：feature 只透過那個介面上報），所以這裡只留兩個入口代號。
 *
 * 收在一個 object 而不是各處散寫字串：**後台那張表沒有拼字檢查**，同一個入口寫成
 * `settings` 與 `setting` 會變成兩條互不相干的資料，在 App 裡完全看不出來。
 * 已上線的值不改名——改一次等於把之前累積的資料切成兩段。
 */
object FaqAnalytics {

    /** 從首頁頂欄的 FAQ 鍵進來。 */
    const val SOURCE_HOME = "home"

    /** 從設定 → 關於 → 常見問題進來。 */
    const val SOURCE_SETTINGS = "settings"
}
