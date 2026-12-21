package com.dylan.remotepad.pro

/**
 * Pro 內購商品的唯一定義（docs/28 §9.4、§9.7）。`RemotePadApplication` 的 corekit 設定與付費牆都只讀這裡。
 *
 * 跟 corekit 的「限時折扣」做法一樣是兩個一次性商品：[ORIGINAL] 是定價、[LAUNCH] 是首發價，
 * 買任何一個都解鎖同一組 Pro；首發價掛不掛由 Remote Config `pro_launch_price_until`（epoch 秒，
 * 0 表示不在首發期）決定，全體用戶看到同一個截止時刻，付費牆上倒數。
 *
 * ID 不帶 lifetime：權益判斷只看「有沒有這項權益」（docs/28 §9.3 第 3 點），商品叫什麼不影響功能側，
 * 以後加訂閱是另開商品，不必回頭改這兩個。
 */
object ProProducts {

    /** 定價商品，建議 14.99 美元（docs/28 §9.4 第一檔）。 */
    const val ORIGINAL: String = "pro_live"

    /** 首發價商品，建議 9.99 美元，掛 4 週（docs/28 §9.4）。 */
    const val LAUNCH: String = "pro_live_launch"

    /**
     * 已作廢的舊商品（付費下載之前的 Pro 買斷）。不再賣，但 Play 上若有這兩個的購買紀錄
     * （測試購買、17 D9 客服發給舊用戶的促銷碼）仍然算擁有 Pro：corekit 的已購校正查不到
     * 「設定的商品」就會把 Pro 收回，所以要把它們登記成照樣認的商品。
     */
    val RETIRED: Array<String> = arrayOf("pro_lifetime", "pro_lifetime_launch")

    /** Play 價格還沒讀到之前的佔位（corekit `fallbackPrices`）；正式顯示一律用 Play 回來的當地價格。 */
    const val FALLBACK_PRICE_ORIGINAL: String = "US$14.99"
    const val FALLBACK_PRICE_LAUNCH: String = "US$9.99"

    /** 9.99 對 14.99 約 33% off；兩檔價格都讀到時改用實際價格算。 */
    const val FALLBACK_DISCOUNT_PERCENT: Int = 33
}
