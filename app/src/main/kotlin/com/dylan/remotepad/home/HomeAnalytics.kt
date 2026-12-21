package com.dylan.remotepad.home

/**
 * 首頁埋點（16 §6.3、27 B2）。
 *
 * 事件名沒有放進 core-data 的 `AnalyticsEvents`：那份清單是給各 feature 模組共用的，
 * 而首頁只有 app 模組自己畫（FAQ 的 `FaqAnalytics` 同一個道理）。
 */
object HomeAnalytics {

    /**
     * 主機卡主按鈕按下之後的落點，值為 `<模式>:<落點>`。不帶主機名稱、IP、Account ID（02 §8）。
     *
     * - `stream:local`／`stream:local_wake`：探到，走區網（待機先喚醒）。
     * - `stream:not_found`：沒探到，卡片切到遠端等使用者自己按（遠端被後台關掉時是 `stream:doctor_not_found`）。
     * - `remote:local`／`remote:local_wake`：選了遠端但主機就在區網，自動改走本地。
     * - `remote:remote`：照常走遠端；`remote:prefer_off`：關了自動改路，沒去探就走遠端。
     * - `controller`：僅當手柄。
     *
     * `stream:not_found` 之後緊接一筆 `remote:*` 的比例，就是「找不到主機時切到遠端」這個設計的接受度。
     */
    const val EVENT_HOME_PLAY: String = "home_play"

    /**
     * 使用者手動切了卡片上的模式，值為切到的模式（`stream`／`remote`／`controller`）。
     * 對照 [EVENT_HOME_PLAY] 看自動預選猜錯的比例：切換次數高代表 [autoCardMode] 的規則要改。
     */
    const val EVENT_HOME_MODE: String = "home_mode"

    /**
     * 首頁一輪區網探索的結論（27 B2），值為 `ps5`／`ps4`／`none`／`no_wifi`，每次安裝只報一次，
     * 報過 `none`／`no_wifi` 的之後第一次看到主機再補報一次世代。規則在 [LanConsoleReport]。
     * 不帶主機名稱、位址、數量（02 §8）。「報過 `ps5`／`ps4` 的新用戶」是重算登入與設定完成率的分母。
     */
    const val EVENT_LAN_CONSOLE: String = "lan_console"

    /**
     * 首頁直播卡的「開播」按下去走了哪條路（docs/28 §4.1）。不帶主機名稱、平台、標題（02 §8）。
     *
     * - [LIVE_NO_HOST]：一台主機都沒有。這個比例就是「衝著直播來、但還沒設定主機」的人。
     *   docs/38 B5 起不再擋「先設定主機」的對話框，直接進開播精靈（精靈最後一步導去設定主機）。
     * - [LIVE_QUICK]：有上次的目的地，出一鍵開播的確認框。
     * - [LIVE_SETUP]：沒有上次的目的地，進開播精靈（之後精靈自己會報 `live_wizard_open`）。
     */
    const val EVENT_HOME_LIVE: String = "home_live"
    const val LIVE_NO_HOST: String = "no_host"
    const val LIVE_QUICK: String = "quick"
    const val LIVE_SETUP: String = "setup"

    /** [EVENT_HOME_PLAY] 裡遠端在自動改路關閉時的落點。 */
    const val REMOTE_PREFER_OFF: String = "prefer_off"

    /** [EVENT_HOME_PLAY] 裡串流沒找到主機、切到遠端的落點。 */
    const val STREAM_NOT_FOUND: String = "not_found"

    /**
     * 付費牆來源：主機卡選遠端按下主按鈕時彈的那一次。
     *
     * 與設定頁、遠端連線頁的 `ProAccess.SOURCE_REMOTE` 分開，才看得出首頁卡片上常駐的「遠端」
     * 帶來多少付費牆曝光。代號沿用 corekit 的慣例：小寫、底線、上線後不改名。
     */
    const val SOURCE_HOME_REMOTE: String = "home_remote"
}
