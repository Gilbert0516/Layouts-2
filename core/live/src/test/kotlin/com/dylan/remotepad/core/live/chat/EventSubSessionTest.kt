package com.dylan.remotepad.core.live.chat

import com.dylan.remotepad.core.live.chat.twitch.EventSubSession
import com.dylan.remotepad.core.live.chat.twitch.EventSubSession.Phase
import com.dylan.remotepad.core.live.chat.twitch.EventSubSession.SubscribeOutcome
import kotlinx.serialization.json.JsonObject
import org.junit.Before
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * EventSub 連線狀態機：welcome → 訂閱 → 收事件；keepalive 逾時與斷線的退避重連；
 * `session_reconnect` 的「先連新的、welcome 到了才關舊的、不重訂」；message_id 去重。
 */
class EventSubSessionTest {

    private lateinit var scheduler: FakeChatScheduler
    private lateinit var sockets: FakeSocketFactory
    private lateinit var session: EventSubSession

    private val needSubs = ArrayList<String>()
    private val notifications = ArrayList<String>()
    private val revocations = ArrayList<Pair<String, String>>()
    private val phases = ArrayList<Phase>()

    @Before
    fun setUp() {
        scheduler = FakeChatScheduler()
        sockets = FakeSocketFactory()
        session = EventSubSession(
            socketFactory = sockets,
            scheduler = scheduler,
            backoff = ChatBackoff(initialMs = 1_000, maxMs = 8_000, jitter = 0.0),
            delegate = object : EventSubSession.Delegate {
                override fun onNeedSubscriptions(sessionId: String) {
                    needSubs += sessionId
                }

                override fun onNotification(type: String, event: JsonObject, timestampMs: Long?) {
                    notifications += type
                }

                override fun onRevocation(type: String, status: String) {
                    revocations += type to status
                }

                override fun onPhaseChanged(phase: Phase) {
                    phases += phase
                }
            },
        )
    }

    /** 連上、welcome、訂閱成功。 */
    private fun goLive(sessionId: String = "s1", keepalive: Int = 10): FakeSocketFactory.Sock {
        session.start()
        val sock = sockets.last
        sock.text(EventSubSamples.welcome(sessionId, keepalive, messageId = "w-$sessionId"))
        scheduler.runPending()
        session.onSubscribed(sessionId, SubscribeOutcome.OK)
        return sock
    }

    @Test
    fun welcomeThenSubscribeThenLive() {
        session.start()
        assertEquals(Phase.CONNECTING, session.phase)
        assertEquals(1, sockets.opened.size)
        assertEquals(EventSubSession.DEFAULT_URL, sockets.last.url)
        assertTrue("keepalive_timeout_seconds=30" in sockets.last.url)

        sockets.last.text(EventSubSamples.welcome("s1"))
        scheduler.runPending()
        assertEquals(Phase.SUBSCRIBING, session.phase)
        assertEquals(listOf("s1"), needSubs)

        session.onSubscribed("s1", SubscribeOutcome.OK)
        assertEquals(Phase.LIVE, session.phase)

        sockets.last.text(EventSubSamples.followNotification())
        scheduler.runPending()
        assertEquals(listOf("channel.follow"), notifications)
    }

    @Test
    fun duplicateMessageIdDeliveredOnce() {
        val sock = goLive()
        sock.text(EventSubSamples.followNotification("dup"))
        sock.text(EventSubSamples.followNotification("dup"))
        sock.text(EventSubSamples.followNotification("other"))
        scheduler.runPending()
        assertEquals(2, notifications.size)
    }

    @Test
    fun keepaliveResetsTimer() {
        val sock = goLive(keepalive = 10)
        // 每 9 秒來一次 keepalive，跑 60 秒都不該斷
        repeat(6) {
            scheduler.advance(9_000)
            sock.text(EventSubSamples.keepalive("k$it"))
            scheduler.runPending()
        }
        assertEquals(Phase.LIVE, session.phase)
        assertFalse(sock.closed)
        assertEquals(1, sockets.opened.size)
    }

    @Test
    fun keepaliveTimeoutReconnectsAndResubscribesWithBackoff() {
        val first = goLive(keepalive = 10)
        // 10 秒 keepalive＋5 秒寬限內沒收到東西
        scheduler.advance(10_000 + EventSubSession.KEEPALIVE_GRACE_MS - 1)
        assertEquals(Phase.LIVE, session.phase)
        scheduler.advance(1)
        assertTrue(first.closed)
        assertEquals(Phase.WAITING_RETRY, session.phase)

        // 第一次退避 1 秒
        scheduler.advance(999)
        assertEquals(1, sockets.opened.size)
        scheduler.advance(1)
        assertEquals(2, sockets.opened.size)
        assertEquals(EventSubSession.DEFAULT_URL, sockets.last.url)

        // 新連線要重新訂閱（斷線後訂閱失效）
        sockets.last.text(EventSubSamples.welcome("s2", messageId = "w2"))
        scheduler.runPending()
        assertEquals(listOf("s1", "s2"), needSubs)
    }

    @Test
    fun backoffGrowsUntilSuccessThenResets() {
        session.start()
        val delays = ArrayList<Long>()
        repeat(5) {
            val before = scheduler.now
            sockets.last.drop()
            scheduler.runPending()
            assertEquals(Phase.WAITING_RETRY, session.phase)
            val count = sockets.opened.size
            while (sockets.opened.size == count) scheduler.advance(100)
            delays += scheduler.now - before
        }
        assertEquals(listOf(1_000L, 2_000L, 4_000L, 8_000L, 8_000L), delays)

        // 成功一次之後退避歸零
        sockets.last.text(EventSubSamples.welcome("ok", messageId = "wok"))
        scheduler.runPending()
        session.onSubscribed("ok", SubscribeOutcome.OK)
        val before = scheduler.now
        sockets.last.drop(4006)
        scheduler.runPending()
        val count = sockets.opened.size
        while (sockets.opened.size == count) scheduler.advance(100)
        assertEquals(1_000L, scheduler.now - before)
    }

