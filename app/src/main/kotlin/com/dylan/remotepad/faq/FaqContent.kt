package com.dylan.remotepad.faq

import androidx.annotation.StringRes
import com.dylan.remotepad.R
import com.dylan.remotepad.core.session.AppEdition
import com.dylan.remotepad.feature.controller.ControllerRoutes
import com.dylan.remotepad.feature.doctor.DoctorRoutes
import com.dylan.remotepad.feature.hosts.HostsRoutes
import com.dylan.remotepad.feature.live.LiveRoutes
import com.dylan.remotepad.navigation.Routes

/**
 * FAQ 的內容清單：分區、題目、以及題目底下那顆「直接去做」的按鈕。
 *
 * 資料與畫面拆開放：寫文案的只動 strings，排順序或加題目的只動這個檔，
 * [FaqScreen] 對內容一無所知，只負責把它畫出來。
 *
 * 每則問答的兩條字串一律直接寫 `R.string.faq_q_*` / `faq_a_*`，**不要**在執行期由 id
 * 拼名字反查（`getIdentifier`）：那種寫法會被 R8 的資源縮減當成沒人引用而砍掉
 * （本專案 release 已開 `shrinkResources`，04 §5.7），而且少一條字串要等到使用者
 * 展開那一題才崩。寫死的代價是重複，換來的是編譯期就攔下。
 */

/**
 * 一則答案底下可以接的行動。
 *
 * FAQ 最沒用的形態是「告訴你去哪裡開某個開關」，然後讓人自己退出去翻設定頁；
 * 既然答案已經知道目的地，就直接給一顆按鈕過去。
 *
 * 本檔只描述「要做什麼」，怎麼做由 `AppNavHost` 決定，所以這裡不 import Navigation。
 * **沒有 Paywall 分支**：04 §5.5 規定付費點只有四個，FAQ 不新增；Pro 相關題目一律導到
 * 設定頁（那裡本來就有 Pro 入口），由使用者自己決定要不要點進去。
 *
 * @param labelRes 按鈕文字。盡量沿用宿主既有的動作字串（`settings_row_*`、`home_empty_action`），
 *   不為 FAQ 另造一批同義的 key——同一個動作在 App 裡到處叫不同名字更難懂
 */
sealed class FaqAction(@StringRes val labelRes: Int) {

    /** 跳到 App 內某個頁面（NavHost 路由字串）。 */
    class Navigate(@StringRes labelRes: Int, val route: String) : FaqAction(labelRes)

    /** 寄反饋信（信首的環境資訊由 `SupportDiagnostics` 附上）。 */
    class Email(@StringRes labelRes: Int) : FaqAction(labelRes)

    /** 開外部連結。本階段沒有題目用到，留著給之後的官方說明頁。 */
    class Url(@StringRes labelRes: Int, val url: String) : FaqAction(labelRes)
}

/**
 * 一則問答。
 *
 * @param id 埋點 `faq_expand` 的參數值，同時是兩條字串資源名的後綴。
 *   **上線後不要改**：改一次等於把這一題累積的展開次數切成兩條互不相干的資料
 * @param action 答案底下的行動按鈕；只是說明、沒有明確去處的題目傳 null
 */
class FaqEntry(
    val id: String,
    @StringRes val questionRes: Int,
    @StringRes val answerRes: Int,
    val action: FaqAction? = null,
)

/** 一個分區：一條分區標題加底下一整組問答列。 */
class FaqSection(@StringRes val titleRes: Int, val entries: List<FaqEntry>)

/**
 * FAQ 換說法要的直播收費狀態（docs/28 §9.7），由 `FaqViewModel` 進頁時取一次；整次啟動不變，停留期間不會翻面。
 * 付費下載版一律當 [None]（[FaqContent.sections] 自己會擋）。
 *
 * @param advanced 進階四項在收：新用戶（`ProAccess.sellsLiveAdvanced`）。有試用那題、「Pro 多了什麼」列進階功能
 * @param watermark 關浮水印在收（`live_watermark_paid`）。浮水印那題換成「要 Pro 才能關」的答案
 * @param earlyAccess 時間戳有設、這支手機是在那之前裝的（`ProAccess.liveEarlyAccess`）：多放一題說明為什麼不用買
 */
data class FaqLiveOffer(
    val advanced: Boolean,
    val watermark: Boolean,
    val earlyAccess: Boolean = false,
) {
    /** 有任何東西在賣：免費版的購買區放不放看這個。 */
    val anything: Boolean get() = advanced || watermark

    companion object {
        /** 什麼都不賣（付費下載版，或兩個開關都關）。 */
        val None: FaqLiveOffer = FaqLiveOffer(advanced = false, watermark = false)
    }
}

/**
 * 全部 FAQ 內容（01 §4.9）。
 *
 * 分區順序照使用者遇到問題的先後排：不懂三種玩法 → 連不上 → 設定與登入卡住 → 直播 → 串流畫面不對 → 手柄 → AI 副駕駛 → 付費 → 其他；
 * 區內由高頻往低頻走，讓九成的人第一屏就找到答案。2026-09-17 對照程式碼整體回歸（docs/08 §八）。
 * 直播排第四（2026-11-16 從手柄後面往前提）：它是現在主推的功能，頂部分類列第一屏就要看得到；
 * 但還是排在連線與登入後面，連不上主機的人什麼都做不了，那兩區得先被看到。
 *
 * 題庫依版本身分與「賣什麼」分岔（17 §4.3、17 D10、docs/28 §9.7）：入口是 [sections]。付費下載版換掉整個購買區
 * （沒有內購，題目變成「是不是訂閱」「限免裝的會不會被鎖」「換機怎麼裝」）；免費版沒東西在賣時整區不放。
 *
 * **[FaqLiveOffer] 只管直播分區與購買區**：購買區要不要出現、裡面「Pro 多了什麼」講哪一版，
 * 直播分區的浮水印、試用、早期用戶三題怎麼放（docs/28 L10、§9.7）。
 * 既有功能（畫質、外網、子母畫面、外接顯示、TV）17 D10 起全部免費，而且 docs/28 §9.1 規定不回收，
 * 所以它們的答案一律用不提 Pro 的 `_paid` 版（名字是 17 §4.3 付費下載版留下來的，兩版文案相同就共用，
 * 不為改名重翻 19 語）。以前那個「有在賣就換回講 Pro 的原文」的切換已拿掉：直播 Pro 一開賣，
 * 它會讓這些題目回頭說「要買 Pro」，跟付費牆上「既有功能本來就免費」矛盾。
 */
