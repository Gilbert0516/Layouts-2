package com.dylan.remotepad.core.data.prefs

import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey

/**
 * `settings` DataStore 的所有 key。
 *
 * key 字串一旦上線就不能改名（改了等於使用者設定歸零）。
 */
internal object PreferenceKeys {

    // UI（05 §11.2）
    val UI_THEME = stringPreferencesKey("ui_theme")

    // 串流畫質（01 §4.3）
    val STREAM_RESOLUTION = stringPreferencesKey("stream_resolution")
    val STREAM_FPS = stringPreferencesKey("stream_fps")
    val STREAM_CODEC = stringPreferencesKey("stream_codec")
    val STREAM_BITRATE = stringPreferencesKey("stream_bitrate")
    val STREAM_SCALING = stringPreferencesKey("stream_scaling")
    // 已停用寫入（19 A1）：真源改為 NETWORK_CELLULAR_AUTO_720P，這個舊 key 只留給相容讀取
    val STREAM_MOBILE_DATA_DOWNGRADE = booleanPreferencesKey("stream_mobile_data_downgrade")
    val STREAM_FSR_ENABLED = booleanPreferencesKey("stream_fsr_enabled")
    val STREAM_FSR_SHARPNESS = floatPreferencesKey("stream_fsr_sharpness")
    val STREAM_PERF_OVERLAY = booleanPreferencesKey("stream_perf_overlay")
    // 效能疊層樣式：精簡一行／詳細（沒有這個 key 時是精簡）
    val STREAM_PERF_OVERLAY_STYLE = stringPreferencesKey("stream_perf_overlay_style")
    val STREAM_DECODER = stringPreferencesKey("stream_decoder")
    // 精簡串流模式（01 §4.3）：只顯示畫面，給外接手柄的使用者
    val STREAM_MINIMAL_MODE = booleanPreferencesKey("stream_minimal_mode")
    // 離開 app 時縮成小窗（01 §4.3，Pro）：偏好本身不分免費或 Pro，生效與否由串流頁看 Pro 狀態
    val STREAM_PIP_ON_LEAVE = booleanPreferencesKey("stream_pip_on_leave")
    // 串流版面：自動／疊加／分割（01 §4.7）
    val STREAM_LAYOUT_MODE = stringPreferencesKey("stream_layout_mode")

    /** 外接顯示的首次提示卡是不是已經看過（13 §5.1）。 */
    val STREAM_EXTERNAL_HINT_SEEN = booleanPreferencesKey("stream_external_hint_seen")

    // 輸入（01 §4.2）：虛擬手柄三態顯示與透明度，控制器頁與串流頁共用
    val INPUT_PAD_VISIBILITY = stringPreferencesKey("input_pad_visibility")
    val INPUT_PAD_ALPHA = floatPreferencesKey("input_pad_alpha")

    /** 接上實體手柄時的「要不要同時顯示虛擬手柄」提示已經顯示過（一-1）。 */
    val INPUT_PAD_COEXIST_HINT_SEEN = booleanPreferencesKey("input_pad_coexist_hint_seen")

    /**
     * 按鍵背後的黑色遮罩濃度（四-6）。
     *
     * 與 [INPUT_PAD_ALPHA] 是兩回事：手柄自己的透明度調到 1.0 也只是「鍵更實」，
     * 亮色遊戲畫面上還是分不出邊界；要提高對比得在按鍵與畫面之間墊一層可調的暗底。
     */
    val INPUT_PAD_SCRIM = floatPreferencesKey("input_pad_scrim")

    /**
     * 串流頁選的手柄佈局檔位：精簡或標準（15 §2.5）。
     *
     * 沒有這個 key 代表使用者從來沒表態過，串流頁才會套「精簡」這個新預設；
     * 表過態的人不管選的是哪一檔都照他的選擇，不會因為改版被換掉鍵位。
     */
    val INPUT_STREAM_PAD_PRESET = stringPreferencesKey("input_stream_pad_preset")

