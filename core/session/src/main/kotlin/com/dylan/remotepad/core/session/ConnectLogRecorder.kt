package com.dylan.remotepad.core.session

import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * 一輪日誌的內容與整理規則（純邏輯，不碰執行緒）。
 *
 * 兩條整理規則：
 * - **連續同種事件只留一行**：打洞時主機會連打十幾個探測封包，每個都會產生一次
 *   「主機回應了」，全刷出來就把前面真正有資訊的幾行擠掉。前一行沒有 detail 而這一行有時，
 *   把 detail 補到前一行上（「Responding to request」之後緊接著才是帶位址的那一句）。
 * - **原始 log 只留最近 [rawCap] 行**：失敗時最有用的是最後那一段。
 */
class ConnectLogBook(
    val startedAtMs: Long,
    private val rawCap: Int = RAW_CAP,
) {
    private val entries = ArrayList<ConnectLogEntry>()
    private val raw = ArrayDeque<ConnectRawLine>()

    /** 加一行事件；被去重吃掉時回 false。detail 裡的公網 IPv4 一律遮罩。 */
    fun add(elapsedMs: Long, kind: ConnectLogKind, detail: String?): Boolean {
        val masked = detail?.let(IpMasking::mask)
        val last = entries.lastOrNull()
        if (last != null && last.kind == kind) {
            if (last.detail == null && masked != null) {
                entries[entries.lastIndex] = last.copy(detail = masked)
                return true
            }
            return false
        }
        entries += ConnectLogEntry(elapsedMs.coerceAtLeast(0), kind, masked)
        return true
    }

    fun addRaw(elapsedMs: Long, text: String) {
        raw.addLast(ConnectRawLine(elapsedMs.coerceAtLeast(0), text))
        while (raw.size > rawCap) raw.removeFirst()
    }

    fun snapshot(): ConnectLogSnapshot = ConnectLogSnapshot(
        startedAtMs = startedAtMs,
        entries = entries.toList(),
        raw = raw.toList(),
    )

    companion object {
        const val RAW_CAP: Int = 200
    }
}

/**
 * 一輪連線（免 PIN 註冊或遠端連線）的即時日誌，給等待頁顯示（docs/16 §9）。
 *
 * ## 用法
 *
 * ```
 * val recorder = ConnectLogRecorder()
 * recorder.start()
 * launch { recorder.snapshot.collect { ui.log = it } }
 * try { opener.open(..., log = recorder) } finally { withContext(NonCancellable) { recorder.stop() } }
 * ```
 *
 * ## 兩個事件來源、一條隊列
 *
 * Kotlin 端的步驟（token、NAT、UPnP、重試、註冊結果）用 [add] 直接記；原生 log 經
 * [NativeLogTap] 逐行進來再交給 [NativeLogInterpreter] 解讀。兩者都先塞進同一條 [Channel]，
 * 由一個背景協程依序處理——這樣原生執行緒上的回呼只做一次入隊、不做字串比對，
 * 而且事件的先後順序就是發生的先後順序（失敗那一行不會排到它之前的原生 log 前面）。
 *
 * ## 原生 log 出口的引用計數
 *
 * [start] 掛監聽者、[stop] 拿掉，出口的設與撤由 [NativeLog] 以監聽者數量計數。
 * 註冊剛結束、串流頁的遠端連線緊接著開始時兩輪會重疊，不會互相把出口拆掉。
 *
 * ## 生命週期
 *
 * [stop] 之後快照凍結（之後的 [add] 與原生 log 都不再進來），但 [snapshot] 的最後值一直留著，
 * 失敗或取消之後使用者還能展開來看。每一輪要用新的實例。
 */
class ConnectLogRecorder(
    private val tap: NativeLogTap = NativeLog,
    private val clock: () -> Long = { SystemClock.elapsedRealtime() },
) {
    private sealed interface Item {
        data class Step(val elapsedMs: Long, val kind: ConnectLogKind, val detail: String?) : Item
        data class Line(val elapsedMs: Long, val level: LogLevel, val message: String) : Item
    }

    private val lock = Any()
    private var started = false
    private var stopped = false

    @Volatile
    private var startedAt: Long = clock()

    private var book = ConnectLogBook(startedAt)
    private val _snapshot = MutableStateFlow(book.snapshot())

    /** 目前的快照；[stop] 之後停在最後一個值。 */
    val snapshot: StateFlow<ConnectLogSnapshot> = _snapshot.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /**
     * 塞爆時丟最舊的：寫 log 的是原生執行緒，這裡絕不能讓它阻塞。容量遠大於一輪會產生的行數
     * （實測一次成功的註冊約四五十行 INFO）。
     */
    private val queue = Channel<Item>(capacity = QUEUE_CAPACITY, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private var consumer: Job? = null

    private val listener = NativeLogListener { level, message ->
        queue.trySend(Item.Line(clock() - startedAt, level, message))
    }

    /** 開始這一輪：歸零計時、掛上原生 log。重複呼叫無效。 */
    fun start() {
        synchronized(lock) {
            if (started || stopped) return
            started = true
            startedAt = clock()
            book = ConnectLogBook(startedAt)
            _snapshot.value = book.snapshot()
            consumer = scope.launch {
                for (item in queue) handle(item)
            }
        }
        tap.addListener(listener)
    }

    /** Kotlin 端自己的步驟。還沒 [start] 或已經 [stop] 時忽略。 */
    fun add(kind: ConnectLogKind, detail: String? = null) {
        synchronized(lock) {
            if (!started || stopped) return
        }
        queue.trySend(Item.Step(clock() - startedAt, kind, detail))
    }

    /**
     * 結束這一輪：拿掉原生 log、把已經入隊的處理完，快照凍結。可以重複呼叫。
     *
     * suspend 是為了「等隊列清空」：呼叫端緊接著讀 [snapshot] 的最終值時，最後那幾行已經在裡面了。
     * 取消路徑上要包在 `NonCancellable` 裡呼叫。
     */
    suspend fun stop() {
        val job = synchronized(lock) {
            if (stopped) return
            stopped = true
            consumer
        }
        tap.removeListener(listener)
        queue.close()
        job?.join()
        scope.cancel()
    }

    private fun handle(item: Item) {
        when (item) {
            is Item.Step -> if (!book.add(item.elapsedMs, item.kind, item.detail)) return
            is Item.Line -> {
                NativeLogInterpreter.rawLines(item.level, item.message).forEach { book.addRaw(item.elapsedMs, it) }
                if (item.level != LogLevel.VERBOSE && item.level != LogLevel.DEBUG) {
                    NativeLogInterpreter.interpret(item.message)?.let { event ->
                        book.add(item.elapsedMs, event.kind, event.detail)
                    }
                }
            }
        }
        _snapshot.value = book.snapshot()
    }

    private companion object {
        const val QUEUE_CAPACITY = 1024
    }
}
