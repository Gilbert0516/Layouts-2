package com.dylan.remotepad.core.live.engine

import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlin.coroutines.CoroutineContext

/**
 * 引擎的單一執行緒（docs/28 §7.6 的推流狀態機）。
 *
 * 引擎所有狀態只在這條執行緒上讀寫，對外方法只是丟任務進來，所以狀態轉移之間不用鎖。
 * 收在介面後面是為了讓 JVM 單元測試用虛擬時間跑整個狀態機（重連退避、3 分鐘倒數）。
 */
interface EngineScheduler {

    fun post(task: () -> Unit)

    /** 回傳的 [Cancellable] 取消後保證不會再執行（在引擎執行緒上取消時）。 */
    fun postDelayed(delayMs: Long, task: () -> Unit): Cancellable

    /** 單調時鐘（毫秒），`SystemClock.elapsedRealtime()`；跟 `LiveState.Active.startedAtElapsedMs` 同一把尺。 */
    fun nowMs(): Long

    fun isEngineThread(): Boolean
}

fun interface Cancellable {
    fun cancel()
}

/** 引擎的 log 出口；JVM 測試換成 println 或丟掉（`android.util.Log` 在單元測試裡不能呼叫）。 */
fun interface EngineLog {
    fun log(message: String)
}

/**
 * 引擎要做的阻塞 I/O（錄影收尾寫 moov、更新 MediaStore）丟到這裡，做完自己 post 回引擎執行緒。
 * 引擎執行緒上還有推流狀態機與重連計時，卡一秒就整條慢一秒。收在介面後面是為了讓 JVM 測試控制它什麼時候做完。
 */
fun interface LiveBlockingIo {
    fun execute(task: () -> Unit)
}

/** 正式環境：一條 IO 執行緒依序做（同一場的幾個錄影檔收尾不必搶著並行寫 MediaStore）。 */
internal class DispatcherBlockingIo : LiveBlockingIo {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

    override fun execute(task: () -> Unit) {
        scope.launch { task() }
    }
}

/** 讓引擎的協程（目的地查詢、收 StateFlow）也跑在引擎執行緒上。 */
internal class EngineDispatcher(private val scheduler: EngineScheduler) : CoroutineDispatcher() {
    override fun dispatch(context: CoroutineContext, block: Runnable) {
        scheduler.post { block.run() }
    }
}

/** 正式環境：一條 [HandlerThread]。引擎是 app 單例，執行緒跟 process 同壽，不 quit。 */
internal class HandlerEngineScheduler(name: String = "LiveEngine") : EngineScheduler {

    private val thread = HandlerThread(name).apply { start() }
    private val handler = Handler(thread.looper)

    override fun post(task: () -> Unit) {
        handler.post(task)
    }

    override fun postDelayed(delayMs: Long, task: () -> Unit): Cancellable {
        val runnable = Runnable { task() }
        handler.postDelayed(runnable, delayMs.coerceAtLeast(0))
        return Cancellable { handler.removeCallbacks(runnable) }
    }

    override fun nowMs(): Long = SystemClock.elapsedRealtime()

    override fun isEngineThread(): Boolean = Looper.myLooper() == thread.looper
}

internal object AndroidEngineLog : EngineLog {
    override fun log(message: String) {
        Log.i("LiveEngine", message)
    }
}
