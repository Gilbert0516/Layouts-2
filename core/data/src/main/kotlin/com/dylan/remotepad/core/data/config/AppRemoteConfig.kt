package com.dylan.remotepad.core.data.config

/**
 * Remote Config 的讀取介面（04 §2.2 規則 5）：其他模組只透過它拿值，方便單測注入。
 * key 與本地預設值以 04 §4.6 與 app/src/main/assets/remote_config_defaults.xml 為準。
 */
interface AppRemoteConfig {
    fun string(key: String, default: String): String
    fun long(key: String, default: Long): Long
    fun boolean(key: String, default: Boolean): Boolean

    /** 永遠回傳程式碼預設值。 */
    object Defaults : AppRemoteConfig {
        override fun string(key: String, default: String): String = default
        override fun long(key: String, default: Long): Long = default
        override fun boolean(key: String, default: Boolean): Boolean = default
    }
}

/** key 常數與程式碼端預設值（與 remote_config_defaults.xml 一致，04 §8 規則 6）。 */
object RemoteConfigKeys {
    const val FREE_STREAM_MAX_PROFILE = "free_stream_max_profile"
    const val FREE_STREAM_MAX_PROFILE_DEFAULT = "720p30"

    const val PRO_LAUNCH_PRICE_UNTIL = "pro_launch_price_until"

    /**
     * 付費下載期的截止時刻（epoch 秒，17 D9）。
     *
     * 兩件事都看它：① 安裝時間早於它的人視為「買 app 進來的」，Pro 權益恆為 true；
     * ② 現在還沒到它就是付費期，設定頁 Pro 區不渲染、FAQ 用付費版題庫。
     * 付費期填一個固定的遠未來值；轉免費加內購那一版，把真正的轉換時刻 T 同時寫進
     * 這個常數、`remote_config_defaults.xml` 與 Firebase 後台（17 §7.1）。0 表示不判定。
     */
    const val PAID_EDITION_UNTIL = "paid_edition_until"

    /**
     * 2026-10-19T00:00:00Z，付費下載期結束的時刻。與 `remote_config_defaults.xml` 同值。
     *
     * 付費期時這裡是 2100 年；付費期已經結束，再留遠未來值的話，抓不到遠端設定的新裝置
     * （第一次啟動就離線、Firebase 被擋）會被當成付費期裝進來的人，永久拿到 Pro。
     */
    const val PAID_EDITION_UNTIL_DEFAULT = 1_792_368_000L
    const val DECODER_BLOCKLIST = "decoder_blocklist"
    const val DECODER_ALLOWLIST = "decoder_allowlist"
    const val COMPAT_NOTICE = "compat_notice"
    const val FEATURE_REMOTE_PSN_ENABLED = "feature_remote_psn_enabled"
    const val FEATURE_REMOTE_UPNP_ENABLED = "feature_remote_upnp_enabled"

    /**
     * 遠端連線開著 VPN 時，把打洞與串流的 UDP 綁回實體網路（core-session 的 `RemoteUdpBypass`）。
     * 綁定在某些機型或 VPN 上出事時一鍵關掉，退回「UDP 跟著 VPN 走」的舊行為。
     * 讀取端在 core-session 的 `HolepunchOpener` 與 core-net 的路由解析。
     */
    const val REMOTE_VPN_BYPASS_ENABLED = "remote_vpn_bypass_enabled"
    const val REMOTE_VPN_BYPASS_ENABLED_DEFAULT = true

    /**
     * 打洞前先探 PSN 推播 WebSocket 連不連得上（core-session 的 `HolepunchOpener`）。
     * 連不上時原生端會永久卡在建立會話，預檢讓它在十幾秒內就回「PSN 連不上」。
     * 預檢本身誤判時（例如 Sony 換了端點）一鍵關掉。
     */
    const val REMOTE_PSN_PREFLIGHT_ENABLED = "remote_psn_preflight_enabled"
    const val REMOTE_PSN_PREFLIGHT_ENABLED_DEFAULT = true
    const val FEATURE_STREAM_HEVC_ENABLED = "feature_stream_hevc_enabled"
    const val APP_PRO_SOFT_PAYWALL = "app_pro_soft_paywall"

