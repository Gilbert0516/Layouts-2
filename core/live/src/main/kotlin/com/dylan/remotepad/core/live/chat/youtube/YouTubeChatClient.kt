package com.dylan.remotepad.core.live.chat.youtube

import com.dylan.remotepad.core.live.chat.ChatBackoff
import com.dylan.remotepad.core.live.chat.ChatConnectionState
import com.dylan.remotepad.core.live.chat.ChatEvent
import com.dylan.remotepad.core.live.chat.ChatLog
import com.dylan.remotepad.core.live.chat.ChatMessage
import com.dylan.remotepad.core.live.chat.ChatRemoval
import com.dylan.remotepad.core.live.chat.LiveChatClient
import com.dylan.remotepad.core.live.chat.ReportLinkSource
import com.dylan.remotepad.core.live.chat.ReportLinks
import com.dylan.remotepad.core.live.chat.net.AuthorizedCaller
import com.dylan.remotepad.core.live.chat.net.ChatHttp
import com.dylan.remotepad.core.live.platform.PlatformConnector
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * YouTube 聊天室（docs/28 §6.2、§10）：`liveChatMessages.list` 輪詢，間隔照回應的 `pollingIntervalMillis`。
 *
 * 配額很小（見 [YouTubeChatApi]），只在 Remote Config `live_youtube_chat_enabled` 打開時才會被建出來。
 * 一個實例只用一次：[close] 之後不能再 [connect]（總管每場直播重建）。
 */
