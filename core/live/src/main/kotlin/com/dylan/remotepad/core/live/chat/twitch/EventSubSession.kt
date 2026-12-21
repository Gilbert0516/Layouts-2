package com.dylan.remotepad.core.live.chat.twitch

import com.dylan.remotepad.core.live.chat.ChatBackoff
import com.dylan.remotepad.core.live.chat.ChatCancellable
import com.dylan.remotepad.core.live.chat.ChatLog
import com.dylan.remotepad.core.live.chat.ChatScheduler
import com.dylan.remotepad.core.live.chat.net.ChatSocket
import com.dylan.remotepad.core.live.chat.net.ChatSocketFactory
import kotlinx.serialization.json.JsonObject

/**
 * EventSub WebSocket 的連線狀態機（https://dev.twitch.tv/docs/eventsub/handling-websocket-events/，
 * 2026-11-16 核對）。純邏輯：socket 與時鐘都從外面給，JVM 測試可以一步一步推。
 *
 * 規則（每一條都對應文件裡的一句話）：
 * 1. 連上後第一個訊息是 welcome，帶 session id；要在 `keepalive_timeout_seconds` 內建好訂閱，
 *    否則伺服器用 4003 關掉。訂閱交給 [Delegate.onNeedSubscriptions]，做完呼叫 [onSubscribed]。
 * 2. 每個 notification 或 keepalive 都重設計時器；超過 keepalive 秒數什麼都沒收到就當作斷線。
 *    WebSocket 的 ping 不算（OkHttp 自己回 pong）。多給 [KEEPALIVE_GRACE_MS] 的寬限，避免網路抖一下就重連。
 * 3. `session_reconnect`：原樣用 reconnect_url 開新連線，**舊的留著**直到新連線的 welcome 到了才關；
 *    新連線自動帶著舊的訂閱，不用重訂。兩條同時送的那幾秒靠 message_id 去重。
 * 4. 真的斷線（不是 reconnect）：訂閱跟著失效、斷線期間的事件不會補送，所以要重連並重新訂閱，
 *    重連用指數退避。
 * 5. Twitch 至少送一次、可能重送，重送的 message_id 相同：用最近 [DEDUP_SIZE] 個 id 去重。
 *
 * 所有方法都要在 [scheduler] 的執行緒上呼叫；socket 的回呼會自己 post 回來。
 */