    /**
     * 好評引導總開關（01 §4.9）。false 時首頁完全不請求評分卡；配額被打爆或政策變動時
     * 一鍵關掉，不必等發版。讀取端在 HomeViewModel。
     */
    const val REVIEW_PROMPT_ENABLED = "review_prompt_enabled"
    const val REVIEW_PROMPT_ENABLED_DEFAULT = true

    /**
     * 應用內更新（flexible，docs/38 A2）總開關。false 時 MainActivity 完全不向 Play 查更新、
     * 不註冊下載監聽；Play 端出狀況或提示太煩時一鍵關掉。讀取端是 app 的 `InAppUpdater`（冷啟動讀一次）。
     */
    const val IN_APP_UPDATE_ENABLED = "in_app_update_enabled"
    const val IN_APP_UPDATE_ENABLED_DEFAULT = true

    /**
     * 好評引導的「順暢體驗」門檻（27 C3）：單次串流滿幾分鐘、或手柄會話成功幾次算達標。
     * 首發的 20 分鐘／5 次一個月只有 9 人達標，放寬後做成遠端值，之後不必發版就能再調。
     * 讀取端在 core-data 的 `ReviewPreferencesImpl`（門檻在會話當下判），規則在 `ReviewPromptRules`。
     */
    const val REVIEW_STREAM_MINUTES = "review_stream_minutes"
    const val REVIEW_STREAM_MINUTES_DEFAULT = 5L
    const val REVIEW_CONTROLLER_SESSIONS = "review_controller_sessions"
    const val REVIEW_CONTROLLER_SESSIONS_DEFAULT = 2L

    /**
     * Online ID 查詢這條登入路徑的開關（27 A2）。查詢靠的第三方服務 2026-11 整個掛掉
     * （一律回 500），所以**預設關**：關閉時精靈與帳號管理頁都不畫 Online ID 這張卡。
     * 服務恢復並自己測過後在 Firebase 後台打開即可。讀取端是 feature-hosts 的
     * `onlineIdLookupEnabled()`（`WizardViewModel`、`AccountsViewModel` 建狀態時呼叫；TV 配對頁共用）。
     */
    const val ONLINE_ID_LOOKUP_ENABLED = "online_id_lookup_enabled"
    const val ONLINE_ID_LOOKUP_ENABLED_DEFAULT = false

    /**
     * 首次進入首頁的導流問卷（21 §2）：同開發者的 Gamepad Pro 與 JoyLink。
     * 讀取端在 app 模組的 `CrossPromo`。`enabled` 是總開關；兩個包名可遠端換目標；
     * `max_show` 是一生曝光上限（沒作答就關掉 app 的人下次還會再看到，滿了就不再問）。
     */
    const val CROSS_PROMO_ENABLED = "cross_promo_enabled"
    const val CROSS_PROMO_ENABLED_DEFAULT = true
    const val CROSS_PROMO_PACKAGE_GAMEPAD = "cross_promo_package_gamepad"
    const val CROSS_PROMO_PACKAGE_JOYLINK = "cross_promo_package_joylink"
    const val CROSS_PROMO_MAX_SHOW = "cross_promo_max_show"
    const val CROSS_PROMO_MAX_SHOW_DEFAULT = 2L

