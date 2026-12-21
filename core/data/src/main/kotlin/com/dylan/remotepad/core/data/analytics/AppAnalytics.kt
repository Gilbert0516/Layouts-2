package com.dylan.remotepad.core.data.analytics

/**
 * 統計事件的薄封裝（04 §5.4）：feature 模組只透過這個介面上報，實作在 core-session 接 corekit。
 * 事件不得含 Account ID、IP、主機名稱（02 §8）。
 */
interface AppAnalytics {
    /** @param value 對應 corekit 的 entry_point 參數，可為 null。 */
    fun log(event: String, value: String? = null)

    /** 沒有統計後端（單測、公開原始碼自行建置）時的空實作。 */
    object NoOp : AppAnalytics {
        override fun log(event: String, value: String?) = Unit
    }
}

/** 事件名稱集中在這裡，各 feature 不自己拼字串（04 §3.2 交付物的事件清單）。 */
object AnalyticsEvents {
    /** 精靈、登入與配對（feature-hosts 的 `HostsAnalytics` 經這裡上報，值的格式見該實作）。 */
    const val WIZARD_STEP = "wizard_step"
    const val WIZARD_RESULT = "wizard_result"
    const val LOGIN_RESULT = "login_result"
    const val PAIR_RESULT = "pair_result"
    const val PSN_REGIST = "psn_regist"
    const val REGISTER_METHOD = "register_method"
    const val DOCTOR_RUN = "doctor_run"

    /**
     * 串流開始（本地或遠端），值為 `stream`／`remote`。
     *
     * 不能叫 `session_start`：那是 Firebase 保留的自動事件名，自訂的同名事件會被 SDK 直接丟掉。
     */
    const val STREAM_SESSION_START = "stream_session_start"

    /**
     * 第一幀真的畫到 Surface（17 D6），值同 [STREAM_SESSION_START]：`stream`／`remote`。
     *
     * 這是廣告投放的轉換事件（18 §4）：`stream_session_start` 在會話物件建成時就報，PSN 登入成功
     * 但畫面沒出來也算，拿它優化廣告會把預算投給連不上的人。每次會話只報一次，重連不重報。
     */
    const val STREAM_FIRST_FRAME = "stream_first_frame"

    /**
     * 裝置能力判定（17 D4），每次安裝只報一次。
     *
     * 值是 `ok`／`warn_ram`／`warn_low_ram`／`warn_decoder`（多個命中取最嚴重的一個）。
     * 用來看 Play 裝置目錄的排除規則有沒有漏；刻意不帶機型（02 §8）。
     */
    const val DEVICE_TIER = "device_tier"
    const val QUALITY_CHANGE = "quality_change"
    const val PAYWALL_TRIGGER = "paywall_trigger"
    const val PAYWALL_SHOW = "paywall_show"
    const val PAYWALL_BUY_CLICK = "paywall_buy_click"
    const val PAYWALL_CLOSE = "paywall_close"
    const val PAYWALL_RESTORE_CLICK = "paywall_restore_click"

    /** 進入 FAQ 頁，值為入口代號 home／settings（01 §4.9）。 */
    const val FAQ_OPEN = "faq_open"

    /** 某一題由收合變展開，值為題目 id；上線後靠它決定哪幾題該刪該改。 */
    const val FAQ_EXPAND = "faq_expand"
    const val RP_VERSION_MISMATCH = "rp_version_mismatch"

    /**
     * 遠端連線（07 §9、§16 決策 1）。
     *
     * 值是 `start`／`retry_port_guessing`／`success`／`cancel`／`fail:<原因>`。
     * 「有多少人真的想遠端玩、卡在哪一步」這條漏斗就是靠它，所以失敗也要上報，
     * 不能只報成功。
     */
    const val REMOTE_CONNECT = "remote_connect"

    /**
     * 遠端連線這一輪的路由（core-session 的 `HolepunchOpener`，每輪一次）。
     *
     * 值是 `direct`／`vpn_bypass`／`vpn_no_bypass`，有信令代理時加 `+proxy_manual`／`+proxy_auto`（與 `stream_end` 同一組，定義在 core-session 的 `RemoteRouteTags`）。
     * 用來看「開 VPN 的人有多少、UDP 綁不回實體網路的有多少」，決定 VPN 相關的文案與功能要不要再投入。
     */
    const val REMOTE_ROUTE = "remote_route"

