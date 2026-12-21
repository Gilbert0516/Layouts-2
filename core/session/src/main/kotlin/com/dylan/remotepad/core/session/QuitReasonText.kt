package com.dylan.remotepad.core.session

/**
 * 會話結束原因的**文案分類**（02 §7）。
 *
 * 為什麼要有這一層：同一個 [QuitReason] 以前在三個地方各自寫了一份 `when`
 * （app 的 `SessionText`、控制器頁的 `quitReasonText`、串流頁的 `toEndReason`），
 * 三份分頭長大之後就不一致了——`PSN_REGIST_FAILED` 只有控制器頁補上，串流頁仍然落到
 * 「會話結束，原因不明」，正是實機回饋 二-12 的原句。
 *
 * 分類放在 core-session、字串資源留在各自的模組：core-session 沒有 res，
 * 而且控制器頁與串流頁對同一個分類本來就會用不同的說法（一個講「連線」、一個講「串流」）。
 */
enum class QuitReasonCategory {
    /** 原生沒有給原因。多半伴隨一段 native message，有的話比任何罐頭文案都準。 */
    NONE,

    /** 使用者自己結束。 */
    STOPPED,

    /** 主機已經有另一個遠端遊玩連線。 */
    IN_USE,

    /** 主機端的遠端遊玩程序崩潰。 */
    CRASH,

    /** 主機系統版本比 app 支援的協定新，要等 app 更新（02 §15）。 */
    VERSION_MISMATCH,

    /** 對方在 TCP 層拒絕：通常是遠端遊玩沒開、或連到了別的裝置。 */
    CONNECTION_REFUSED,

    /**
     * 主機醒著、配對也還在，但主機上的「啟用遠端遊玩」關著。
     *
     * 以前落在 [UNKNOWN]：串流頁說「原因不明」，手柄頁還當成主機沒醒重試 30 秒（二-12 回歸）。
     */
    REMOTE_PLAY_OFF,

    /** 連不上主機（位址錯、不同網段、主機睡著）。 */
    UNREACHABLE,

    /**
     * 配對成功但主機拒絕這一次連線（回饋 二-12）。
     *
     * 典型是主機沒登入 PSN／沒開遠端遊玩／app 用的帳號與主機上的不同。
     * 這一條以前落到「原因不明」，使用者完全無從下手。
     */
    REGIST_FAILED,

    /** 主機主動斷開串流。 */
    DISCONNECTED,

    /** 主機關機或進入待機。 */
    SHUTDOWN,

    /** 串流中斷但原生說不出原因；比 [UNKNOWN] 多一個資訊：畫面本來是通的。 */
    STREAM_INTERRUPTED,

    /** 其餘（含原生的兩個 UNKNOWN）。 */
    UNKNOWN,
}

/** [QuitReason] → [QuitReasonCategory] 的唯一一份對應表。 */
object QuitReasonText {

    fun categorize(reason: QuitReason): QuitReasonCategory = when (reason) {
        QuitReason.NONE -> QuitReasonCategory.NONE
        QuitReason.STOPPED -> QuitReasonCategory.STOPPED
        QuitReason.SESSION_REQUEST_RP_IN_USE -> QuitReasonCategory.IN_USE
        QuitReason.SESSION_REQUEST_RP_CRASH -> QuitReasonCategory.CRASH
        QuitReason.SESSION_REQUEST_RP_VERSION_MISMATCH -> QuitReasonCategory.VERSION_MISMATCH
        QuitReason.SESSION_REQUEST_CONNECTION_REFUSED,
        QuitReason.CTRL_CONNECTION_REFUSED,
        -> QuitReasonCategory.CONNECTION_REFUSED

        QuitReason.SESSION_REQUEST_REMOTE_PLAY_DISABLED -> QuitReasonCategory.REMOTE_PLAY_OFF
        QuitReason.CTRL_CONNECT_FAILED -> QuitReasonCategory.UNREACHABLE
        QuitReason.PSN_REGIST_FAILED -> QuitReasonCategory.REGIST_FAILED
        QuitReason.STREAM_CONNECTION_REMOTE_DISCONNECTED -> QuitReasonCategory.DISCONNECTED
        QuitReason.STREAM_CONNECTION_REMOTE_SHUTDOWN -> QuitReasonCategory.SHUTDOWN
        QuitReason.STREAM_CONNECTION_UNKNOWN -> QuitReasonCategory.STREAM_INTERRUPTED
        QuitReason.SESSION_REQUEST_UNKNOWN, QuitReason.CTRL_UNKNOWN -> QuitReasonCategory.UNKNOWN
    }
}