internal class YouTubeChatClient(
    private val accountId: String,
    private val connector: PlatformConnector,
    http: ChatHttp,
    private val log: ChatLog = ChatLog.NONE,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val backoff: ChatBackoff = ChatBackoff(initialMs = 5_000L, maxMs = 120_000L),
) : LiveChatClient, ReportLinkSource {

    override val platformId: String = YouTubeChatApi.PLATFORM_ID

    private val _state = MutableStateFlow(ChatConnectionState.DISCONNECTED)
    override val state: StateFlow<ChatConnectionState> = _state

    private val _messages = MutableSharedFlow<ChatMessage>(extraBufferCapacity = 256, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val messages: SharedFlow<ChatMessage> = _messages

    private val _events = MutableSharedFlow<ChatEvent>(extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val events: SharedFlow<ChatEvent> = _events

    private val _removals = MutableSharedFlow<ChatRemoval>(extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val removals: SharedFlow<ChatRemoval> = _removals

    private val caller = AuthorizedCaller(http) { connector.credentials(accountId) }

    @Volatile private var liveChatId: String? = null
    private var job: Job? = null

    override fun connect() {
        if (job != null) return
        _state.value = ChatConnectionState.CONNECTING
        job = scope.launch { run() }
    }

    override fun close() {
        scope.cancel()
        if (_state.value != ChatConnectionState.UNAUTHORIZED) _state.value = ChatConnectionState.DISCONNECTED
    }

    private suspend fun run() {
        if (caller.credentials() == null) {
            _state.value = ChatConnectionState.UNAUTHORIZED
            return
        }
        val chatId = findLiveChat() ?: return
        liveChatId = chatId

        var pageToken: String? = null
        // 第一頁是開播前就在的留言：照樣顯示，但不跳 alert（不然開播一秒內把舊的超級留言全跳一遍）
        var first = true
        while (scope.isActive) {
            val result = caller.call { YouTubeChatApi.listMessages(it, chatId, pageToken) }
            val waitMs: Long = when (result) {
                AuthorizedCaller.Result.Unauthorized -> {
                    _state.value = ChatConnectionState.UNAUTHORIZED
                    return
                }

                AuthorizedCaller.Result.NetworkError -> {
                    _state.value = ChatConnectionState.CONNECTING
                    backoff.nextDelayMs()
                }

                is AuthorizedCaller.Result.Response -> {
                    val response = result.response
                    if (!response.isSuccessful) {
                        val reason = YouTubeChatApi.errorReason(response)
                        log.log("youtube chat list failed: ${response.code} $reason")
                        when (YouTubePollPolicy.onError(response.code, reason)) {
                            YouTubePollPolicy.OnError.STOP_ENDED -> {
                                _state.value = ChatConnectionState.DISCONNECTED
                                return
                            }
                            YouTubePollPolicy.OnError.STOP_UNAUTHORIZED -> {
                                _state.value = ChatConnectionState.UNAUTHORIZED
                                return
                            }
                            YouTubePollPolicy.OnError.BACKOFF -> {
                                _state.value = ChatConnectionState.CONNECTING
                                backoff.nextDelayMs()
                            }
                        }
                    } else {
                        val page = YouTubeChatApi.parsePage(response.body, System.currentTimeMillis())
                        if (page == null) {
                            backoff.nextDelayMs()
                        } else {
                            backoff.reset()
                            _state.value = ChatConnectionState.CONNECTED
                            page.removals.forEach { _removals.tryEmit(it) }
                            page.messages.forEach { _messages.tryEmit(it) }
                            if (!first) page.events.forEach { _events.tryEmit(it) }
                            first = false
                            pageToken = page.nextPageToken ?: pageToken
                            if (page.ended) {
                                _state.value = ChatConnectionState.DISCONNECTED
                                return
                            }
                            YouTubePollPolicy.nextDelayMs(page.pollingIntervalMillis)
                        }
                    }
                }
            }
            delay(waitMs)
        }
    }

    /**
     * 推流剛開始時 YouTube 那邊的直播可能還沒轉成 active（自動開始要等收到畫面），每 15 秒找一次，
     * 最多找 5 分鐘（20 次、20 單位）。
     */
    private suspend fun findLiveChat(): String? {
        repeat(FIND_ATTEMPTS) { attempt ->
            when (val r = caller.call { YouTubeChatApi.activeBroadcast(it) }) {
                AuthorizedCaller.Result.Unauthorized -> {
                    _state.value = ChatConnectionState.UNAUTHORIZED
                    return null
                }
                AuthorizedCaller.Result.NetworkError -> Unit
                is AuthorizedCaller.Result.Response -> {
                    if (r.response.isSuccessful) {
                        YouTubeChatApi.parseLiveChatId(r.response.body)?.let { return it }
                    } else if (r.response.code == 403) {
                        log.log("youtube broadcast lookup forbidden: ${YouTubeChatApi.errorReason(r.response)}")
                        _state.value = ChatConnectionState.UNAUTHORIZED
                        return null
                    }
                }
            }
            if (attempt < FIND_ATTEMPTS - 1) delay(FIND_INTERVAL_MS)
        }
        log.log("youtube active broadcast not found")
        _state.value = ChatConnectionState.DISCONNECTED
        return null
    }

    override suspend fun send(text: String): Boolean {
        val chatId = liveChatId ?: return false
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return false
        val r = caller.call { YouTubeChatApi.insertMessage(it, chatId, trimmed) }
        return r is AuthorizedCaller.Result.Response && r.response.isSuccessful
    }

    override suspend fun deleteMessage(messageId: String): Boolean {
        val r = caller.call { YouTubeChatApi.deleteMessage(it, messageId) }
        return r is AuthorizedCaller.Result.Response && r.response.isSuccessful
    }

    override suspend fun timeout(authorId: String, seconds: Int?): Boolean {
        val chatId = liveChatId ?: return false
        val r = caller.call { YouTubeChatApi.ban(it, chatId, authorId, seconds) }
        return r is AuthorizedCaller.Result.Response && r.response.isSuccessful
    }

    override fun reportUrl(message: ChatMessage): String? = ReportLinks.youtube(message.authorId)

    private companion object {
        const val FIND_ATTEMPTS = 20
        const val FIND_INTERVAL_MS = 15_000L
    }
}