    /**
     * 打洞前的 PSN 推播預檢結果：`ok`／`unauthorized`／`unreachable`／`unknown`。
     * 沿用十分鐘內 OK 結果時不報（那一次沒有真的探）。
     */
    const val REMOTE_PREFLIGHT = "remote_preflight"

    /**
     * 串流會話結束（本地與遠端都記，一次會話一筆）。值的格式見 feature-stream 的 `StreamEndAnalytics`：
     * `remote|<cause>|<direct|vpn_bypass|vpn_no_bypass>|<proxy_none|proxy_manual|proxy_auto>|<時長檔位>`，
     * 本地是 `local|<cause>|na|na|<時長檔位>`。用來看開 VPN 的遠端會話是不是更常以「原因不明」結束。
     */
    const val STREAM_END = "stream_end"

    /**
     * 好評引導（01 §4.9），事件名與其他產品一致（android-inapp-review），跨產品才比得起來。
     *
     * 漏斗：`eligible → request → launch → complete`。`complete` 只代表 Play 的流程走完，
     * **不代表**卡片真的出現或使用者評了分，Play 從不回報這兩件事。
     *
     * - `eligible`：值為達成的條件 `controller`／`stream`
     * - `request`／`launch`／`complete`：值為 `prompt_<第幾次>`
     * - `error`：值為 `prompt_<第幾次>:<Play 錯誤碼>`，-99 代表不是 ReviewException
     */
    const val REVIEW_PROMPT_ELIGIBLE = "review_prompt_eligible"
    const val REVIEW_PROMPT_REQUEST = "review_prompt_request"
    const val REVIEW_PROMPT_LAUNCH = "review_prompt_launch"
    const val REVIEW_PROMPT_COMPLETE = "review_prompt_complete"
    const val REVIEW_PROMPT_ERROR = "review_prompt_error"

    /**
     * 應用內更新（flexible，docs/38 A2），由 app 的 `InAppUpdater` 上報。值：
     * - `prompt`：叫出 Play 的更新對話框（7 天最多一次）
     * - `accepted`／`declined`：使用者在對話框按了更新／關掉
     * - `downloaded`：背景下載完成，底部出「重新啟動」橫條
     * - `restart`：按了橫條上的重新啟動
     * - `failed:<code>`：查詢、對話框或下載失敗，code 是 Play 的 InstallErrorCode，
     *   對話框回 RESULT_IN_APP_UPDATE_FAILED 時是 `failed:flow`，不是 InstallException 時是 -99
     */
    const val APP_UPDATE = "app_update"

    /**
     * 外接顯示（13 §4.4）。
     *
     * 值是 `detected`（偵測到螢幕，未購買）／`take_over`（接管成功）／`failed`（Presentation
     * 放不上去）／`released`（拔線或停止投影，畫面交還手機）。`detected` 與 `take_over` 的
     * 比值就是這個付費點的轉化分母與分子。
     *
     * 刻意不上報螢幕名稱：那是使用者家裡或旅館電視的型號，屬於 02 §8 不該收的資訊。
     */
    const val EXTERNAL_DISPLAY = "external_display"

    /**
     * AI 副駕駛（docs/23/06 §3.10）。**不記問題內容與畫面**。
     *
     * - `copilot_entry_show`：串流頁入口曝光（每次會話一次）
     * - `copilot_key_set`：值為服務商 id（anthropic／google／openai）
     * - `copilot_probe`：值為 `ok` 或錯誤類別
     * - `copilot_ask`：值為服務商 id
     * - `copilot_answer`：值為延遲分桶 `lt1s`／`lt3s`／`lt6s`／`ge6s`／`timeout`
     * - `copilot_followup`、`copilot_describe`：無值
     * - `copilot_error`：值為錯誤類別
     * - `copilot_voice_hit`：值為指令 id；`copilot_voice_miss`：無值
     */
    const val COPILOT_ENTRY_SHOW = "copilot_entry_show"
    const val COPILOT_KEY_SET = "copilot_key_set"
    const val COPILOT_PROBE = "copilot_probe"
    const val COPILOT_ASK = "copilot_ask"
    const val COPILOT_ANSWER = "copilot_answer"
    const val COPILOT_FOLLOWUP = "copilot_followup"
    const val COPILOT_DESCRIBE = "copilot_describe"
    const val COPILOT_ERROR = "copilot_error"
    const val COPILOT_VOICE_HIT = "copilot_voice_hit"
    const val COPILOT_VOICE_MISS = "copilot_voice_miss"