object FaqContent {

    private val Modes = FaqSection(
        titleRes = R.string.faq_section_modes,
        entries = listOf(
            // 2026-09-17 新增（docs/08 §八）：首頁主機卡三段切換（16 §6.3）之後，使用者最先卡住的是「這三個差在哪」。
            // extra_controller 依真機結論寫死「手機是取代手柄、不能和接在主機上的手柄並存」（08 一-1）。
            FaqEntry(
                id = "home_card_modes",
                questionRes = R.string.faq_q_home_card_modes,
                answerRes = R.string.faq_a_home_card_modes_paid,
            ),
            FaqEntry(
                id = "pad_mode_what",
                questionRes = R.string.faq_q_pad_mode_what,
                answerRes = R.string.faq_a_pad_mode_what,
            ),
            FaqEntry(
                id = "extra_controller",
                questionRes = R.string.faq_q_extra_controller,
                answerRes = R.string.faq_a_extra_controller,
            ),
            FaqEntry(
                id = "stream_switched_to_remote",
                questionRes = R.string.faq_q_stream_switched_to_remote,
                answerRes = R.string.faq_a_stream_switched_to_remote,
                action = FaqAction.Navigate(R.string.settings_row_doctor, DoctorRoutes.doctor()),
            ),
            FaqEntry(
                id = "remote_goes_local",
                questionRes = R.string.faq_q_remote_goes_local,
                answerRes = R.string.faq_a_remote_goes_local_paid,
                action = FaqAction.Navigate(R.string.faq_action_settings, Routes.SETTINGS),
            ),
        ),
    )

    private val Connection = FaqSection(
        titleRes = R.string.faq_section_connection,
        entries = listOf(
            FaqEntry(
                id = "no_console_found",
                questionRes = R.string.faq_q_no_console_found,
                answerRes = R.string.faq_a_no_console_found,
                action = FaqAction.Navigate(R.string.home_empty_action, HostsRoutes.setupHost()),
            ),
            FaqEntry(
                id = "same_network_but_not",
                questionRes = R.string.faq_q_same_network_but_not,
                answerRes = R.string.faq_a_same_network_but_not,
                action = FaqAction.Navigate(R.string.settings_row_doctor, DoctorRoutes.doctor()),
            ),
            // 首頁卡片沒有喚醒鈕了，手動喚醒最短的路是主機管理頁
            FaqEntry(
                id = "wake_from_rest",
                questionRes = R.string.faq_q_wake_from_rest,
                answerRes = R.string.faq_a_wake_from_rest,
                action = FaqAction.Navigate(R.string.settings_row_hosts, HostsRoutes.HOSTS),
            ),
            FaqEntry(
                id = "console_in_use",
                questionRes = R.string.faq_q_console_in_use,
                answerRes = R.string.faq_a_console_in_use,
            ),
            FaqEntry(
                id = "busy_wait_on_switch",
                questionRes = R.string.faq_q_busy_wait_on_switch,
                answerRes = R.string.faq_a_busy_wait_on_switch,
            ),
            FaqEntry(
                id = "remote_play_off",
                questionRes = R.string.faq_q_remote_play_off,
                answerRes = R.string.faq_a_remote_play_off,
                action = FaqAction.Navigate(R.string.settings_row_doctor, DoctorRoutes.doctor()),
            ),
            FaqEntry(
                id = "reconnect_three",
                questionRes = R.string.faq_q_reconnect_three,
                answerRes = R.string.faq_a_reconnect_three,
                action = FaqAction.Navigate(R.string.settings_row_doctor, DoctorRoutes.doctor()),
            ),
            FaqEntry(
                id = "doctor_what",
                questionRes = R.string.faq_q_doctor_what,
                answerRes = R.string.faq_a_doctor_what,
                action = FaqAction.Navigate(R.string.settings_row_doctor, DoctorRoutes.doctor()),
            ),
            // 遠端連線前置是主機對應；按鈕只到對應頁，不經過付費牆（04 §5.5）
            FaqEntry(
                id = "away_from_home",
                questionRes = R.string.faq_q_away_from_home,
                answerRes = R.string.faq_a_away_from_home_paid,
                action = FaqAction.Navigate(R.string.settings_row_remote, HostsRoutes.psnMatch()),
            ),
            FaqEntry(
                id = "remote_needs_match",
                questionRes = R.string.faq_q_remote_needs_match,
                answerRes = R.string.faq_a_remote_needs_match,
                action = FaqAction.Navigate(R.string.settings_row_remote, HostsRoutes.psnMatch()),
            ),
            FaqEntry(
                id = "remote_failed",
                questionRes = R.string.faq_q_remote_failed,
                answerRes = R.string.faq_a_remote_failed,
                action = FaqAction.Navigate(R.string.settings_row_doctor, DoctorRoutes.doctor()),
            ),
            // 大陸等 PSN 不穩的地區：串流要直連、信令可走代理，按鈕到設定頁的「PSN 連線代理」
            FaqEntry(
                id = "psn_proxy_drops",
                questionRes = R.string.faq_q_psn_proxy_drops,
                answerRes = R.string.faq_a_psn_proxy_drops,
                action = FaqAction.Navigate(R.string.faq_action_settings, Routes.SETTINGS),
            ),
            FaqEntry(
                id = "port_forward_when",
                questionRes = R.string.faq_q_port_forward_when,
                answerRes = R.string.faq_a_port_forward_when,
                action = FaqAction.Navigate(R.string.settings_row_port_forward, DoctorRoutes.portForward()),
            ),
            // 主機那一側的 NAT：答案教人看連線醫生的「主機網路」區，按鈕就去醫生
            FaqEntry(
                id = "console_cgnat",
                questionRes = R.string.faq_q_console_cgnat,
                answerRes = R.string.faq_a_console_cgnat,
                action = FaqAction.Navigate(R.string.settings_row_doctor, DoctorRoutes.doctor()),
            ),
            // 路徑 C（07 §5）：主機卡除了廣播也會對上次位址單播（19 A4），透過 VPN 照常點「開始串流」就行
            FaqEntry(
                id = "away_vpn",
                questionRes = R.string.faq_q_away_vpn,
                answerRes = R.string.faq_a_away_vpn,
                action = FaqAction.Navigate(R.string.settings_row_doctor, DoctorRoutes.doctor()),
            ),
            FaqEntry(
                id = "multiple_hosts",
                questionRes = R.string.faq_q_multiple_hosts,
                answerRes = R.string.faq_a_multiple_hosts,
                action = FaqAction.Navigate(R.string.settings_row_hosts, HostsRoutes.HOSTS),
            ),
            FaqEntry(
                id = "restore_lost_keys",
                questionRes = R.string.faq_q_restore_lost_keys,
                answerRes = R.string.faq_a_restore_lost_keys,
                action = FaqAction.Navigate(R.string.settings_row_hosts, HostsRoutes.HOSTS),
            ),
        ),
    )