    /**
     * AI 副駕駛（docs/23/06 §3.10）。`enabled` 是總開關（隱私或服務商出事時遠端關入口）；
     * `models` 是四家的預設模型名（JSON，改名不發版）；`prices` 是每次提問的估價（JSON，
     * 模型名 → 美元微單位），只給設定頁算本月費用用，不精確。讀取端都在 core-copilot。
     *
     * DeepSeek 用官方模型名 `deepseek-flash`（= DeepSeek-V4.1-Flash，支援看圖，思考模式預設開、
     * 強度 high）；估價 400 微單位取的是峰谷中間值（峰 $0.3／谷 $0.15 每百萬輸入 token）。
     */
    const val COPILOT_ENABLED = "copilot_enabled"
    const val COPILOT_ENABLED_DEFAULT = true
    const val COPILOT_MODELS = "copilot_models"
    const val COPILOT_MODELS_DEFAULT =
        """{"anthropic":"claude-sonnet-5-5","google":"gemini-2.5-flash","deepseek":"deepseek-flash","openai":""}"""
    const val COPILOT_PRICES = "copilot_prices"
    const val COPILOT_PRICES_DEFAULT =
        """{"claude-sonnet-5-5":4500,"claude-haiku-4-5":2300,"gemini-2.5-flash":800,"deepseek-flash":400}"""

    /**
     * 攻略搜尋（docs/23/08 §3.7）。`guide_enabled` 獨立於 `copilot_enabled`：出事時可以只關攻略、
     * 問畫面照常；`guide_prices` 是每份攻略的估價（JSON，服務商 id → 美元微單位，含搜尋費與 token），
     * 只給設定頁估本月費用。Anthropic 與 OpenAI 搜尋 10 美元／1000 次、一份約 5 到 8 次加 token；
     * Google 多數落在免費額度內；DeepSeek 沒有搜尋費、只算 token。
     */
    const val COPILOT_GUIDE_ENABLED = "copilot_guide_enabled"
    const val COPILOT_GUIDE_ENABLED_DEFAULT = true
    const val COPILOT_GUIDE_PRICES = "copilot_guide_prices"
    const val COPILOT_GUIDE_PRICES_DEFAULT =
        """{"anthropic":100000,"google":5000,"deepseek":8000,"openai":100000}"""

    /**
     * 直播助手的平台目錄（docs/28 §6.3）：JSON 陣列，格式同 core-live 的 `assets/live_platforms.json`。
     * 非空且解析成功時整份覆蓋內建目錄；空字串（預設）或解析失敗都用內建。平台改位址、改門檻、
     * 新增平台時在後台改這個值，不用發版。遠端的教學連結只收內建目錄出現過的主機（白名單）。
     * 讀取端是 core-live 的 `AssetPlatformCatalog`。
     */
    const val LIVE_PLATFORM_CATALOG = "live_platform_catalog"
    const val LIVE_PLATFORM_CATALOG_DEFAULT = ""

    /**
     * 直播聊天室（docs/28 L7、§10）。`live_chat_enabled` 是總開關（預設開）：出事時（UGC 政策、平台 API 異常）
     * 遠端關掉，聊天室總管什麼都不連、所有平台顯示不支援，推流不受影響。`live_youtube_chat_enabled` 預設關：
     * YouTube 聊天輪詢一場直播就可能吃光每天 10,000 單位的配額，配額批下來才打開。讀取端是 core-live 的
     * `LiveChatHubImpl`、`DefaultChatClientFactory`（每次開播讀一次）。
     */
    const val LIVE_CHAT_ENABLED = "live_chat_enabled"
    const val LIVE_CHAT_ENABLED_DEFAULT = true
    const val LIVE_YOUTUBE_CHAT_ENABLED = "live_youtube_chat_enabled"
    const val LIVE_YOUTUBE_CHAT_ENABLED_DEFAULT = false