    /**
     * 攻略搜尋（docs/23/08 §3.7）。**不記主題文字、不記攻略內容**。
     *
     * - `copilot_guide_open`：面板開啟；無值
     * - `copilot_guide_search`：送出一次研究；值為服務商 id
     * - `copilot_guide_first_token`：首字延遲分桶 `lt5s`／`lt15s`／`lt30s`／`ge30s`
     * - `copilot_guide_done`：完成延遲分桶 `lt10s`／`lt30s`／`lt60s`／`ge60s`／`timeout`
     * - `copilot_guide_followup`：值為 `with_frame` 或 `text`
     * - `copilot_guide_revise`：追問產生新版攻略；無值
     * - `copilot_guide_error`：值為錯誤類別（CopilotError.tag）
     * - `copilot_guide_reopen`：從攻略庫重開舊攻略；無值
     * - `copilot_guide_source_open`：點開來源連結；無值
     * - `copilot_guide_plain`：走知識模式（自填端點，沒有搜尋）；無值
     * - `copilot_guide_suggest`：看畫面認遊戲＋出預設主題；值為 `game`（認出遊戲）、`no_game`（只給了通用主題）或錯誤類別
     */
    const val COPILOT_GUIDE_OPEN = "copilot_guide_open"
    const val COPILOT_GUIDE_SEARCH = "copilot_guide_search"
    const val COPILOT_GUIDE_FIRST_TOKEN = "copilot_guide_first_token"
    const val COPILOT_GUIDE_DONE = "copilot_guide_done"
    const val COPILOT_GUIDE_FOLLOWUP = "copilot_guide_followup"
    const val COPILOT_GUIDE_REVISE = "copilot_guide_revise"
    const val COPILOT_GUIDE_ERROR = "copilot_guide_error"
    const val COPILOT_GUIDE_REOPEN = "copilot_guide_reopen"
    const val COPILOT_GUIDE_SOURCE_OPEN = "copilot_guide_source_open"
    const val COPILOT_GUIDE_PLAIN = "copilot_guide_plain"
    const val COPILOT_GUIDE_SUGGEST = "copilot_guide_suggest"

    /**
     * 直播助手（docs/28 §7.10）。**不記金鑰、推流位址、標題、聊天內容、頻道名稱**；平台只帶目錄裡的
     * 穩定代號（`twitch`、`custom`⋯）。值的格式由 core-live 的 `LiveAnalyticsValues` 產生：
     *
     * - `live_wizard_open`：開播精靈開啟；值為入口代號
     * - `live_platform_selected`：值為平台代號
     * - `live_start`：值為 `<tier>_<quality>_<mode>`，例如 `free_720p30_play`、`trial_1080p60_capture`
     *   （tier 是 `pro`／`trial`／`free`，mode 是 `play`（邊玩邊播）或 `capture`（純淨模式））
     * - `live_start_failed`：值為 `LiveError` 的小寫名稱，例如 `pipeline_unavailable`、`destination_missing`
     * - `live_end`：值為 `<時長級距>|<結束原因>`，級距 `lt1m`／`lt5m`／`lt15m`／`lt30m`／`lt60m`／`lt120m`／`ge120m`，
     *   原因是 `user` 或 `LiveError` 的小寫名稱
     * - `live_reconnect`：值為 `ok`（重連成功）或 `gave_up`（約 2 分鐘後放棄）
     * - `rec_start`：值為錄影檔位，例如 `720p30`；`rec_end`：值為時長級距，寫入失敗為 `error`
     * - `live_paywall`：直播的付費牆；值為付費牆來源代號
     */
    const val LIVE_WIZARD_OPEN = "live_wizard_open"
    const val LIVE_PLATFORM_SELECTED = "live_platform_selected"
    const val LIVE_START = "live_start"
    const val LIVE_START_FAILED = "live_start_failed"
    const val LIVE_END = "live_end"
    const val LIVE_RECONNECT = "live_reconnect"
    const val REC_START = "rec_start"
    const val REC_END = "rec_end"
    const val LIVE_PAYWALL = "live_paywall"
}
