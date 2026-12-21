package com.dylan.remotepad.core.live.chat

import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * 聊天室與互動的契約（docs/28 §5.4、§6.4、§10 的 UGC 對策）。
 *
 * 聊天內容是別人寫的：不進 log、不進埋點、不存檔，只留在記憶體裡最近的一段。
 */

data class ChatMessage(
    /** 平台給的訊息 id，刪訊息用。 */
    val id: String,
    val platformId: String,
    val authorId: String,
    val authorName: String,
    /** 名字的顏色（ARGB）；平台沒給為 null。 */
    val authorColor: Int?,
    val text: String,
    val isModerator: Boolean = false,
    val isSubscriber: Boolean = false,
    val isBroadcaster: Boolean = false,
    val timestampMs: Long,
)

/** 會跳 alert 的事件（docs/28 §5.1）。 */
sealed interface ChatEvent {
    val platformId: String
    val userName: String

    data class Follow(override val platformId: String, override val userName: String) : ChatEvent

    data class Subscribe(
        override val platformId: String,
        override val userName: String,
        val months: Int?,
        val gifted: Boolean,
    ) : ChatEvent

    data class Cheer(
        override val platformId: String,
        override val userName: String,
        val amount: Int,
        val unit: String,
    ) : ChatEvent

    data class Raid(
        override val platformId: String,
        override val userName: String,
        val viewers: Int,
    ) : ChatEvent
}

enum class ChatConnectionState { DISCONNECTED, CONNECTING, CONNECTED, UNAUTHORIZED, UNSUPPORTED }

data class ChatRemoval(val messageId: String? = null, val authorId: String? = null)

/** 一個平台的聊天室連線。 */
interface LiveChatClient {
    val platformId: String
    val state: StateFlow<ChatConnectionState>
    val messages: SharedFlow<ChatMessage>
    val events: SharedFlow<ChatEvent>

    /** 訊息被刪除（主播或管理員刪、使用者被禁言），帶訊息 id 或作者 id。 */
    val removals: SharedFlow<ChatRemoval>

    fun connect()
    fun close()

    /** 以主播身分發言。 */
    suspend fun send(text: String): Boolean

    suspend fun deleteMessage(messageId: String): Boolean

    /** 禁言；[seconds] 為 null 表示永久封鎖。 */
    suspend fun timeout(authorId: String, seconds: Int?): Boolean
}

/**
 * 聊天室的總管（app 層級單例）：依目前直播的目的地連上對應平台的聊天室，合併成一條流給面板，
 * 同時實作引擎的 `OverlayFeed`（把聊天與 alert 畫成點陣圖交給合成器、回報觀看人數）。
 */
interface LiveChatHub {

    /**
     * 有沒有哪一家的聊天室接得上：總開關開著，而且至少一家支援聊天、一鍵登入也打開了（client id 有設）。
     * 一鍵登入還沒註冊時（docs/37 第 1 項）是 false，面板就不畫聊天分頁與聊天疊加，免得叫人去登入一個不存在的入口。
     * 讀的是 Remote Config 當下的值，跟它一樣下次冷啟動才變。
     */
    fun chatAvailable(): Boolean

    /** 最近的訊息（有上限，舊的丟掉），已套用本機封鎖名單。給面板的 Chat 分頁。 */
    val recent: StateFlow<List<ChatMessage>>

    /** 各平台的連線狀態，key 是 platformId。 */
    val connections: StateFlow<Map<String, ChatConnectionState>>

    /** 使用者同意過聊天室使用條款了沒有（docs/28 §10：第一次開聊天要同意）。沒同意前不連線。 */
    val termsAccepted: StateFlow<Boolean>

    fun acceptTerms()

    /** 朗讀（TTS）開關；聲音只進耳機，不進直播。 */
    val readAloud: StateFlow<Boolean>

    fun setReadAloud(on: Boolean)

    suspend fun send(text: String): Boolean

    suspend fun deleteMessage(message: ChatMessage): Boolean

    suspend fun timeout(message: ChatMessage, seconds: Int?): Boolean

    /** 本機封鎖：這個作者的訊息之後都不顯示、不朗讀、不進疊加（不需要平台權限）。 */
    fun blockLocally(message: ChatMessage)

    /** 檢舉：回傳要打開的平台檢舉頁網址；平台沒有可用的網址回 null。 */
    fun reportUrl(message: ChatMessage): String?
}