    private val Login = FaqSection(
        titleRes = R.string.faq_section_login,
        entries = listOf(
            FaqEntry(
                id = "account_id_why",
                questionRes = R.string.faq_q_account_id_why,
                answerRes = R.string.faq_a_account_id_why,
                action = FaqAction.Navigate(R.string.settings_row_accounts, HostsRoutes.ACCOUNTS),
            ),
            FaqEntry(
                id = "login_paths",
                questionRes = R.string.faq_q_login_paths,
                answerRes = R.string.faq_a_login_paths,
                action = FaqAction.Navigate(R.string.settings_row_accounts, HostsRoutes.ACCOUNTS),
            ),
            FaqEntry(
                id = "passkey_login",
                questionRes = R.string.faq_q_passkey_login,
                answerRes = R.string.faq_a_passkey_login,
                action = FaqAction.Navigate(R.string.settings_row_accounts, HostsRoutes.ACCOUNTS),
            ),
            FaqEntry(
                id = "browser_paste",
                questionRes = R.string.faq_q_browser_paste,
                answerRes = R.string.faq_a_browser_paste,
                action = FaqAction.Navigate(R.string.settings_row_accounts, HostsRoutes.ACCOUNTS),
            ),
            FaqEntry(
                id = "embedded_login_blank",
                questionRes = R.string.faq_q_embedded_login_blank,
                answerRes = R.string.faq_a_embedded_login_blank,
                action = FaqAction.Navigate(R.string.settings_row_accounts, HostsRoutes.ACCOUNTS),
            ),
            FaqEntry(
                id = "sign_in_code_expired",
                questionRes = R.string.faq_q_sign_in_code_expired,
                answerRes = R.string.faq_a_sign_in_code_expired,
                action = FaqAction.Navigate(R.string.settings_row_accounts, HostsRoutes.ACCOUNTS),
            ),
            FaqEntry(
                id = "local_setup_limits",
                questionRes = R.string.faq_q_local_setup_limits,
                answerRes = R.string.faq_a_local_setup_limits,
                action = FaqAction.Navigate(R.string.settings_row_accounts, HostsRoutes.ACCOUNTS),
            ),
            FaqEntry(
                id = "account_relogin",
                questionRes = R.string.faq_q_account_relogin,
                answerRes = R.string.faq_a_account_relogin,
                action = FaqAction.Navigate(R.string.settings_row_accounts, HostsRoutes.ACCOUNTS),
            ),
            FaqEntry(
                id = "pin_vs_no_pin",
                questionRes = R.string.faq_q_pin_vs_no_pin,
                answerRes = R.string.faq_a_pin_vs_no_pin,
                action = FaqAction.Navigate(R.string.home_empty_action, HostsRoutes.setupHost()),
            ),
            FaqEntry(
                id = "pair_failed",
                questionRes = R.string.faq_q_pair_failed,
                answerRes = R.string.faq_a_pair_failed,
                action = FaqAction.Navigate(R.string.home_empty_action, HostsRoutes.setupHost()),
            ),
            FaqEntry(
                id = "no_pin_failed",
                questionRes = R.string.faq_q_no_pin_failed,
                answerRes = R.string.faq_a_no_pin_failed,
                action = FaqAction.Navigate(R.string.home_empty_action, HostsRoutes.setupHost()),
            ),
            FaqEntry(
                id = "remove_account",
                questionRes = R.string.faq_q_remove_account,
                answerRes = R.string.faq_a_remove_account,
                action = FaqAction.Navigate(R.string.settings_row_accounts, HostsRoutes.ACCOUNTS),
            ),
            FaqEntry(
                id = "login_privacy",
                questionRes = R.string.faq_q_login_privacy,
                answerRes = R.string.faq_a_login_privacy,
                action = FaqAction.Navigate(R.string.settings_row_privacy, Routes.PRIVACY),
            ),
        ),
    )

