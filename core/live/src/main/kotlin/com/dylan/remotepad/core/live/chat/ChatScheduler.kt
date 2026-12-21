package com.dylan.remotepad.core.live.chat

import android.util.Log
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/**
 * 聊天室這一塊的單一執行緒（docs/28 L7）。EventSub 的狀態機、總管的狀態、聊天疊加的排版與繪製
 * 都在這條執行緒上跑，所以內部不用鎖；OkHttp 的回呼一律先 post 過來。
 *
 * 抽成介面是為了讓狀態機在 JVM 測試裡用假時鐘一步一步推。
 */
internal interface ChatScheduler {
    fun nowMs(): Long
    fun post(task: () -> Unit)

    /** 回傳的 [ChatCancellable] 在本執行緒上取消後保證不會再執行。 */
    fun postDelayed(delayMs: Long, task: () -> Unit): ChatCancellable
}

internal fun interface ChatCancellable {
    fun cancel()
}

/** 單一 daemon 執行緒的實作。整個 app 共用一個（閒著時只是一條睡著的執行緒）。 */
internal class ExecutorChatScheduler : ChatScheduler {

    private val executor = ScheduledThreadPoolExecutor(1) { r ->
        Thread(r, "live-chat").apply { isDaemon = true }
    }.apply {
        // 取消的延遲工作立刻移出佇列，不然一場直播幾千個 keepalive 計時器會堆在裡面
        removeOnCancelPolicy = true
    }

    /** 給協程用：總管的收集與繪製都派到這條執行緒。 */
    val dispatcher: CoroutineDispatcher = executor.asCoroutineDispatcher()

    override fun nowMs(): Long = System.nanoTime() / 1_000_000L

    override fun post(task: () -> Unit) {
        executor.execute(guard(task))
    }

    override fun postDelayed(delayMs: Long, task: () -> Unit): ChatCancellable {
        var cancelled = false
        val future = executor.schedule(
            { if (!cancelled) guard(task).run() },
            delayMs.coerceAtLeast(0L),
            TimeUnit.MILLISECONDS,
        )
        return ChatCancellable {
            cancelled = true
            future.cancel(false)
        }
    }

    /** 一個工作丟例外不能把整條執行緒（以及之後所有聊天室工作）帶走。 */
    private fun guard(task: () -> Unit) = Runnable {
        try {
            task()
        } catch (e: Exception) {
            Log.w(TAG, "chat task threw: ${e.javaClass.simpleName}")
        }
    }

    private companion object {
        const val TAG = "LiveChat"
    }
}

/** 聊天室的 log 出口。只准寫狀態與錯誤碼，不准帶聊天內容、作者、頻道名或 token。 */
internal fun interface ChatLog {
    fun log(message: String)

    companion object {
        val ANDROID = ChatLog { Log.i("LiveChat", it) }
        val NONE = ChatLog { }
    }
}

/**
 * 斷線重連的指數退避：1、2、4…秒，上限 60 秒，加 ±20% 抖動（很多人同時被 Twitch 踢下線時不要同一秒擠回去）。
 * 連上並訂閱成功後 [reset]。
 */
internal class ChatBackoff(
    private val initialMs: Long = 1_000L,
    private val maxMs: Long = 60_000L,
    private val jitter: Double = 0.2,
    private val random: Random = Random.Default,
) {
    var attempt: Int = 0
        private set

    fun nextDelayMs(): Long {
        val base = (initialMs shl attempt.coerceAtMost(16)).coerceAtMost(maxMs)
        attempt++
        if (jitter <= 0.0) return base
        val spread = base * jitter
        return (base + (random.nextDouble() * 2 - 1) * spread).toLong().coerceAtLeast(0L)
    }

    fun reset() {
        attempt = 0
    }
}