    /**
     * 串流頁檔位選「自訂」時用哪一份使用者佈局（19 B2a）。
     *
     * 只在 [INPUT_STREAM_PAD_PRESET] 是 custom 時有意義；指向的佈局被刪掉時串流頁退回精簡，
     * 這個 key 不主動清，免得使用者復原或匯入同 id 的佈局後還要重選。
     */
    val INPUT_STREAM_CUSTOM_LAYOUT_ID = stringPreferencesKey("input_stream_custom_layout_id")

    /** 手柄模式的按鍵震動等級（19 A5）；動作感應刻意不記，每次連線預設關。 */
    val INPUT_BUTTON_HAPTIC_STRENGTH = intPreferencesKey("input_button_haptic_strength")

    // 網路（01 §4.4）
    val NETWORK_REMOTE_MODE = stringPreferencesKey("network_remote_mode")
    val NETWORK_MANUAL_ADDRESS = stringPreferencesKey("network_manual_address")

    // 遠端連線（07 §8）：duid 與打洞、行動數據提示相關的旗標
    // DUID 只在第一次登入前產生一次，之後跟著 app 生命週期走（改了等於換一台裝置）
    val NETWORK_DEVICE_DUID = stringPreferencesKey("network_device_duid")
    // 埠猜測預設關（07 §16 決策 4），由 NAT 探測或首次失敗後自動打開
    val NETWORK_PORT_GUESSING = booleanPreferencesKey("network_port_guessing")
    // 已停用（19 A1）：遠端連線頁的行動數據首次彈窗拿掉了，沒有人再讀寫；常數留著免得日後重用同名 key
    val NETWORK_CELLULAR_WARNED = booleanPreferencesKey("network_cellular_warned")
    val NETWORK_CELLULAR_AUTO_720P = booleanPreferencesKey("network_cellular_auto_720p")
    // 在區網內按遠端連線時改走本地串流；預設開，關掉才一律走 PSN
    val NETWORK_REMOTE_PREFER_LOCAL = booleanPreferencesKey("network_remote_prefer_local")
    // debug 包限定：本地區網連線要不要繞過 VPN，把原生 UDP 綁回 Wi-Fi／乙太網路（預設關）
    val NETWORK_DEBUG_LOCAL_LAN_BYPASS = booleanPreferencesKey("network_debug_local_lan_bypass")

    /**
     * 埠轉發頁上一次成功映射的主機與時間（10 §2 P1-4）。
     *
     * 記在本機而不是每次重探路由器：UPnP 的租期是 24 小時，重開 app 之後路由器上到底
     * 還有沒有我們加的映射，只靠當下的 `entries`（那是「這一次動作的結果」）看不出來，
     * 於是「移除映射」按鈕會在重開頁面後消失，使用者留下一組自己再也刪不掉的洞。
     * 兩個 key 分開存而不是塞一個 JSON：DataStore 的既有風格就是一欄一個純量。
     */
    val NETWORK_PORT_FORWARD_HOST_ID = stringPreferencesKey("network_port_forward_host_id")
    val NETWORK_PORT_FORWARD_MAPPED_AT = longPreferencesKey("network_port_forward_mapped_at")

    /**
     * PSN 連線代理（設定 → 網路）。模式與手動代理的三個欄位分開存，同 [NETWORK_PORT_FORWARD_HOST_ID]
     * 的理由：DataStore 的既有風格是一欄一個純量。切回「自動」時不清手動欄位，免得使用者切來切去要重填。
     */
    val NETWORK_PSN_PROXY_MODE = stringPreferencesKey("network_psn_proxy_mode")
    val NETWORK_PSN_PROXY_TYPE = stringPreferencesKey("network_psn_proxy_type")
    val NETWORK_PSN_PROXY_HOST = stringPreferencesKey("network_psn_proxy_host")
    val NETWORK_PSN_PROXY_PORT = intPreferencesKey("network_psn_proxy_port")

    // 隱私（01 §4.8）
    val PRIVACY_ANALYTICS_ENABLED = booleanPreferencesKey("privacy_analytics_enabled")

    // Pro 快取與遠端配置鏡像（02 §9、04 §4.6）
    val PRO_CACHED = booleanPreferencesKey("pro_cached")
    val FREE_STREAM_MAX_PROFILE = stringPreferencesKey("free_stream_max_profile")

    // 支援體系（01 §4.9）：反饋信引用的最近一次連線醫生摘要
    val LAST_DOCTOR_SUMMARY = stringPreferencesKey("last_doctor_summary")

