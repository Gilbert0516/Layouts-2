package com.dylan.remotepad.core.session

/**
 * 遠端連線失敗的原因（07 §10）。
 *
 * 這一層只負責**分類**，白話文與建議由 UI 對照。分類本身要準，因為使用者的下一步完全
 * 取決於它：重新登入、去主機設定開遠端遊玩、換網路、還是單純再試一次。
 *
 * 歸類規則在 [RemoteFailureClassifier]（純函式，有單測逐列覆蓋 07 §10 的對照表）。
 * R2 之前實際只分得出 PSN 與打洞兩檔，10 §2 P1-6 把它補成 07 §10 承諾的粒度。
 *
 * 原本住在 feature-stream 的 `RemoteConnectViewModel`；16 §4 把打洞那一段抽成 [HolepunchOpener]
 * 給免 PIN 註冊共用之後，它就必須跟著下沉到 core-session——否則 core-session 的共用層要
 * 反向依賴 feature（04 §2.2 規則 1 不允許）。名稱刻意不改，feature 端只多一行 import。
 */
enum class RemoteFailure {
    /** 沒有可用的 PSN 帳號（沒加過，或只走了 Online ID 那條路）。 */
    NEEDS_ACCOUNT,

    /** token 過期且刷新失敗，或這組 token 沒有 duid（07 §3.3）。 */
    NEEDS_RELOGIN,

    /** 主機還沒有 PSN 對應，先去主機對應頁指定一次。 */
    NEEDS_MATCH,

    /** 主機在本機沒有金鑰（沒配對過或還原備份後遺失）。 */
    NEEDS_PAIRING,

    /** 主機端沒有開啟遠端遊玩。 */
    HOST_REMOTE_OFF,

    /** PSN 連不上：session manager 沒有回應或回應格式不對。 */
    PSN_UNREACHABLE,

    /**
     * 主機沒有回應（07 §10 第三列）。
     *
     * PSN 已經收下這次會話並去叫主機，但主機在逾時之內沒回話：關機、拔網路線、
     * 或電源設定沒開「保持連線至網際網路」「允許透過網路開啟主機」。
     * 這一種跟 [PSN_UNREACHABLE] 分開很重要——要使用者去查的東西完全不同。
     */
    HOST_OFFLINE,

    /**
     * 目前的網路不允許直連（07 §10 第四列）：對稱 NAT，或量到隨機埠分配。
     *
     * 打洞的前提是「NAT 對同一個本地 socket 給的外部埠是可預測的」；對稱 NAT 對每個
     * 目的地換一個埠，主機那邊拿到的候選位址永遠是舊的。
     */
    NAT_SYMMETRIC,

    /**
     * 電信商 CGNAT（07 §10 第五列）。
     *
     * 跟 [NAT_SYMMETRIC] 分開只為了一句話：手動埠轉發在這種情況下**沒有用**。
     * 不講的話使用者會去路由器上白忙一小時（10 §2 P1-6）。
     */
    CGNAT,

    /** 打洞逾時：多半是對稱 NAT 或 CGNAT。 */
    PUNCH_FAILED,

    /**
     * PSN 傳話逾時：主機已經被通知加入，但它的 OFFER、對我們 OFFER 的 ACK、或 ACCEPT 沒在時限內
     * 經 PSN 送達（holepunch.c 的 punch_hole 三段 `wait_for_session_message*`，逾時回 TIMEOUT）。
     *
     * 這時根本還沒開始互打 UDP（或已經打通但最後一則訊息沒到），所以跟 NAT 無關：
     * 多半是主機或本機連 PSN 太慢（大陸網路下很常見），或主機上的遠端遊玩其實關著。
     * 與 [PUNCH_FAILED] 分開是因為建議完全不同——叫使用者去換網路、開埠猜測都沒用。
     */
    SIGNALING_TIMEOUT,

    /**
     * 主機那一側的網路太嚴格：本機這側看起來沒問題（不是對稱 NAT、沒有隨機埠、不是 CGNAT），
     * 但這次打洞觀察到主機有多層 NAT（[ConsoleAssessment.multiLayerNat]，例如光貓沒橋接、
     * 或主機那邊的寬頻是電信商 CGNAT）而打不通。要改的是主機那邊的網路，不是手機這邊。
     */
    HOST_NETWORK_STRICT,

    /**
     * VPN 擋住了直連：這次連線時開著 VPN（Clash、v2rayNG 這類），而 UDP 沒能綁回實體網路——
     * 綁定全部失敗，或根本找不到可綁的實體網路（例如只有行動數據而系統不讓綁）。
     * 打洞與串流的 UDP 因此進了隧道，繞海外節點再回主機，打不通或很快被關掉。
     * 建議是把 VPN 改成分應用代理（讓本 App 不走 VPN），或改用設定裡的「PSN 連線代理」。
     */
    VPN_BLOCKING,

    /**
     * 遠端功能被 Remote Config 關掉（07 §13、10 §2 P1-11）。
     *
     * Sony 改了 PSN 那一端導致整條路不通時，後台關掉它就能讓 App 不再把人帶進死路，
     * 不必等發版。看到這一種不做任何網路動作。
     */
    DISABLED,

    /** 使用者自己按取消。 */
    CANCELLED,

    UNKNOWN,
}

/** 遠端連線的階段，對應 07 §9.1 的四步。 */
enum class RemotePhaseStep {
    /** 檢查帳號、主機與前置條件。 */
    PREPARING,

    /** [1/4] 刷新 PSN token。 */
    REFRESHING_TOKEN,

    /** [2/4] 建立遠端會話。 */
    OPENING_SESSION,

    /** [3/4] 交換網路位址。 */
    SWAPPING_ADDRESSES,

    /** [4/4] 建立直連。 */
    PUNCHING,

    /** 打通了，交給串流頁（免 PIN 註冊時是「向主機註冊」那一步，16 §5.4）。 */
    READY,
}