internal class EventSubSession(
    private val socketFactory: ChatSocketFactory,
    private val scheduler: ChatScheduler,
    private val delegate: Delegate,
    private val backoff: ChatBackoff = ChatBackoff(),
    private val log: ChatLog = ChatLog.NONE,
    private val baseUrl: String = DEFAULT_URL,
) {

    interface Delegate {
        /** 一條全新的連線拿到 session id，要開始建訂閱。 */
        fun onNeedSubscriptions(sessionId: String)
        fun onNotification(type: String, event: JsonObject, timestampMs: Long?)
        fun onRevocation(type: String, status: String)
        fun onPhaseChanged(phase: Phase)
    }

    enum class Phase {
        IDLE,

        /** 連線中，或等 welcome。 */
        CONNECTING,

        /** 拿到 welcome，訂閱建立中。 */
        SUBSCRIBING,

        /** 訂閱好了，事件會進來。換機器（reconnect）的過程也維持在這一階。 */
        LIVE,

        /** 斷了，等退避時間到再連。 */
        WAITING_RETRY,

        /** 被呼叫 [stop]，或訂閱遇到不可恢復的錯誤（授權）。 */
        STOPPED,
    }

    /** 結果交回 [onSubscribed]。 */
    enum class SubscribeOutcome {
        OK,

        /** 網路或伺服器暫時性錯誤：斷線重來。 */
        RETRY,

        /** 授權不夠或被撤銷：停下來，不重試。 */
        FATAL,
    }

    private inner class Conn(val serial: Int, val reconnect: Boolean) {
        var socket: ChatSocket? = null
        var sessionId: String? = null
        var keepaliveMs: Long = DEFAULT_KEEPALIVE_MS
        var timer: ChatCancellable? = null
        var dead = false
    }

    var phase: Phase = Phase.IDLE
        private set

    /** 目前主要那一條連線的 session id（測試與除錯用）。 */
    val sessionId: String? get() = primary?.sessionId

    private var primary: Conn? = null

    /** reconnect 時開的新連線，welcome 到了才變成 [primary]。 */
    private var pending: Conn? = null

    private var retryTimer: ChatCancellable? = null
    private var serial = 0
    private val seenIds = LinkedHashSet<String>()

    fun start() {
        if (phase != Phase.IDLE && phase != Phase.STOPPED) return
        backoff.reset()
        openFresh()
    }

    fun stop() {
        setPhase(Phase.STOPPED)
        retryTimer?.cancel()
        retryTimer = null
        kill(primary)
        kill(pending)
        primary = null
        pending = null
        seenIds.clear()
    }

    /**
     * 訂閱做完了。[sessionId] 對不上目前的連線（期間已經斷線重連過）就丟掉：那批訂閱綁的是舊 session，
     * 新 session 會自己再來一輪。
     */
    fun onSubscribed(sessionId: String, outcome: SubscribeOutcome) {
        val conn = primary ?: return
        if (phase != Phase.SUBSCRIBING || conn.sessionId != sessionId) return
        when (outcome) {
            SubscribeOutcome.OK -> {
                backoff.reset()
                setPhase(Phase.LIVE)
            }
            SubscribeOutcome.RETRY -> {
                log.log("eventsub subscribe failed, retrying")
                lost(conn)
            }
            SubscribeOutcome.FATAL -> {
                log.log("eventsub subscribe not authorized")
                stop()
            }
        }
    }

    // ---- 連線 ----

    private fun openFresh() {
        retryTimer = null
        setPhase(Phase.CONNECTING)
        primary = open(baseUrl, reconnect = false)
    }

    private fun open(url: String, reconnect: Boolean): Conn {
        val conn = Conn(++serial, reconnect)
        val listener = object : ChatSocketFactory.Listener {
            override fun onText(text: String) = scheduler.post { onText(conn, text) }
            override fun onClosed(code: Int) = scheduler.post { onSocketGone(conn, code) }
            override fun onFailure() = scheduler.post { onSocketGone(conn, null) }
        }
        // welcome 也要在期限內到：連上了但伺服器一直不說話，跟 keepalive 逾時一樣處理
        conn.timer = scheduler.postDelayed(WELCOME_TIMEOUT_MS) { onKeepaliveTimeout(conn) }
        conn.socket = socketFactory.open(url, listener)
        return conn
    }

    private fun onText(conn: Conn, text: String) {
        if (conn.dead) return
        when (val frame = EventSubParser.parse(text)) {
            is EventSubFrame.Welcome -> onWelcome(conn, frame)

            is EventSubFrame.Keepalive -> armKeepalive(conn)

            is EventSubFrame.Notification -> {
                armKeepalive(conn)
                if (isDuplicate(frame.messageId)) return
                delegate.onNotification(frame.subscriptionType, frame.event, frame.timestampMs)
            }

            is EventSubFrame.Reconnect -> {
                armKeepalive(conn)
                // 只理主要連線的 reconnect；新連線還沒 welcome 前又來一次（不該發生）就忽略
                if (conn === primary && pending == null) {
                    log.log("eventsub reconnect requested")
                    pending = open(frame.reconnectUrl, reconnect = true)
                }
            }

            is EventSubFrame.Revocation -> {
                if (isDuplicate(frame.messageId)) return
                delegate.onRevocation(frame.subscriptionType, frame.status)
            }

            is EventSubFrame.Unknown -> armKeepalive(conn)
        }
    }

    private fun onWelcome(conn: Conn, frame: EventSubFrame.Welcome) {
        conn.sessionId = frame.sessionId
        conn.keepaliveMs = frame.keepaliveSec * 1000L
        armKeepalive(conn)
        if (conn === pending) {
            // 新機器準備好了：訂閱已經帶過來，關掉舊連線即可
            val old = primary
            primary = conn
            pending = null
            kill(old)
            log.log("eventsub reconnected")
            if (phase != Phase.LIVE) setPhase(Phase.LIVE)
            return
        }
        if (conn !== primary) return
        setPhase(Phase.SUBSCRIBING)
        delegate.onNeedSubscriptions(frame.sessionId)
    }

    private fun armKeepalive(conn: Conn) {
        if (conn.dead) return
        conn.timer?.cancel()
        conn.timer = scheduler.postDelayed(conn.keepaliveMs + KEEPALIVE_GRACE_MS) { onKeepaliveTimeout(conn) }
    }

    private fun onKeepaliveTimeout(conn: Conn) {
        if (conn.dead) return
        log.log("eventsub keepalive timeout")
        lost(conn)
    }

    private fun onSocketGone(conn: Conn, code: Int?) {
        if (conn.dead) return
        log.log("eventsub socket closed: ${code ?: "failure"}")
        lost(conn)
    }

    /** 一條連線沒了。 */
    private fun lost(conn: Conn) {
        if (conn.dead || phase == Phase.STOPPED) return
        kill(conn)
        when {
            conn === pending -> {
                // 新機器連不上：舊連線再過幾秒也會被關，與其等它不如現在就從頭來（重新訂閱）
                pending = null
                kill(primary)
                primary = null
                scheduleRetry()
            }

            conn === primary && pending != null -> {
                // 舊連線先被關了（4004 寬限到期、或我們晚了一步）：等新連線的 welcome，它自己有逾時
                primary = null
            }

            conn === primary -> {
                primary = null
                scheduleRetry()
            }
        }
    }

    private fun scheduleRetry() {
        if (phase == Phase.STOPPED) return
        setPhase(Phase.WAITING_RETRY)
        val delay = backoff.nextDelayMs()
        retryTimer?.cancel()
        retryTimer = scheduler.postDelayed(delay) {
            if (phase == Phase.WAITING_RETRY) openFresh()
        }
    }

    private fun kill(conn: Conn?) {
        conn ?: return
        if (conn.dead) return
        // 先標記再關：OkHttp 的 cancel 會同步回呼 onFailure，這時要能認出是自己關的
        conn.dead = true
        conn.timer?.cancel()
        conn.timer = null
        try {
            conn.socket?.close()
        } catch (_: Exception) {
        }
        conn.socket = null
    }

    private fun isDuplicate(id: String?): Boolean {
        id ?: return false
        if (!seenIds.add(id)) return true
        if (seenIds.size > DEDUP_SIZE) {
            val it = seenIds.iterator()
            it.next()
            it.remove()
        }
        return false
    }

    private fun setPhase(next: Phase) {
        if (phase == next) return
        phase = next
        delegate.onPhaseChanged(next)
    }

    companion object {
        /**
         * 要求 30 秒的 keepalive（可選 10 到 600）。比預設的 10 秒寬：訂閱期限跟著變 30 秒，手機網路慢、
         * 要建 10 個訂閱時不會被 4003 踢掉；斷線偵測慢一點但聊天室晚幾十秒發現斷線可以接受。
         */
        const val KEEPALIVE_SEC = 30
        const val DEFAULT_URL = "wss://eventsub.wss.twitch.tv/ws?keepalive_timeout_seconds=$KEEPALIVE_SEC"
        const val DEFAULT_KEEPALIVE_MS = KEEPALIVE_SEC * 1000L
        const val KEEPALIVE_GRACE_MS = 5_000L
        const val WELCOME_TIMEOUT_MS = 20_000L
        const val DEDUP_SIZE = 512
    }
}