    @Test
    fun welcomeNeverArrives() {
        session.start()
        scheduler.advance(EventSubSession.WELCOME_TIMEOUT_MS)
        assertTrue(sockets.last.closed)
        assertEquals(Phase.WAITING_RETRY, session.phase)
    }

    @Test
    fun reconnectKeepsOldUntilNewWelcomeAndDoesNotResubscribe() {
        val old = goLive("s1")
        old.text(EventSubSamples.reconnect("wss://edge-2.example/ws?token=abc"))
        scheduler.runPending()
        assertEquals(2, sockets.opened.size)
        val fresh = sockets.last
        assertEquals("wss://edge-2.example/ws?token=abc", fresh.url)
        assertFalse(old.closed)
        assertEquals(Phase.LIVE, session.phase)

        // 交接期間舊連線照樣送事件
        old.text(EventSubSamples.followNotification("during-handover"))
        scheduler.runPending()
        assertEquals(1, notifications.size)

        fresh.text(EventSubSamples.welcome("s1-new", messageId = "w-new"))
        scheduler.runPending()
        assertTrue(old.closed)
        assertFalse(fresh.closed)
        assertEquals(Phase.LIVE, session.phase)
        // 訂閱跟著過來，不用重訂
        assertEquals(listOf("s1"), needSubs)
        assertEquals("s1-new", session.sessionId)

        // 兩條連線都送過同一則：只算一次
        fresh.text(EventSubSamples.followNotification("during-handover"))
        fresh.text(EventSubSamples.followNotification("after"))
        scheduler.runPending()
        assertEquals(2, notifications.size)

        // 舊連線被關之後才到的回呼不影響任何事
        old.drop(4004)
        scheduler.runPending()
        assertEquals(Phase.LIVE, session.phase)
        assertEquals(2, sockets.opened.size)
    }

    @Test
    fun oldClosedBeforeNewWelcomeStillSwitchesOver() {
        val old = goLive("s1")
        old.text(EventSubSamples.reconnect("wss://edge-2.example/ws"))
        scheduler.runPending()
        val fresh = sockets.last
        old.drop(4004)
        scheduler.runPending()
        // 沒有開第三條，也沒有進退避：等新連線
        assertEquals(2, sockets.opened.size)
        fresh.text(EventSubSamples.welcome("s2", messageId = "w2"))
        scheduler.runPending()
        assertEquals(Phase.LIVE, session.phase)
        assertEquals(listOf("s1"), needSubs)
    }

    @Test
    fun reconnectTargetFailsFallsBackToFreshConnect() {
        val old = goLive("s1")
        old.text(EventSubSamples.reconnect("wss://bad.example/ws"))
        scheduler.runPending()
        sockets.last.drop(4007)
        scheduler.runPending()
        assertTrue(old.closed)
        assertEquals(Phase.WAITING_RETRY, session.phase)
        scheduler.advance(1_000)
        assertEquals(EventSubSession.DEFAULT_URL, sockets.last.url)
        sockets.last.text(EventSubSamples.welcome("s3", messageId = "w3"))
        scheduler.runPending()
        assertEquals(listOf("s1", "s3"), needSubs)
    }

    @Test
    fun subscribeRetryReconnects() {
        session.start()
        sockets.last.text(EventSubSamples.welcome("s1"))
        scheduler.runPending()
        session.onSubscribed("s1", SubscribeOutcome.RETRY)
        assertTrue(sockets.last.closed)
        assertEquals(Phase.WAITING_RETRY, session.phase)
    }

    @Test
    fun subscribeFatalStops() {
        session.start()
        sockets.last.text(EventSubSamples.welcome("s1"))
        scheduler.runPending()
        session.onSubscribed("s1", SubscribeOutcome.FATAL)
        assertEquals(Phase.STOPPED, session.phase)
        scheduler.advance(120_000)
        assertEquals(1, sockets.opened.size)
    }

    @Test
    fun staleSubscribeResultIgnored() {
        session.start()
        sockets.last.text(EventSubSamples.welcome("s1"))
        scheduler.runPending()
        // 訂閱還沒回來就斷線重連了
        sockets.last.drop()
        scheduler.runPending()
        scheduler.advance(1_000)
        sockets.last.text(EventSubSamples.welcome("s2", messageId = "w2"))
        scheduler.runPending()
        session.onSubscribed("s1", SubscribeOutcome.OK)
        assertEquals(Phase.SUBSCRIBING, session.phase)
        session.onSubscribed("s2", SubscribeOutcome.OK)
        assertEquals(Phase.LIVE, session.phase)
    }

    @Test
    fun revocationForwarded() {
        val sock = goLive()
        sock.text(EventSubSamples.revocation)
        scheduler.runPending()
        assertEquals(listOf("channel.follow" to "authorization_revoked"), revocations)
    }

    @Test
    fun stopClosesEverythingAndIgnoresLateCallbacks() {
        val sock = goLive()
        session.stop()
        assertTrue(sock.closed)
        sock.text(EventSubSamples.followNotification("late"))
        sock.drop()
        scheduler.advance(120_000)
        assertTrue(notifications.isEmpty())
        assertEquals(1, sockets.opened.size)
        assertEquals(Phase.STOPPED, session.phase)
        assertEquals(0, scheduler.pendingTimers)
    }
}
