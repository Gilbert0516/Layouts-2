package com.dylan.remotepad.core.ui.theme

/**
 * 主題偏好列舉。
 *
 * 持久化只存 [key] 字串，讓資料層不必依賴 Compose（05 §11.2 的變體，見 04 §2.2 依賴規則）。
 */
enum class UiTheme(val key: String) {
    /** 主題 01 競技 HUD。 */
    HUD("hud"),

    /** 主題 02 機甲工業。 */
    MECHA("mecha"),

    /** 主題 03 日落大道。 */
    SUNSET("sunset");

    companion object {
        /**
         * 無法辨識 key 時的退路，也是預覽與 CompositionLocal 的初值。
         *
         * 沒選過主題的人用哪一套不看這裡：新安裝 Sunset、更新上來的維持 HUD，
         * 由 core-data 的 `UiPreferences` 判定後寫進偏好（2026-11-16）。
         */
        val Default: UiTheme = HUD

        /**
         * 設定頁（手機外觀頁、TV 設定頁）的排列順序：Sunset 是新安裝的預設，排第一，
         * 其餘照宣告順序（2026-11-16）。宣告順序不動，預覽與測試仍照 [entries] 走。
         */
        val displayOrder: List<UiTheme> = listOf(SUNSET) + entries.filter { it != SUNSET }

        /** 由持久化字串還原；讀不到或無法辨識時回預設。 */
        fun fromKey(key: String?): UiTheme =
            entries.firstOrNull { it.key == key } ?: Default
    }
}