    /**
     * 一鍵登入開播的 client id（docs/28 §6.2）。client id 不是秘密，但要能不發版就換，所以放遠端。
     * **預設空字串**：空的時候該平台的一鍵登入入口不出現，畫面退回貼金鑰。
     * - Twitch：開發者後台建的公開（Public）客戶端 id，Device Code Flow 用。
     * - YouTube：Cloud Console 的 Android OAuth client id。GIS 實際上用套件名＋簽章認 client、程式碼不送這個值，
     *   它在這裡是總開關（OAuth 驗證過了才填），並當作聊天室憑證的 clientId。
     * 讀取端是 core-live 的 `TwitchConnector`／`YouTubeConnector`（每次判斷都重讀）。
     */
    const val LIVE_TWITCH_CLIENT_ID = "live_twitch_client_id"
    const val LIVE_TWITCH_CLIENT_ID_DEFAULT = ""
    const val LIVE_YOUTUBE_CLIENT_ID = "live_youtube_client_id"
    const val LIVE_YOUTUBE_CLIENT_ID_DEFAULT = ""

    /**
     * 熄屏與背景直播（docs/28 §7.8、L9）的遠端總開關。**預設關**：前景服務要過 Play Console 的
     * 前景服務宣告（逐類型說明加示範影片），審過之前不開（docs/28 §12.2）。關著時不起服務、不建通知頻道、
     * 不要通知權限，直播照第一版跟著串流頁走。使用者那一側還有自己的開關，兩個都開才生效。
     * 讀取端是 app 的 `LiveBackgroundCoordinator`（每次回到前景重讀）。
     */
    const val LIVE_BACKGROUND_ENABLED = "live_background_enabled"
    const val LIVE_BACKGROUND_ENABLED_DEFAULT = false

    /**
     * 直播進階功能開始收費的時刻（epoch 秒，docs/28 §9.7）。0＝沒設，沒設時進階四項人人免費。
     *
     * **預設值是 2026-11-18 12:18:10 UTC**（使用者 2026-11-18 定：進階功能預設就收費，不再等上線後才從後台設）。
     * 在那之前就裝了的人是早期用戶；Firebase 後台有填這個 key 時以後台的值為準。
     *
     * 有設時，第一次安裝不早於它的人，同播、直式、疊層、精彩回放才收費（core-session 的
     * `LivePricingRules.advancedPaid`）；在那之前裝的人是早期用戶，一直免費。比的是安裝時間，改時鐘沒用。
     * **只能設一次，要改只能往後改**：往前改等於把已經免費用著的人改成收費。
     * 整次啟動只讀一次（core-session 的 `LivePricing`），讀取端是 app 的 `RemotePadApplication`。
     */
    const val LIVE_PAID_SINCE = "live_paid_since"
    const val LIVE_PAID_SINCE_DEFAULT = 1_795_004_290L

    /**
     * 關直播浮水印要不要收費（docs/28 §9.7）。**預設開**，跟 [LIVE_PAID_SINCE] 無關：開著時沒買的人
     * （含早期用戶、試用場）浮水印一定要畫；關著時人人都能自己關。
     * 整次啟動只讀一次（core-session 的 `LivePricing`），讀取端是 app 的 `RemotePadApplication`。
     */
    const val LIVE_WATERMARK_PAID = "live_watermark_paid"
    const val LIVE_WATERMARK_PAID_DEFAULT = true

    /**
     * 每個安裝的直播試用場數（docs/28 §9.2）：前幾場直播整場能用進階四項，滿 5 分鐘才扣一場。
     * 只對進階四項收費的人（[LIVE_PAID_SINCE]）有意義，也不包含關浮水印。
     * 讀取端是 core-live 的 `DefaultLiveEntitlements`（每次啟動讀一次）。
     */
    const val LIVE_TRIAL_STREAMS = "live_trial_streams"
    const val LIVE_TRIAL_STREAMS_DEFAULT = 3L

    // 2026-09-14 刪：`rp_version_ps5`／`rp_version_ps4`（醫生沒有對應的版本檢查項，RP-Version
    // 目前完全由 native 的 chiaki_rp_version_string 決定，下發也讀不到）。零讀取端的 key 留著
    // 只會讓下一次盤點以為它們有作用（09 §1 死碼表）。要用時連同讀取端一起加回來，並回寫 04 §4.6。
    // `review_prompt_enabled` 同日刪除後，已隨好評引導的讀取端一起加回（M3 批次 4）。
}
