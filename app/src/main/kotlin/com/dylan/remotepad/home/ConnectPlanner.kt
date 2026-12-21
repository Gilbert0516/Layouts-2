package com.dylan.remotepad.home

import com.dylan.remotepad.core.data.repo.StoredAccountSummary
import com.dylan.remotepad.core.data.repo.StoredHostSummary
import com.dylan.remotepad.core.net.local.NetworkTransport
import com.dylan.remotepad.core.session.DiscoveredHost
import com.dylan.remotepad.core.session.HostDiscovery
import com.dylan.remotepad.core.session.HostState

/**
 * 連線落點決策（16 §6.1、§6.3）。
 *
 * [planConnect] 是「現在讓我玩」的全自動判定，目前給桌面小工具用；首頁主機卡改成三段切換之後
 * （16 §6.3），使用者自己選了串流、遠端或手柄，卡片只在遠端那段用 [planRemoteEntry] 判要不要
 * 改走區網。
 *
 * 做成純函式：放進 ViewModel 就只能靠真機一條條試，而其中四條的觸發條件（不在家、沒登入、
 * 沒對應、飛航）在開發桌上很難湊齊。
 */
sealed interface ConnectPlan {

    val hostId: String

    /**
     * 主機就在這個區網上，直接連。
     *
     * @param wakeFirst 探到的是待機：先送喚醒封包、等它醒來再進串流頁。串流頁沒有自己的
     * 喚醒重試（那是控制器路由的 WakeRetryPolicy），待機時直接進去只會等到一個連線失敗。
     */
    data class Local(override val hostId: String, val wakeFirst: Boolean) : ConnectPlan

    /** 走 PSN 打洞：卡片選了遠端（[planRemoteEntry]），或小工具判定帳號與主機都備齊了。 */
    data class Remote(override val hostId: String) : ConnectPlan

    /** 未登入，或帳號的 token 對遠端無效（沒帶 duid，07 §3.3）。 */
    data class NeedsAccount(override val hostId: String) : ConnectPlan

    /** 帳號有了，但這台主機還沒對上 PSN 的裝置（`psnDeviceUid == null`，07 §3.5）。 */
    data class NeedsPsnBinding(override val hostId: String) : ConnectPlan

    /** 沒有一條路走得通，把人送去連線醫生，並帶上「為什麼」。 */
    data class Doctor(override val hostId: String, val reason: DoctorReason) : ConnectPlan
}

/**
 * 走不通的原因。
 *
 * 刻意只有兩個值：這裡不是診斷，只是「醫生頁該先講哪一句」。真正的逐項檢查在 feature-doctor。
 * 醫生頁的路由目前不吃 reason（`DoctorRoutes.doctor(hostId)` 只有主機一個參數），所以這個值
 * 現在只進 Analytics；醫生頁願意收的時候再接上去。
 */
enum class DoctorReason(val analyticsKey: String) {
    /** 完全沒有網路（飛航、Wi-Fi 與行動數據都關著）。 */
    NO_NETWORK("no_network"),

    /** 有網路、也不缺任何前置條件，但就是沒找到這台主機。 */
    NOT_FOUND("not_found"),
}

/**
 * 決定這台主機現在該怎麼連（16 §6.1 的六條規則，依序判斷）。
 *
 * @param host 要連的主機。
 * @param discovered 這一輪區網探索有沒有看到它（用 [discoveredMatch] 對出來的那一筆）；
 * null 代表這一輪沒探到。狀態 [HostState.UNKNOWN] 視同沒探到——連狀態都問不出來的回應，
 * 拿它去連只會失敗。
 * @param account `RemoteAccountPicker.pick` 挑出來的帳號摘要；null 代表一個能用的都沒有。
 * @param remoteEnabled Remote Config 的 `feature_remote_psn_enabled`（10 §2 P1-11）。
 * @param network 目前的傳輸型態。用 core-net 既有的 [NetworkTransport] 而不是另立一個 enum。
 */
fun planConnect(
    host: StoredHostSummary,
    discovered: DiscoveredHost?,
    account: StoredAccountSummary?,
    remoteEnabled: Boolean,
    network: NetworkTransport,
): ConnectPlan {
    // ① 探到就走本地，不看帳號、不看網路型態：人就在主機旁邊，遠端那一整套前置條件
    //    （登入、對應、Pro）在這一刻全都不相干
    when (discovered?.state) {
        HostState.READY -> return ConnectPlan.Local(host.hostId, wakeFirst = false)
        HostState.STANDBY -> return ConnectPlan.Local(host.hostId, wakeFirst = true)
        HostState.UNKNOWN, null -> Unit
    }

    // ② 沒網路時後面每一條都走不通，而且原因一句話就講完，不必先叫人去登入
    if (network == NetworkTransport.NONE) {
        return ConnectPlan.Doctor(host.hostId, DoctorReason.NO_NETWORK)
    }

    // ③ 遠端的三個前置條件同時成立才走遠端
    if (remoteEnabled && host.remoteReady && account?.remoteReady == true) {
        return ConnectPlan.Remote(host.hostId)
    }

    // ④⑤ 缺什麼補什麼：帳號優先（沒帳號就不可能有 PSN 主機清單可以對應）
    if (account == null || !account.remoteReady) return ConnectPlan.NeedsAccount(host.hostId)
    if (host.psnDeviceUid == null) return ConnectPlan.NeedsPsnBinding(host.hostId)

    // ⑥ 前置條件都齊了還是連不上（遠端被 Remote Config 關掉、主機端關了遠端遊玩、
    //    或主機真的沒開機）：這時候只有診斷幫得上忙
    return ConnectPlan.Doctor(host.hostId, DoctorReason.NOT_FOUND)
}