    // 裝置能力（17 D4）：軟提示不硬鎖，所以要記住「講過了」這件事
    /** 首頁的裝置能力警示條已被關掉；一生只出現一次，關了就不再顯示。 */
    val DEVICE_WARNING_DISMISSED = booleanPreferencesKey("device_warning_dismissed")

    /** `device_tier` 事件已上報過；每次安裝只報一次，換機重裝才重新報。 */
    val DEVICE_TIER_REPORTED = booleanPreferencesKey("device_tier_reported")

    /** 主機因遠端遊玩沒開而拒絕連線的時間（二-12 回歸），一台主機一個 key。 */
    fun remotePlayRefusedAt(hostId: String) = longPreferencesKey("remote_play_refused_at_$hostId")

    // 精靈與快速連線（01 §4.1、01 §4.6）
    val ONBOARDING_COMPLETED = booleanPreferencesKey("onboarding_completed")
    val ONBOARDING_LAST_MODE = stringPreferencesKey("onboarding_last_mode")
    val ONBOARDING_LAST_HOST_ID = stringPreferencesKey("onboarding_last_host_id")

    // 好評引導（01 §4.9）：五個事實，判定規則在 core-data 的 ReviewPromptRules
    val REVIEW_CONTROLLER_SESSIONS = intPreferencesKey("review_controller_sessions")
    val REVIEW_ELIGIBLE_PROCESS = stringPreferencesKey("review_eligible_process")
    val REVIEW_ELIGIBLE_SOURCE = stringPreferencesKey("review_eligible_source")
    val REVIEW_PROMPT_COUNT = intPreferencesKey("review_prompt_count")
    val REVIEW_PROMPT_AT = longPreferencesKey("review_prompt_at")

    // AI 副駕駛（docs/23/06 §3.6）。key 密文是 SecretStore 的 Sealed（cipher 與 iv 各一欄，base64）
    val COPILOT_ENABLED = booleanPreferencesKey("copilot_enabled")
    val COPILOT_PROVIDER = stringPreferencesKey("copilot_provider")
    fun copilotKeyCipher(provider: String) = stringPreferencesKey("copilot_key_cipher_$provider")
    fun copilotKeyIv(provider: String) = stringPreferencesKey("copilot_key_iv_$provider")
    fun copilotModel(provider: String) = stringPreferencesKey("copilot_model_$provider")
    /** 只有 OpenAI 相容端點用；其餘兩家的 base URL 固定在程式碼裡。 */
    val COPILOT_BASE_URL = stringPreferencesKey("copilot_base_url")
    val COPILOT_LONG_PRESS = booleanPreferencesKey("copilot_long_press")
    val COPILOT_TTS = booleanPreferencesKey("copilot_tts")
    /** 語音指令的自訂綁定與同義詞（JSON），空字串表示全用預設。 */
    val COPILOT_VOICE_BINDINGS = stringPreferencesKey("copilot_voice_bindings")
    /** 首次存 key 時的一次性隱私說明已看過。 */
    val COPILOT_PRIVACY_ACK = booleanPreferencesKey("copilot_privacy_ack")
    // 本機用量：換月歸零；費用是估算值（美元微單位）
    val COPILOT_USAGE_MONTH = stringPreferencesKey("copilot_usage_month")
    val COPILOT_USAGE_COUNT = intPreferencesKey("copilot_usage_count")
    val COPILOT_USAGE_COST_MICROS = longPreferencesKey("copilot_usage_cost_micros")
    /** 本月攻略搜尋次數（服務商回報的實際搜尋數加總），與上面兩欄同月份歸零。 */
    val COPILOT_USAGE_SEARCHES = intPreferencesKey("copilot_usage_searches")
    // 攻略搜尋（docs/23/08 §3.7）：深度 low／medium／high；來源語言要不要加英文
    val COPILOT_GUIDE_DEPTH = stringPreferencesKey("copilot_guide_depth")
    val COPILOT_GUIDE_ENGLISH = booleanPreferencesKey("copilot_guide_english")
}

/** DataStore 檔名。 */
internal const val SETTINGS_DATA_STORE_NAME = "settings"
