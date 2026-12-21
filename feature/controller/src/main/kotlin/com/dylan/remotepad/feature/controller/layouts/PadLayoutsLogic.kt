package com.dylan.remotepad.feature.controller.layouts

import com.dylan.remotepad.core.data.db.LayoutOrientation
import com.dylan.remotepad.core.input.layout.PadLayoutJson
import com.dylan.remotepad.core.data.repo.PadLayout as StoredPadLayout

/** 清單頁的一列。 */
data class LayoutListItem(
    val id: String,
    val name: String,
    val builtIn: Boolean,
    val orientation: LayoutOrientation,
) {
    /** 內建佈局不能改名、不能刪（DAO 也擋刪除，這裡是 UI 不給按鈕）。 */
    val editable: Boolean get() = !builtIn
}

/** 佈局清單頁（19 B2c）的純邏輯，可單測。 */
object PadLayoutsLogic {

    /** 大螢幕門檻，與 `sw600dp`、[com.dylan.remotepad.core.ui.insets.ImmersiveEffect] 同一個定義。 */
    const val PORTRAIT_TAB_MIN_WIDTH_DP: Int = 600

    /** 使用者佈局名稱的長度上限；太長在手柄頁頂部晶片與清單列都會被截斷得看不出是哪一套。 */
    const val MAX_NAME_LENGTH: Int = 40

    /**
     * 直向分頁只在大螢幕顯示（19 決策 4）。
     *
     * 手機的手柄模式與串流都鎖橫向，直向佈局在手機上沒有地方用得到；
     * 顯示出來只會讓人編了一份永遠看不到效果的佈局。
     */
    fun showPortraitTab(smallestScreenWidthDp: Int): Boolean =
        smallestScreenWidthDp >= PORTRAIT_TAB_MIN_WIDTH_DP

    /** 儲存列 → 清單列，順序沿用 DAO 的排序（sort_order、updated_at）。 */
    fun itemsFor(stored: List<StoredPadLayout>, orientation: LayoutOrientation): List<LayoutListItem> =
        stored.filter { it.orientation == orientation }
            .map { LayoutListItem(it.layoutId, it.name, it.isBuiltIn, it.orientation) }

    /** 改名輸入的整理：去頭尾空白、截到上限；空字串回 null（不接受）。 */
    fun normalizeName(input: String): String? =
        input.trim().take(MAX_NAME_LENGTH).trim().ifEmpty { null }

    /**
     * 改名後要寫回資料庫的那一列；內建、名稱無效或沒變時回 null（不寫）。
     *
     * 名稱存在兩個地方：`name` 欄位（清單用）與 `layout_json` 裡的 name（編輯器、手柄頁、串流頁
     * 解出 [com.dylan.remotepad.core.input.layout.PadLayout] 後顯示的是這個）。只改欄位的話清單改了、
     * 手柄頁頂部晶片還是舊名，所以兩處一起改。JSON 解不開時只改欄位，至少清單是對的。
     */
    fun renamed(stored: StoredPadLayout, input: String, now: Long): StoredPadLayout? {
        if (stored.isBuiltIn) return null
        val name = normalizeName(input) ?: return null
        if (name == stored.name) return null
        val json = PadLayoutJson.decode(stored.layoutJson).getOrNull()
            ?.let { PadLayoutJson.encode(it.copy(name = name)) }
            ?: stored.layoutJson
        return stored.copy(name = name, layoutJson = json, updatedAt = now)
    }
}
