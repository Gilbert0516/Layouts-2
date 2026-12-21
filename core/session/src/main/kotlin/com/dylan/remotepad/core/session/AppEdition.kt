package com.dylan.remotepad.core.session

/**
 * 版本身分（17 D2、D9）：現在這個 app 是「付費下載、全功能」還是「免費下載 + Pro 內購」。
 *
 * 不是建構常數也不是兩個包，而是由 Remote Config 的 `paid_edition_until`（付費期截止時刻）
 * 在執行期算出來：現在還沒到它就是 [PAID]，過了就是 [FREE]。同一個值也決定 Pro 權益
 * （[PaidEditionRules.isLegacyPaid]），所以「付費期買進來的人在轉免費之後仍然是 Pro」
 * 與「付費期不渲染購買入口」用的是同一條規則、同一個數字。
 *
 * 只影響**顯示**：設定頁 Pro 區、TV 的購買列、FAQ 題庫、關於頁副標。權益本身一律經
 * [ProStateProvider] 拿值，畫面不自己判斷。
 */
enum class AppEdition {

    /** 免費下載 + Pro 買斷內購：購買入口與付費牆會出現。 */
    FREE,

    /** 付費下載、全功能：購買入口與付費牆全部不渲染。 */
    PAID,
}

/** 執行期的版本身分來源；每次讀 [edition] 都重新算，畫面在 ViewModel 建構時取一次即可。 */
interface EditionProvider {
    val edition: AppEdition
}

/**
 * 付費期的兩條純規則（17 D9）。全部用 epoch 比較，`paidUntilSeconds` 是 Remote Config 的秒，
 * 時間戳參數是 Android 的毫秒；0 表示「不判定」。
 */
object PaidEditionRules {

    /** 現在早於付費期截止時刻就是 [AppEdition.PAID]。 */
    fun editionAt(nowMillis: Long, paidUntilSeconds: Long): AppEdition =
        if (paidUntilSeconds > 0 && nowMillis / MILLIS_PER_SECOND < paidUntilSeconds) AppEdition.PAID else AppEdition.FREE

    /**
     * 安裝時間早於付費期截止時刻的人，是買 app（含 0 元特價）進來的：Pro 恆為 true。
     *
     * 用 `PackageManager.firstInstallTime`：跨版本更新不變，只在解除安裝重裝時重置。
     * 清資料與重裝的情況刻意不接（使用者 2026-09-18 定案），走 FAQ 寄信換促銷碼。
     * 比的是安裝時間而不是「現在」，所以使用者改時鐘不會影響權益。
     */
    fun isLegacyPaid(firstInstallMillis: Long, paidUntilSeconds: Long): Boolean =
        paidUntilSeconds > 0 && firstInstallMillis > 0 && firstInstallMillis / MILLIS_PER_SECOND < paidUntilSeconds

    private const val MILLIS_PER_SECOND = 1000L
}
