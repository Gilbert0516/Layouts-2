package com.dylan.remotepad.feature.live.chat

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dylan.remotepad.core.live.api.LiveController
import com.dylan.remotepad.core.live.api.LiveState
import com.dylan.remotepad.core.live.chat.ChatConnectionState
import com.dylan.remotepad.core.live.chat.ChatMessage
import com.dylan.remotepad.core.live.chat.LiveChatHub
import com.dylan.remotepad.core.live.platform.PlatformCatalog
import com.dylan.remotepad.core.live.platform.PlatformConnectors
import com.dylan.remotepad.feature.live.login.LoginUi
import com.dylan.remotepad.feature.live.login.OneClickLogin
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** 聊天分頁底下那一句提示。 */
sealed interface ChatNotice {
    /** 刪除、禁言、封鎖在平台那邊失敗。 */
    data class ActionFailed(val platformId: String) : ChatNotice

    data object SendFailed : ChatNotice

    /** 重新登入成功；這一場的聊天室不會自己重連（見 [LiveChatViewModel.relogin]）。 */
    data object ReloginDone : ChatNotice
}

/**
 * 直播面板的「聊天」分頁（docs/28 §5.4、§10 的 UGC 對策）。只轉述 [LiveChatHub]：
 * 訊息、連線狀態、條款同意、朗讀開關都在總管那邊，這裡只多一句「動作失敗」的提示與重新登入。
 *
 * 聊天內容與作者名不進 log、不進埋點（ChatContracts 的約定）。
 */
@HiltViewModel
class LiveChatViewModel @Inject constructor(
    private val hub: LiveChatHub,
    controller: LiveController,
    private val catalog: PlatformCatalog,
    connectors: PlatformConnectors,
) : ViewModel() {

    val recent: StateFlow<List<ChatMessage>> = hub.recent
    val connections: StateFlow<Map<String, ChatConnectionState>> = hub.connections
    val termsAccepted: StateFlow<Boolean> = hub.termsAccepted
    val readAloud: StateFlow<Boolean> = hub.readAloud

    /** 正在直播（聊天只在直播中有）。 */
    val live: StateFlow<Boolean> = controller.state
        .map { it is LiveState.Active }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), controller.state.value is LiveState.Active)

    private val _notice = MutableStateFlow<ChatNotice?>(null)
    val notice: StateFlow<ChatNotice?> = _notice.asStateFlow()
    private var noticeJob: Job? = null

    private val _sending = MutableStateFlow(false)
    val sending: StateFlow<Boolean> = _sending.asStateFlow()

    /** 聊天室回報 UNAUTHORIZED 時的「重新登入」。 */
    val login = OneClickLogin(viewModelScope, connectors)
    val loginState: StateFlow<LoginUi> = login.state

    fun platformName(platformId: String): String = catalog.byId(platformId)?.name ?: platformId

    fun canSignIn(platformId: String): Boolean = login.available(platformId)

    fun acceptTerms() = hub.acceptTerms()

    fun setReadAloud(on: Boolean) = hub.setReadAloud(on)

    /** @param onSent 送出成功時清掉輸入框 */
    fun send(text: String, onSent: () -> Unit) {
        val clean = text.trim()
        if (clean.isEmpty() || _sending.value) return
        _sending.value = true
        viewModelScope.launch {
            val ok = guarded { hub.send(clean) }
            _sending.value = false
            if (ok) onSent() else show(ChatNotice.SendFailed)
        }
    }

    fun delete(message: ChatMessage) = act(message) { hub.deleteMessage(message) }

    /** 禁言 10 分鐘（docs/28 §5.4 的管理動作）。 */
    fun timeout(message: ChatMessage) = act(message) { hub.timeout(message, TIMEOUT_SECONDS) }

    /** 封鎖（永久）：`timeout` 的 null 秒數。 */
    fun ban(message: ChatMessage) = act(message) { hub.timeout(message, null) }

    /** 只在我這裡隱藏：不經平台，不會失敗。 */
    fun hide(message: ChatMessage) = hub.blockLocally(message)

    /** 檢舉網址（現在兩個平台都是對方的個人頁）；null 時畫面不顯示檢舉。 */
    fun reportUrl(message: ChatMessage): String? = runCatching { hub.reportUrl(message) }.getOrNull()

    /**
     * 重新登入。帳號代號由平台的使用者 id 算出來，同一個人重新登入拿到的是同一個代號，目的地不用改；
     * 但這一場的聊天室連線已經停在 UNAUTHORIZED，總管沒有重連的入口（`LiveChatHub` 沒有 reconnect），
     * 要等下一場才會連上。提示裡照實講。
     */
    fun relogin(platformId: String) {
        login.start(platformId) { show(ChatNotice.ReloginDone, sticky = true) }
    }

    fun cancelLogin() = login.cancel()

    fun reopenLogin() = login.reopen()

    fun dismissNotice() {
        noticeJob?.cancel()
        _notice.value = null
    }

    private fun act(message: ChatMessage, block: suspend () -> Boolean) {
        viewModelScope.launch {
            if (!guarded(block)) show(ChatNotice.ActionFailed(message.platformId))
        }
    }

    private fun show(notice: ChatNotice, sticky: Boolean = false) {
        noticeJob?.cancel()
        _notice.value = notice
        if (!sticky) {
            noticeJob = viewModelScope.launch {
                delay(NOTICE_MS)
                if (_notice.value == notice) _notice.value = null
            }
        }
    }

    private suspend fun guarded(block: suspend () -> Boolean): Boolean = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        false
    }

    private companion object {
        const val TIMEOUT_SECONDS = 600
        const val NOTICE_MS = 6_000L
        const val STOP_TIMEOUT_MS = 5_000L
    }
}