/**
 * 主機卡選「遠端」按下主按鈕時的落點（16 §6.3）。
 *
 * 和 [planConnect] 不同，這裡使用者已經講明要遠端，所以帳號、對應這些前置條件不在這裡判——
 * 缺什麼由遠端連線頁自己引導，維持入口常駐的決策（2026-09-14）。這裡只回答一件事：
 * **主機明明就在這個區網上，要不要替他改走本地串流**。
 *
 * @param discovered 按下之後那一輪探索對到的這台主機；沒在區網上（或根本沒去探）為 null。
 * @param preferLocal 設定頁「在家自動改走區網」，預設開。關掉就完全照舊，一律走遠端。
 */
fun planRemoteEntry(hostId: String, discovered: DiscoveredHost?, preferLocal: Boolean): ConnectPlan {
    if (preferLocal) {
        when (discovered?.state) {
            HostState.READY -> return ConnectPlan.Local(hostId, wakeFirst = false)
            HostState.STANDBY -> return ConnectPlan.Local(hostId, wakeFirst = true)
            HostState.UNKNOWN, null -> Unit
        }
    }
    return ConnectPlan.Remote(hostId)
}

/** 落點代號，給埋點 `home_play` 用（冒號後半段）。 */
val ConnectPlan.analyticsKey: String
    get() = when (this) {
        is ConnectPlan.Local -> if (wakeFirst) "local_wake" else "local"
        is ConnectPlan.Remote -> "remote"
        is ConnectPlan.NeedsAccount -> "needs_account"
        is ConnectPlan.NeedsPsnBinding -> "needs_binding"
        is ConnectPlan.Doctor -> "doctor_${reason.analyticsKey}"
    }

// ---- 喚醒與探索比對 ----

/** 「先喚醒」的進度；主機卡的主按鈕在 [ConnectPlan.Local] 要喚醒時使用。 */
enum class QuickWakeStatus { IDLE, SENDING, SENT, FAILED }

/**
 * 探索結果對上本機主機：host id 優先；探索回應沒帶 host id 時才退回比對最後已知位址。
 * 規則與主機管理頁一致（那邊的函式在 feature 模組裡是 internal，app 拿不到）。
 */
internal fun discoveredMatch(host: StoredHostSummary, found: List<DiscoveredHost>): DiscoveredHost? =
    found.firstOrNull { !it.hostId.isNullOrBlank() && it.hostId == host.hostId }
        ?: found.firstOrNull { it.hostId.isNullOrBlank() && host.lastAddress != null && it.address == host.lastAddress }

/**
 * 廣播之外還要單播探測的位址（19 A4）：每台已配對主機的最後已知位址，去空白、去重。
 *
 * 為什麼要單播：手機開著 VPN（或主機在另一個子網）時，255.255.255.255 的廣播出不去，
 * 但直接對主機 IP 發的探索封包走得到——連線醫生一直是這樣探的，首頁卻只廣播，
 * 於是醫生說找得到、首頁卡片說不在區網。單播與廣播並行跑，總時限不變（19 決策 9）。
 *
 * 廣播位址本身不算：那是另一條流已經在做的事，再開一個一樣的服務只是重複送封包。
 */
internal fun unicastProbeAddresses(hosts: List<StoredHostSummary>): List<String> =
    hosts.mapNotNull { host ->
        host.lastAddress?.trim()?.takeIf { it.isNotEmpty() && it != HostDiscovery.BROADCAST_ADDRESS }
    }.distinct()

/**
 * 把單播探到的主機併進廣播清單（19 A4）。
 *
 * 廣播的那一筆優先：同一台在同一個區網時兩條路都會回，內容一樣，留廣播的免得順序跳動。
 * 「同一台」的判定照 [discoveredMatch]：有 host id 比 host id，沒有才比位址。
 * 單播回來的是別台主機（例如那個 IP 被另一台主機拿走）也照樣放進來——它就是真的在那裡，
 * 對不對得上已配對的主機交給 [discoveredMatch] 用 host id 判，不在這裡擋。
 */
internal fun mergeDiscovered(
    broadcast: List<DiscoveredHost>,
    unicast: List<DiscoveredHost>,
): List<DiscoveredHost> {
    if (unicast.isEmpty()) return broadcast
    val merged = broadcast.toMutableList()
    unicast.forEach { candidate ->
        val duplicate = merged.any { existing ->
            if (!candidate.hostId.isNullOrBlank()) {
                existing.hostId == candidate.hostId
            } else {
                existing.hostId.isNullOrBlank() && existing.address == candidate.address
            }
        }
        if (!duplicate) merged += candidate
    }
    return merged
}