    private val Quality = FaqSection(
        titleRes = R.string.faq_section_quality,
        entries = listOf(
            FaqEntry(
                id = "hud_panel_where",
                questionRes = R.string.faq_q_hud_panel_where,
                answerRes = R.string.faq_a_hud_panel_where,
            ),
            // free_720p（「免費層限 720p」）17 D10 起不成立，直播 Pro 開賣也不會讓它成立，整題不再放
            // 04 §5.5：FAQ 不新增付費點。畫質免費（17 D10），答案直接說「在 Settings → Video quality 選」
            FaqEntry(
                id = "pro_quality",
                questionRes = R.string.faq_q_pro_quality,
                answerRes = R.string.faq_a_pro_quality_paid,
                action = FaqAction.Navigate(R.string.settings_row_quality, Routes.QUALITY),
            ),
            FaqEntry(
                id = "change_quality_mid_stream",
                questionRes = R.string.faq_q_change_quality_mid_stream,
                answerRes = R.string.faq_a_change_quality_mid_stream,
                action = FaqAction.Navigate(R.string.settings_row_quality, Routes.QUALITY),
            ),
            // 「畫面比例」列在設定頁本身
            FaqEntry(
                id = "aspect_modes",
                questionRes = R.string.faq_q_aspect_modes,
                answerRes = R.string.faq_a_aspect_modes,
                action = FaqAction.Navigate(R.string.faq_action_settings, Routes.SETTINGS),
            ),
            // 分割版面在串流快捷面板裡，沒有頁面可導
            FaqEntry(
                id = "split_layout",
                questionRes = R.string.faq_q_split_layout,
                answerRes = R.string.faq_a_split_layout,
            ),
            FaqEntry(
                id = "screen_dim",
                questionRes = R.string.faq_q_screen_dim,
                answerRes = R.string.faq_a_screen_dim,
            ),
            FaqEntry(
                id = "stutter",
                questionRes = R.string.faq_q_stutter,
                answerRes = R.string.faq_a_stutter,
                action = FaqAction.Navigate(R.string.settings_row_doctor, DoctorRoutes.doctor()),
            ),
            FaqEntry(
                id = "picture_glitch_fix",
                questionRes = R.string.faq_q_picture_glitch_fix,
                answerRes = R.string.faq_a_picture_glitch_fix,
                action = FaqAction.Navigate(R.string.settings_row_doctor, DoctorRoutes.doctor()),
            ),
            FaqEntry(
                id = "perf_overlay_numbers",
                questionRes = R.string.faq_q_perf_overlay_numbers,
                answerRes = R.string.faq_a_perf_overlay_numbers_paid,
            ),
            FaqEntry(
                id = "hevc_hdr_unavailable",
                questionRes = R.string.faq_q_hevc_hdr_unavailable,
                answerRes = R.string.faq_a_hevc_hdr_unavailable_paid,
                action = FaqAction.Navigate(R.string.settings_row_quality, Routes.QUALITY),
            ),
            // PS4 只送 H.264：Reddit 使用者回報 PS4 Slim 選 HEVC 黑畫面（2026-10-15）
            FaqEntry(
                id = "ps4_hevc",
                questionRes = R.string.faq_q_ps4_hevc,
                answerRes = R.string.faq_a_ps4_hevc,
                action = FaqAction.Navigate(R.string.settings_row_quality, Routes.QUALITY),
            ),
            // 子母畫面曾是 Pro（17 D10 起免費），按鈕導到設定頁：那一列的開關就在設定頁
            FaqEntry(
                id = "pip",
                questionRes = R.string.faq_q_pip,
                answerRes = R.string.faq_a_pip_paid,
                action = FaqAction.Navigate(R.string.faq_action_settings, Routes.SETTINGS),
            ),
            // 設定頁的「行動數據」開關與串流讀同一個值（19 A1），按鈕直接去設定頁
            FaqEntry(
                id = "mobile_data",
                questionRes = R.string.faq_q_mobile_data,
                answerRes = R.string.faq_a_mobile_data,
                action = FaqAction.Navigate(R.string.faq_action_settings, Routes.SETTINGS),
            ),
            // 外接顯示（docs/13）：總述題導設定頁（04 §5.5：FAQ 不新增付費點），「插了沒反應」導連線醫生
            FaqEntry(
                id = "external_display",
                questionRes = R.string.faq_q_external_display,
                answerRes = R.string.faq_a_external_display_paid,
                action = FaqAction.Navigate(R.string.faq_action_settings, Routes.SETTINGS),
            ),
            FaqEntry(
                id = "external_lag",
                questionRes = R.string.faq_q_external_lag,
                answerRes = R.string.faq_a_external_lag,
            ),
            FaqEntry(
                id = "external_not_working",
                questionRes = R.string.faq_q_external_not_working,
                answerRes = R.string.faq_a_external_not_working,
                action = FaqAction.Navigate(R.string.settings_row_doctor, DoctorRoutes.doctor()),
            ),
            FaqEntry(
                id = "external_power",
                questionRes = R.string.faq_q_external_power,
                answerRes = R.string.faq_a_external_power,
            ),
            FaqEntry(
                id = "external_hotel_tv",
                questionRes = R.string.faq_q_external_hotel_tv,
                answerRes = R.string.faq_a_external_hotel_tv,
            ),
            FaqEntry(
                id = "external_hdcp",
                questionRes = R.string.faq_q_external_hdcp,
                answerRes = R.string.faq_a_external_hdcp,
            ),
        ),
    )

