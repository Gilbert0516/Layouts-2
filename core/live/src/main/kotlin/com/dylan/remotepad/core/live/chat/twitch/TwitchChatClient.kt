package com.dylan.remotepad.core.live.chat.twitch

import com.dylan.remotepad.core.live.chat.ChatBackoff
import com.dylan.remotepad.core.live.chat.ChatConnectionState
import com.dylan.remotepad.core.live.chat.ChatEvent
import com.dylan.remotepad.core.live.chat.ChatLog
import com.dylan.remotepad.core.live.chat.ChatMessage
import com.dylan.remotepad.core.live.chat.ChatRemoval
import com.dylan.remotepad.core.live.chat.ChatScheduler
import com.dylan.remotepad.core.live.chat.LiveChatClient
import com.dylan.remotepad.core.live.chat.ReportLinkSource
import com.dylan.remotepad.core.live.chat.ReportLinks
import com.dylan.remotepad.core.live.chat.net.AuthorizedCaller
import com.dylan.remotepad.core.live.chat.net.ChatHttp
import com.dylan.remotepad.core.live.chat.net.ChatSocketFactory
import com.dylan.remotepad.core.live.platform.PlatformConnector
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject

/**
 * Twitch 聊天室（docs/28 §6.2）：EventSub WebSocket 收訊息與事件，Helix 發言、刪訊息、禁言。
 *
 * 憑證從 [PlatformConnector.credentials] 來（登入那一批負責換 token）。完全拿不到憑證、或必要的聊天訂閱
 * 被拒（scope 不夠、授權被撤銷）時狀態變 [ChatConnectionState.UNAUTHORIZED] 並停下，不重試。
 * 其他斷線照 [EventSubSession] 的規則退避重連。
 */
