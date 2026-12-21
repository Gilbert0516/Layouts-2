package com.dylan.remotepad.core.data.repo

/**
 * 這個帳號當初是用哪一條路徑取得的（docs/16 §1.2）。
 *
 * 兩個用途：token 過期時直接把使用者送回同一條路徑重登（09 二-4），以及埋點看各路徑的成功率。
 *
 * [key] 與 feature-hosts 的 `AccountPath.key` 一字不差；兩邊各自定義、以 key 互轉，
 * core-data 才不必反過來依賴 feature 模組。舊資料沒有這一欄（v4 以前），讀出來是 null，
 * 由上層視為瀏覽器路徑——那是 M1 上架時的建議路徑。
 */
enum class AccountLoginMethod(val key: String) {
    /** 在 app 內的內嵌登入頁登入。 */
    EMBEDDED("embedded"),

    /** 用系統瀏覽器（Custom Tabs）登入後把網址帶回來。 */
    BROWSER("browser"),

    /** 手打 Account ID，沒有登入。 */
    ACCOUNT_ID("account_id"),

    /** 用 Online ID 公開查詢，沒有登入。 */
    ONLINE_ID("online_id"),
    ;

    companion object {
        /** 由 key 還原；認不得（舊版寫入、或未來版本降級回來）一律回 null。 */
        fun fromKey(key: String?): AccountLoginMethod? =
            entries.firstOrNull { it.key == key }
    }
}