    private val Gamepad = FaqSection(
        titleRes = R.string.faq_section_gamepad,
        entries = listOf(
            FaqEntry(
                id = "virtual_pad_layout",
                questionRes = R.string.faq_q_virtual_pad_layout,
                answerRes = R.string.faq_a_virtual_pad_layout,
                action = FaqAction.Navigate(R.string.settings_row_layouts, ControllerRoutes.layouts()),
            ),
            // 快捷面板「版面」的第三個選項「自訂」（19 B2a）
            FaqEntry(
                id = "custom_layout_in_stream",
                questionRes = R.string.faq_q_custom_layout_in_stream,
                answerRes = R.string.faq_a_custom_layout_in_stream,
            ),
            FaqEntry(
                id = "pad_in_stream",
                questionRes = R.string.faq_q_pad_in_stream,
                answerRes = R.string.faq_a_pad_in_stream,
            ),
            FaqEntry(
                id = "stick_dpad_toggle",
                questionRes = R.string.faq_q_stick_dpad_toggle,
                answerRes = R.string.faq_a_stick_dpad_toggle,
            ),
            FaqEntry(
                id = "touchpad_onscreen",
                questionRes = R.string.faq_q_touchpad_onscreen,
                answerRes = R.string.faq_a_touchpad_onscreen,
            ),
            FaqEntry(
                id = "physical_gamepad",
                questionRes = R.string.faq_q_physical_gamepad,
                answerRes = R.string.faq_a_physical_gamepad,
                action = FaqAction.Navigate(R.string.settings_row_gamepads, ControllerRoutes.GAMEPADS),
            ),
            FaqEntry(
                id = "remap_buttons",
                questionRes = R.string.faq_q_remap_buttons,
                answerRes = R.string.faq_a_remap_buttons,
                action = FaqAction.Navigate(R.string.settings_row_gamepads, ControllerRoutes.GAMEPADS),
            ),
            FaqEntry(
                id = "missing_ps_button",
                questionRes = R.string.faq_q_missing_ps_button,
                answerRes = R.string.faq_a_missing_ps_button,
                action = FaqAction.Navigate(R.string.settings_row_gamepads, ControllerRoutes.GAMEPADS),
            ),
            FaqEntry(
                id = "console_controller_phone",
                questionRes = R.string.faq_q_console_controller_phone,
                answerRes = R.string.faq_a_console_controller_phone,
            ),
            FaqEntry(
                id = "vibration",
                questionRes = R.string.faq_q_vibration,
                answerRes = R.string.faq_a_vibration,
            ),
            FaqEntry(
                id = "mic_gyro",
                questionRes = R.string.faq_q_mic_gyro,
                answerRes = R.string.faq_a_mic_gyro,
            ),
            FaqEntry(
                id = "quick_actions",
                questionRes = R.string.faq_q_quick_actions,
                answerRes = R.string.faq_a_quick_actions,
            ),
            FaqEntry(
                id = "remote_layout",
                questionRes = R.string.faq_q_remote_layout,
                answerRes = R.string.faq_a_remote_layout,
            ),
        ),
    )