internal class TwitchChatClient(
    private val accountId: String,
    private val connector: PlatformConnector,
    http: ChatHttp,
    socketFactory: ChatSocketFactory,
    private val scheduler: ChatScheduler,
    private val log: ChatLog = ChatLog.NONE,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    backoff: ChatBackoff = ChatBackoff(),
) : LiveChatClient, ReportLinkSource {

    override val platformId: String = TwitchEventMapper.PLATFORM_ID

    private val _state = MutableStateFlow(ChatConnectionState.DISCONNECTED)
    override val state: StateFlow<ChatConnectionState> = _state

    // 收的人慢（畫面在重組）時寧可丟最舊的，不能卡住 WebSocket 那條執行緒
    private val _messages = MutableSharedFlow<ChatMessage>(extraBufferCapacity = 256, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val messages: SharedFlow<ChatMessage> = _messages

    private val _events = MutableSharedFlow<ChatEvent>(extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val events: SharedFlow<ChatEvent> = _events

    private val _removals = MutableSharedFlow<ChatRemoval>(extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val removals: SharedFlow<ChatRemoval> = _removals

    private val caller = AuthorizedCaller(http) { connector.credentials(accountId) }

    /** authorId → login，檢舉頁網址用。只在記憶體裡、有上限。 */
    private val logins = object : LinkedHashMap<String, String>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean = size > LOGIN_CACHE
    }

    @Volatile private var started = false

    @Volatile private var unauthorized = false

    private val session = EventSubSession(
        socketFactory = socketFactory,
        scheduler = scheduler,
        backoff = backoff,
        log = log,
        delegate = object : EventSubSession.Delegate {
            override fun onNeedSubscriptions(sessionId: String) = subscribe(sessionId)
            override fun onNotification(type: String, event: JsonObject, timestampMs: Long?) = deliver(type, event, timestampMs)
            override fun onRevocation(type: String, status: String) = revoked(type, status)
            override fun onPhaseChanged(phase: EventSubSession.Phase) = updateState(phase)
        },
    )

    override fun connect() {
        if (started) return
        started = true
        unauthorized = false
        _state.value = ChatConnectionState.CONNECTING
        scope.launch {
            // 先確定拿得到憑證再開 WebSocket：拿不到就不必連（連了 30 秒後也會因為沒訂閱被踢）
            if (caller.credentials() == null) {
                markUnauthorized()
                return@launch
            }
            scheduler.post { if (started) session.start() }
        }
    }

    override fun close() {
        started = false
        scheduler.post { session.stop() }
        scope.cancel()
        if (!unauthorized) _state.value = ChatConnectionState.DISCONNECTED
    }

    override suspend fun send(text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return false
        val result = caller.call { TwitchHelix.sendMessage(it, trimmed) }
        return result is AuthorizedCaller.Result.Response && TwitchHelix.wasSent(result.response)
    }

    override suspend fun deleteMessage(messageId: String): Boolean {
        val result = caller.call { TwitchHelix.deleteMessage(it, messageId) }
        return result is AuthorizedCaller.Result.Response && result.response.code == 204
    }

    override suspend fun timeout(authorId: String, seconds: Int?): Boolean {
        val result = caller.call { TwitchHelix.ban(it, authorId, seconds) }
        return result is AuthorizedCaller.Result.Response && result.response.code == 200
    }

    override fun reportUrl(message: ChatMessage): String? {
        val login = synchronized(logins) { logins[message.authorId] }
        return ReportLinks.twitch(login, message.authorName)
    }

    // ---- EventSub 的回呼（都在 scheduler 執行緒上） ----

    private fun subscribe(sessionId: String) {
        scope.launch {
            val outcome = subscribeAll(sessionId)
            scheduler.post { session.onSubscribed(sessionId, outcome) }
        }
    }

    /**
     * 必要的聊天訊息先建，成功後其餘的並行建（welcome 之後的期限內要有至少一個訂閱）。
     * 其餘的失敗（例如頻道還不是聯盟、沒有訂閱與小奇點功能時可能被拒）只是少了那種 alert。
     */
    private suspend fun subscribeAll(sessionId: String): EventSubSession.SubscribeOutcome {
        val creds = caller.credentials() ?: return EventSubSession.SubscribeOutcome.FATAL
        val specs = TwitchSubscriptions.forChannel(creds.channelId)
        val essential = specs.filter { it.essential }
        for (spec in essential) {
            when (val r = caller.call { TwitchHelix.createSubscription(it, sessionId, spec) }) {
                AuthorizedCaller.Result.Unauthorized -> return EventSubSession.SubscribeOutcome.FATAL
                AuthorizedCaller.Result.NetworkError -> return EventSubSession.SubscribeOutcome.RETRY
                is AuthorizedCaller.Result.Response -> {
                    val code = r.response.code
                    if (!TwitchHelix.subscriptionOk(r.response)) {
                        log.log("twitch essential subscription failed: $code")
                        // 403 = token 沒有 user:read:chat；400 多半是 session 已經失效，重來一次
                        return if (code == 403) EventSubSession.SubscribeOutcome.FATAL else EventSubSession.SubscribeOutcome.RETRY
                    }
                }
            }
        }
        specs.filterNot { it.essential }
            .map { spec ->
                scope.async {
                    val r = caller.call { TwitchHelix.createSubscription(it, sessionId, spec) }
                    if (r is AuthorizedCaller.Result.Response && !TwitchHelix.subscriptionOk(r.response)) {
                        log.log("twitch optional subscription ${spec.type} failed: ${r.response.code}")
                    }
                }
            }
            .awaitAll()
        return EventSubSession.SubscribeOutcome.OK
    }

    private fun deliver(type: String, event: JsonObject, timestampMs: Long?) {
        when (val item = TwitchEventMapper.map(type, event, timestampMs, System.currentTimeMillis())) {
            is TwitchItem.Message -> {
                item.login?.let { login -> synchronized(logins) { logins[item.message.authorId] = login } }
                _messages.tryEmit(item.message)
            }
            is TwitchItem.Event -> _events.tryEmit(item.event)
            is TwitchItem.Removal -> _removals.tryEmit(item.removal)
            null -> Unit
        }
    }

    private fun revoked(type: String, status: String) {
        log.log("twitch subscription revoked: $type $status")
        // 只有聊天訊息被撤銷才算整個聊天室失效；alert 類的少一種就算了
        if (type == TwitchSubscriptions.CHAT_MESSAGE) {
            session.stop()
            markUnauthorized()
        }
    }

    private fun updateState(phase: EventSubSession.Phase) {
        if (unauthorized) return
        _state.value = when (phase) {
            EventSubSession.Phase.IDLE -> ChatConnectionState.DISCONNECTED
            EventSubSession.Phase.CONNECTING,
            EventSubSession.Phase.SUBSCRIBING,
            EventSubSession.Phase.WAITING_RETRY,
            -> ChatConnectionState.CONNECTING
            EventSubSession.Phase.LIVE -> ChatConnectionState.CONNECTED
            // 被 FATAL 停下時是授權問題；被 close() 停下時 close 自己會設 DISCONNECTED
            EventSubSession.Phase.STOPPED -> if (started) {
                unauthorized = true
                ChatConnectionState.UNAUTHORIZED
            } else {
                ChatConnectionState.DISCONNECTED
            }
        }
    }

    private fun markUnauthorized() {
        unauthorized = true
        _state.value = ChatConnectionState.UNAUTHORIZED
    }

    private companion object {
        const val LOGIN_CACHE = 500
    }
}