    /**
     * 直播（docs/28 §4.7、L10）。放在手柄之後、AI 副駕駛與購買區之前：直播模式那題接著手柄的結論講，
     * 講 Pro 的幾題又靠近購買區。
     *
     * 每題答案都對過程式碼（`feature/live` 的畫面用詞、`live_platforms.json`、引擎的 15 秒背景與 3 分鐘
     * 「馬上回來」逾時、`RecordingStorage` 的路徑）。還沒真機驗證的兩題（隊友語音、主機內建直播）用不承諾的說法。
     *
     * 跟 Pro 有關的集中在倒數第二個位置，依 [offer] 放（docs/28 §9.7）：
     * - `live_watermark` 人人都有，答案分兩版：關浮水印在收時講「第一場就有、四個角可選、要 Pro 才能關」，
     *   不收時講「自己就能關」，不提 Pro、也不預告以後收費。兩版都不提試用：早期用戶也會看到這一題。
     * - `live_pro_trial` 只給新用戶（進階四項在收）：試用包含什麼、不含關浮水印、用完會怎樣，
     *   清單指到購買區的「What does Pro add?」不重寫。
     * - `live_early_access` 只給有憑有據的早期用戶：這支手機是收費前裝的，進階功能不用買，重裝算新安裝。
     * 其他題目（鏡頭、直式、同播）在各狀態下文字相同、都不講要不要錢：鎖住的項目畫面上有 PRO 標籤，
     * 由上面幾題與購買區說清楚。
     *
     * 按鈕只放不必先選主機的目的地：目的地管理、畫質頁、連線醫生、設定頁。不放「開始直播」。
     */
    private fun live(offer: FaqLiveOffer) = FaqSection(
        titleRes = R.string.faq_section_live,
        entries = listOfNotNull(
            FaqEntry(
                id = "live_what_needed",
                questionRes = R.string.faq_q_live_what_needed,
                answerRes = R.string.faq_a_live_what_needed,
            ),
            FaqEntry(
                id = "live_platforms",
                questionRes = R.string.faq_q_live_platforms,
                answerRes = R.string.faq_a_live_platforms,
            ),
            // docs/28 §1.2：來源上限 1080p SDR、已經壓過一次，誠實講贏不了擷取卡；HDR 那句對應串流頁的 stream_live_hdr_notice
            FaqEntry(
                id = "live_no_pc_quality",
                questionRes = R.string.faq_q_live_no_pc_quality,
                answerRes = R.string.faq_a_live_no_pc_quality,
                action = FaqAction.Navigate(R.string.settings_row_quality, Routes.QUALITY),
            ),
            // 只寫方案 B（手把接手機）：方案 A 要等真機（docs/28 §7.7、§15.3 #5），結論沿用 extra_controller
            FaqEntry(
                id = "live_capture_mode",
                questionRes = R.string.faq_q_live_capture_mode,
                answerRes = R.string.faq_a_live_capture_mode,
            ),
            // 一鍵登入要後台設了 client id 才出現（TwitchConnector／YouTubeConnector.available），所以寫「may be offered」
            FaqEntry(
                id = "live_stream_key",
                questionRes = R.string.faq_q_live_stream_key,
                answerRes = R.string.faq_a_live_stream_key,
                action = FaqAction.Navigate(R.string.settings_row_live_destinations, LiveRoutes.DESTINATIONS),
            ),
            // PublishError.REJECTED／CLOSED_BY_SERVER 的兩條錯誤文案（live_err_rejected、live_err_closed）
            FaqEntry(
                id = "live_key_rejected",
                questionRes = R.string.faq_q_live_key_rejected,
                answerRes = R.string.faq_a_live_key_rejected,
                action = FaqAction.Navigate(R.string.settings_row_live_destinations, LiveRoutes.DESTINATIONS),
            ),
            // 門檻文字照 strings_live_platforms.xml 的 live_platform_req_*；每場換金鑰的是目錄裡 keyChangesEachStream 的四家
            FaqEntry(
                id = "live_tiktok_key",
                questionRes = R.string.faq_q_live_tiktok_key,
                answerRes = R.string.faq_a_live_tiktok_key,
            ),
            // 隊友語音進不進 Remote Play 的聲音還沒真機驗（docs/28 §15.3 #8）：只講「手機聽得到的就是觀眾聽得到的」，
            // 這句由分路點保證（遊戲聲在本地播放前分出來，docs/28 §7.4）
            FaqEntry(
                id = "live_mic_voice",
                questionRes = R.string.faq_q_live_mic_voice,
                answerRes = R.string.faq_a_live_mic_voice,
            ),
            FaqEntry(
                id = "live_viewers_see",
                questionRes = R.string.faq_q_live_viewers_see,
                answerRes = R.string.faq_a_live_viewers_see,
            ),
            FaqEntry(
                id = "live_camera",
                questionRes = R.string.faq_q_live_camera,
                answerRes = R.string.faq_a_live_camera,
            ),
            FaqEntry(
                id = "live_vertical",
                questionRes = R.string.faq_q_live_vertical,
                answerRes = R.string.faq_a_live_vertical,
            ),
            // 同播與雙格式在開播前檢查那一步的「Also stream to」（live_extra_section，第三輪 UI 剛加，用詞可能再改）
            FaqEntry(
                id = "live_two_platforms",
                questionRes = R.string.faq_q_live_two_platforms,
                answerRes = R.string.faq_a_live_two_platforms,
            ),
            // 直播中不改解析度（docs/28 §15.2），只降碼率與幀率
            FaqEntry(
                id = "live_stutter",
                questionRes = R.string.faq_q_live_stutter,
                answerRes = R.string.faq_a_live_stutter,
                action = FaqAction.Navigate(R.string.settings_row_doctor, DoctorRoutes.doctor()),
            ),
            // 熱降級的順序照 live_verdict_thermal_*（docs/28 §8.2）
            FaqEntry(
                id = "live_phone_hot",
                questionRes = R.string.faq_q_live_phone_hot,
                answerRes = R.string.faq_a_live_phone_hot,
            ),
            // 這一版直播跟著串流頁走（docs/28 §7.8）：熄屏與背景直播的前景服務還沒開放，答案不能寫成有。
            // 15 秒是 LiveEngine.BACKGROUND_TIMEOUT_MS；子母畫面那一列在設定頁，按鈕就去設定頁
            FaqEntry(
                id = "live_screen_off",
                questionRes = R.string.faq_q_live_screen_off,
                answerRes = R.string.faq_a_live_screen_off,
                action = FaqAction.Navigate(R.string.faq_action_settings, Routes.SETTINGS),
            ),
            // 3 分鐘是 LiveEngine.HOST_GONE_TIMEOUT_MS；主動離開才結束是 LiveBridge.leave（docs/28 §15.2）
            FaqEntry(
                id = "live_console_drop",
                questionRes = R.string.faq_q_live_console_drop,
                answerRes = R.string.faq_a_live_console_drop,
            ),
            FaqEntry(
                id = "live_blocked_card",
                questionRes = R.string.faq_q_live_blocked_card,
                answerRes = R.string.faq_a_live_blocked_card,
            ),
            // 路徑照 RecordingStorage：API 29 起開錄就直接寫進 MediaStore 的 Movies/Relaypad（不複製、只有一份），
            // 28 以下寫在 app 專屬的 Movies 目錄（解除安裝時一起刪）
            FaqEntry(
                id = "live_recordings",
                questionRes = R.string.faq_q_live_recordings,
                answerRes = R.string.faq_a_live_recordings,
            ),
            // 預設角落與四角可選照 LiveSettings.watermarkCorner 與場景分頁的 CornerPicker；強制顯示照 EffectiveSettings
            FaqEntry(
                id = "live_watermark",
                questionRes = R.string.faq_q_live_watermark,
                answerRes = if (offer.watermark) R.string.faq_a_live_watermark_pro else R.string.faq_a_live_watermark,
            ),
            // 04 §5.5：FAQ 不新增付費點，按鈕導設定頁（Pro 入口在那裡），跟購買區各題一致。
            // 試用只蓋進階四項（DefaultLiveEntitlements.allows），場數走 Remote Config，答案不寫死
            FaqEntry(
                id = "live_pro_trial",
                questionRes = R.string.faq_q_live_pro_trial,
                answerRes = R.string.faq_a_live_pro_trial,
                action = FaqAction.Navigate(R.string.faq_action_settings, Routes.SETTINGS),
            ).takeIf { offer.advanced },
            // 規則在 LivePricingRules：比的是 PackageManager 的首次安裝時間，只有解除安裝重裝（或換新手機）才重置
            FaqEntry(
                id = "live_early_access",
                questionRes = R.string.faq_q_live_early_access,
                answerRes = R.string.faq_a_live_early_access,
            ).takeIf { offer.earlyAccess },
            // 主機直播與 Remote Play 互斥還沒真機驗（docs/28 §15.3 #9），寫成「usually not」
            FaqEntry(
                id = "live_console_broadcast",
                questionRes = R.string.faq_q_live_console_broadcast,
                answerRes = R.string.faq_a_live_console_broadcast,
            ),
        ),
    )

    /**
     * AI 副駕駛（docs/23/06 §3.11、01 §8）。整區只在 Remote Config `copilot_enabled` 為 true 時出現
     * （由 [sections] 的 `copilotEnabled` 決定）：遠端關掉時設定頁的入口也不見，FAQ 再講它只會讓人找不到。
     *
     * 01 §8 列的「旁觀模式怎麼設」不放：功能還沒做（06 §1）。按鈕只導設定頁與語音指令表，
     * 文字沿用設定頁那一列的字串，不另造同義 key。
     */
    private val Copilot = FaqSection(
        titleRes = R.string.faq_section_copilot,
        entries = listOf(
            FaqEntry(
                id = "copilot_cost",
                questionRes = R.string.faq_q_copilot_cost,
                answerRes = R.string.faq_a_copilot_cost,
                action = FaqAction.Navigate(R.string.copilot_settings_row, Routes.COPILOT),
            ),
            FaqEntry(
                id = "copilot_privacy",
                questionRes = R.string.faq_q_copilot_privacy,
                answerRes = R.string.faq_a_copilot_privacy,
            ),
            // 攻略搜尋（docs/23/08 §3.8）：來源、自填端點沒有搜尋、每份費用
            FaqEntry(
                id = "copilot_guide",
                questionRes = R.string.faq_q_copilot_guide,
                answerRes = R.string.faq_a_copilot_guide,
                action = FaqAction.Navigate(R.string.copilot_settings_row, Routes.COPILOT),
            ),
            FaqEntry(
                id = "copilot_guide_nosearch",
                questionRes = R.string.faq_q_copilot_guide_nosearch,
                answerRes = R.string.faq_a_copilot_guide_nosearch,
            ),
            FaqEntry(
                id = "copilot_guide_cost",
                questionRes = R.string.faq_q_copilot_guide_cost,
                answerRes = R.string.faq_a_copilot_guide_cost,
            ),
            FaqEntry(
                id = "copilot_get_key",
                questionRes = R.string.faq_q_copilot_get_key,
                answerRes = R.string.faq_a_copilot_get_key,
                action = FaqAction.Navigate(R.string.copilot_settings_row, Routes.COPILOT),
            ),
            FaqEntry(
                id = "copilot_wrong",
                questionRes = R.string.faq_q_copilot_wrong,
                answerRes = R.string.faq_a_copilot_wrong,
            ),
            FaqEntry(
                id = "copilot_voice",
                questionRes = R.string.faq_q_copilot_voice,
                answerRes = R.string.faq_a_copilot_voice,
                action = FaqAction.Navigate(R.string.copilot_voice_row, Routes.COPILOT_VOICE),
            ),
            // AI 請求不走 PSN 代理（06 §3.3）：大陸等連不上服務商的地區要自備可達端點
            FaqEntry(
                id = "copilot_region",
                questionRes = R.string.faq_q_copilot_region,
                answerRes = R.string.faq_a_copilot_region,
            ),
            FaqEntry(
                id = "copilot_off",
                questionRes = R.string.faq_q_copilot_off,
                answerRes = R.string.faq_a_copilot_off,
                action = FaqAction.Navigate(R.string.copilot_settings_row, Routes.COPILOT),
            ),
            FaqEntry(
                id = "copilot_accessibility",
                questionRes = R.string.faq_q_copilot_accessibility,
                answerRes = R.string.faq_a_copilot_accessibility,
            ),
        ),
    )

    /**
     * 免費下載版的購買區：Pro 買斷內購的題目，[AppEdition.FREE] 而且有東西在賣時才放（17 D10）。
     * 「Pro 多了什麼」依 [offer] 換答案：新用戶列進階四項加關浮水印；早期用戶只講關浮水印（docs/28 §9.7）。
     */
    private fun purchase(offer: FaqLiveOffer) = FaqSection(
        titleRes = R.string.faq_section_purchase,
        entries = listOf(
            FaqEntry(
                id = "controller_free",
                questionRes = R.string.faq_q_controller_free,
                answerRes = R.string.faq_a_controller_free,
            ),
            FaqEntry(
                id = "pro_not_subscription",
                questionRes = R.string.faq_q_pro_not_subscription,
                answerRes = R.string.faq_a_pro_not_subscription,
                action = FaqAction.Navigate(R.string.faq_action_settings, Routes.SETTINGS),
            ),
            FaqEntry(
                id = "pro_contents",
                questionRes = R.string.faq_q_pro_contents,
                answerRes = if (offer.advanced) R.string.faq_a_pro_contents else R.string.faq_a_pro_contents_watermark,
                action = FaqAction.Navigate(R.string.faq_action_settings, Routes.SETTINGS),
            ),
            FaqEntry(
                id = "pro_restore",
                questionRes = R.string.faq_q_pro_restore,
                answerRes = R.string.faq_a_pro_restore,
                action = FaqAction.Navigate(R.string.faq_action_settings, Routes.SETTINGS),
            ),
            FaqEntry(
                id = "purchase_pending_failed",
                questionRes = R.string.faq_q_purchase_pending_failed,
                answerRes = R.string.faq_a_purchase_pending_failed,
                action = FaqAction.Navigate(R.string.faq_action_settings, Routes.SETTINGS),
            ),
            // 付費期買進來、之後清資料或重裝讓安裝時間被重置的人（17 D9）：唯一的補救是寄信換促銷碼
            FaqEntry(
                id = "legacy_paid_locked",
                questionRes = R.string.faq_q_legacy_paid_locked,
                answerRes = R.string.faq_a_legacy_paid_locked,
                action = FaqAction.Email(R.string.faq_action_email),
            ),
            // 退款口徑 2026-09-17 定案：48 小時內向 Play 申請；之後購買起 7 天內寄信，無條件退（03 §7）
            FaqEntry(
                id = "refund",
                questionRes = R.string.faq_q_refund,
                answerRes = R.string.faq_a_refund,
                action = FaqAction.Email(R.string.faq_action_email),
            ),
        ),
    )

    private fun other(edition: AppEdition) = FaqSection(
        titleRes = R.string.faq_section_other,
        entries = listOf(
            // 小工具在桌面上加，app 內沒有入口可導
            FaqEntry(
                id = "widget",
                questionRes = R.string.faq_q_widget,
                answerRes = R.string.faq_a_widget,
            ),
            // TV 串流 17 D10 起免費。付費下載版講「用買的帳號在電視上裝」，免費版講「免費」；
            // 以前免費版沒在賣時也拿到付費版那句「you bought with」，對沒買過的人不成立
            FaqEntry(
                id = "android_tv",
                questionRes = R.string.faq_q_android_tv,
                answerRes = if (edition == AppEdition.PAID) R.string.faq_a_android_tv_paid else R.string.faq_a_android_tv_free,
            ),
            // TV 配對那題導到手機帳號頁，Account ID 就在那裡複製（docs/11 D3）
            FaqEntry(
                id = "tv_pairing",
                questionRes = R.string.faq_q_tv_pairing,
                answerRes = R.string.faq_a_tv_pairing,
                action = FaqAction.Navigate(R.string.settings_row_accounts, HostsRoutes.ACCOUNTS),
            ),
            FaqEntry(
                id = "version_mismatch",
                questionRes = R.string.faq_q_version_mismatch,
                answerRes = R.string.faq_a_version_mismatch,
                action = FaqAction.Email(R.string.faq_action_email),
            ),
            FaqEntry(
                id = "language",
                questionRes = R.string.faq_q_language,
                answerRes = R.string.faq_a_language,
            ),
            FaqEntry(
                id = "privacy_data",
                questionRes = R.string.faq_q_privacy_data,
                answerRes = R.string.faq_a_privacy_data,
                action = FaqAction.Navigate(R.string.settings_row_privacy, Routes.PRIVACY),
            ),
            FaqEntry(
                id = "feedback",
                questionRes = R.string.faq_q_feedback,
                // 信裡其實一直附著 Pro 狀態（SupportDiagnostics），但這題不必為它講 Pro：兩種狀態都用不提 Pro 的版本
                answerRes = R.string.faq_a_feedback_paid,
                action = FaqAction.Email(R.string.faq_action_email),
            ),
        ),
    )

    /**
     * 付費下載版的購買區（17 §4.3）。
     *
     * 五題新的加一題沿用：免費版那五題（控制器免費、Pro 是不是訂閱、Pro 給什麼、換機還原、
     * 付款處理中）在這一版全部不成立，換成「不是訂閱」「限免期間裝的會不會被鎖」「換機怎麼裝」
     * 「包含什麼」與「剛買完就開特價」。答案不賣東西：東西已經買了，這一區只負責消掉疑慮。
     *
     * 行動按鈕只有退款與差額兩題給 Email：其餘題目沒有頁面可導（設定頁已經沒有 Pro 入口）。
     */
    private val PurchasePaid = FaqSection(
        titleRes = R.string.faq_section_purchase_paid,
        entries = listOf(
            FaqEntry(
                id = "paid_not_subscription",
                questionRes = R.string.faq_q_paid_not_subscription,
                answerRes = R.string.faq_a_paid_not_subscription,
            ),
            // 首發 0 元特價（18 §1）帶進來的人最擔心這一題：限免裝的會不會哪天被鎖
            FaqEntry(
                id = "paid_promo_forever",
                questionRes = R.string.faq_q_paid_promo_forever,
                answerRes = R.string.faq_a_paid_promo_forever,
            ),
            FaqEntry(
                id = "paid_reinstall",
                questionRes = R.string.faq_q_paid_reinstall,
                answerRes = R.string.faq_a_paid_reinstall,
            ),
            // 只列已經做出來的權益（03 §7 權益露出規則，對應付費牆上 comingSoon = false 的列）
            FaqEntry(
                id = "paid_included",
                questionRes = R.string.faq_q_paid_included,
                answerRes = R.string.faq_a_paid_included,
            ),
            // 退款口徑不變（03 §7）：48 小時內向 Play 申請；之後購買起 7 天內寄信，無條件退
            FaqEntry(
                id = "refund",
                questionRes = R.string.faq_q_refund,
                answerRes = R.string.faq_a_refund,
                action = FaqAction.Email(R.string.faq_action_email),
            ),
            // 每季一次特價（03 §7）必然會有人剛好買在前一天，先把處理方式寫清楚
            FaqEntry(
                id = "paid_bought_before_sale",
                questionRes = R.string.faq_q_paid_bought_before_sale,
                answerRes = R.string.faq_a_paid_bought_before_sale,
                action = FaqAction.Email(R.string.faq_action_email),
            ),
        ),
    )

    /**
     * 這一版要顯示的題庫（17 §4.3）。
     *
     * @param edition 版本身分，由 `FaqViewModel` 注入；付費版換購買區。
     * @param copilotEnabled `CopilotGate.remoteEnabled`，由 `FaqViewModel` 注入；false 時整個 AI 副駕駛分區不出現。
     *   用參數傳進來而不是在這裡讀 gate：本檔維持純資料，不依賴 Remote Config
     * @param offer 這次啟動直播賣什麼，由 `FaqViewModel` 注入。只決定直播分區的浮水印、試用、早期用戶三題
     *   與免費版的購買區（見 [FaqLiveOffer]）；既有功能的答案不看它（見類別說明）。付費版不管傳什麼都當 [FaqLiveOffer.None]
     */
    fun sections(edition: AppEdition, copilotEnabled: Boolean, offer: FaqLiveOffer): List<FaqSection> {
        val selling = if (edition == AppEdition.PAID) FaqLiveOffer.None else offer
        return listOfNotNull(
            Modes,
            Connection,
            Login,
            live(selling),
            Quality,
            Gamepad,
            Copilot.takeIf { copilotEnabled },
            when {
                edition == AppEdition.PAID -> PurchasePaid
                selling.anything -> purchase(selling)
                else -> null
            },
            other(edition),
        )
    }
}
