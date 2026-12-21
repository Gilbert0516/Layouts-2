package com.dylan.remotepad.core.session

import com.dylan.remotepad.core.session.jni.ChiakiNative
import com.dylan.remotepad.core.session.jni.NativeLogLevel
import com.dylan.remotepad.core.session.jni.NativeLogSink
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/** 原生層 log 等級。 */
enum class LogLevel(val mask: Int) {
    ERROR(NativeLogLevel.ERROR),
    WARNING(NativeLogLevel.WARNING),
    INFO(NativeLogLevel.INFO),
    VERBOSE(NativeLogLevel.VERBOSE),
    DEBUG(NativeLogLevel.DEBUG),
    ;

    companion object {
        /** 日常開發用的等級遮罩。 */
        const val MASK_DEFAULT: Int = NativeLogLevel.ERROR or NativeLogLevel.WARNING or NativeLogLevel.INFO

        /** 全開。 */
        const val MASK_ALL: Int = NativeLogLevel.ALL

        fun fromMask(mask: Int): LogLevel = entries.firstOrNull { it.mask == mask } ?: INFO
    }
}

/** 一行原生 log。 */
data class LogLine(
    val level: LogLevel,
    val message: String,
    val timestampMs: Long,
)

/** 逐行收原生 log 的監聽者；在原生執行緒上被呼叫，實作要快、不能阻塞。 */
fun interface NativeLogListener {
    fun onLine(level: LogLevel, message: String)
}

/** 「掛上／拿掉一個原生 log 監聽者」的能力；抽成介面是為了讓 [ConnectLogRecorder] 能在 JVM 上測。 */
interface NativeLogTap {
    fun addListener(listener: NativeLogListener)
    fun removeListener(listener: NativeLogListener)
}

/**
 * 把原生層 log 接成 Flow，方便在真機上直接看。原生層同時仍會寫 logcat（VERBOSE 除外）。
 *
 * 三種用法並存：
 * - [install]／[uninstall]：開發面板那種「整個 App 期間一直開著」；
 * - [addListener]／[removeListener]：等待頁那種「這一輪連線期間才要」。以監聽者數量做引用計數，
 *   第一個掛上時才設原生 sink、最後一個拿掉時才撤掉，兩輪重疊（例如註冊剛結束、串流頁的連線又開始）
 *   不會互相把對方的出口拆掉；手動 [install] 過的話監聽者離開也不撤；
 * - [captureVerbose]：遠端連線打洞期間解析主機候選位址（[ConsoleObservationParser]）。
 *
 * ## VERBOSE 只給旁聽者
 *
 * VERBOSE 帶著整段 PSN JSON（含 token 與帳號）與封包 hexdump（含註冊金鑰），**原文絕不能落地或進 UI**。
 * 所以 VERBOSE 行只交給 [captureVerbose] 的旁聽者（由它們當場解析成結構化欄位後即丟），
 * 不進 [lines]、不交給 [addListener] 的監聽者；原生端也永遠不把 VERBOSE 寫進 logcat（jni_log.c）。
 * 即使開發面板用 [LogLevel.MASK_ALL] 安裝，VERBOSE 也一樣只走旁聽者這條。
 */
object NativeLog : NativeLogTap {

    /** 面板要顯示的行數上限，同時也是 replay 數量。 */
    const val REPLAY_LINES: Int = 200

    private val _lines = MutableSharedFlow<LogLine>(
        replay = REPLAY_LINES,
        extraBufferCapacity = 256,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /** 最近 [REPLAY_LINES] 行（不含 VERBOSE）。收集端不會在原生執行緒上。 */
    val lines: SharedFlow<LogLine> = _lines.asSharedFlow()

    private val listeners = CopyOnWriteArrayList<NativeLogListener>()

    /**
     * VERBOSE 旁聽者。存的是每次 [captureVerbose] 包出來的新物件，同一個 listener 旁聽兩次就是兩筆，
     * 各自的 [AutoCloseable] 只拿掉自己那一筆。
     */
    private val verboseListeners = CopyOnWriteArrayList<NativeLogListener>()

    /**
     * 原生端開機時的遮罩（jni_log.c `rp_log_init`：全開但不含 VERBOSE）。監聽者用的也是這一組，
     * 撤掉出口時同樣回到這一組——回到 [LogLevel.MASK_DEFAULT] 會順手把 logcat 的 DEBUG 關掉，
     * 等於「看過一次等待頁之後串流的 log 變少了」。DEBUG 行進到監聽者那邊會被濾掉。
     * VERBOSE 不在這裡面：旁聽時由原生端另外疊上去（`setVerboseCapture`）。
     */
    private val NATIVE_BASE_MASK: Int = NativeLogLevel.ALL and NativeLogLevel.VERBOSE.inv()

    /** 守 [manualInstalled]／[manualMask] 與「設／撤原生 sink、開關 VERBOSE 旁聽」這幾件事的順序。 */
    private val lock = Any()
    private var manualInstalled = false
    private var manualMask = NATIVE_BASE_MASK

    private val sink = object : NativeLogSink {
        override fun onLog(level: Int, message: String) {
            val parsed = LogLevel.fromMask(level)
            if (parsed == LogLevel.VERBOSE) {
                for (listener in verboseListeners) {
                    runCatching { listener.onLine(parsed, message) }
                }
                return
            }
            _lines.tryEmit(LogLine(parsed, message, System.currentTimeMillis()))
            for (listener in listeners) {
                // 監聽者丟例外不能讓原生回呼跟著丟（JNI 那一側只會清掉例外，但這一行後面的監聽者就收不到了）
                runCatching { listener.onLine(parsed, message) }
            }
        }
    }

    /** 安裝 log 出口。重複呼叫只是換等級遮罩。 */
    fun install(levelMask: Int = LogLevel.MASK_DEFAULT) {
        synchronized(lock) {
            manualInstalled = true
            manualMask = levelMask
            applySinkLocked()
        }
    }

    /** 移除 log 出口，之後只寫 logcat。還有監聽者或旁聽者掛著時保留出口，只恢復預設等級。 */
    fun uninstall() {
        synchronized(lock) {
            manualInstalled = false
            manualMask = NATIVE_BASE_MASK
            applySinkLocked()
        }
    }

    /**
     * 掛上一個監聽者。等級遮罩不含 VERBOSE（[NATIVE_BASE_MASK]）：
     * VERBOSE 會帶進整段 JSON 與封包 hexdump（含註冊回來的金鑰），等待頁用不到也不該收。
     */
    override fun addListener(listener: NativeLogListener) {
        synchronized(lock) {
            val wasEmpty = listeners.isEmpty()
            listeners.addIfAbsent(listener)
            if (wasEmpty) applySinkLocked()
        }
    }

    override fun removeListener(listener: NativeLogListener) {
        synchronized(lock) {
            if (!listeners.remove(listener)) return
            if (listeners.isEmpty()) applySinkLocked()
        }
    }

    /**
     * 旁聽 VERBOSE，直到回傳值被 [AutoCloseable.close]（可重複呼叫）。
     *
     * 以旁聽者數量做引用計數：第一個進來時裝上 sink 並請原生端疊上 VERBOSE，最後一個離開時拿掉。
     * [listener] 收到的是含 token 與金鑰的原文，只能當場解析出結構化欄位，**不得保存、顯示或寫檔**。
     * 回呼在原生執行緒上，可能同時來自打洞主執行緒與 WebSocket 執行緒，實作要自己同步。
     */
    fun captureVerbose(listener: NativeLogListener): AutoCloseable {
        // 包一層新物件：同一個 listener 旁聽兩次也是兩筆，close 只拿掉自己那一筆
        val entry = NativeLogListener { level, message -> listener.onLine(level, message) }
        synchronized(lock) {
            val wasEmpty = verboseListeners.isEmpty()
            verboseListeners.add(entry)
            if (wasEmpty) {
                // 先裝 sink 再開 VERBOSE：反過來的話中間那段 VERBOSE 行沒有出口，只是白算一次格式化
                applySinkLocked()
                // 舊版 .so 沒有這個符號時只是收不到 VERBOSE，旁聽者的登記照樣成立、照樣能 close
                runCatching { ChiakiNative.setVerboseCapture(true) }
            }
        }
        val closed = AtomicBoolean(false)
        return AutoCloseable {
            if (!closed.compareAndSet(false, true)) return@AutoCloseable
            synchronized(lock) {
                if (!verboseListeners.remove(entry)) return@synchronized
                if (verboseListeners.isEmpty()) {
                    runCatching { ChiakiNative.setVerboseCapture(false) }
                    applySinkLocked()
                }
            }
        }
    }

    /**
     * 依目前的使用者決定原生 sink 要不要裝著、base 遮罩是哪一組。呼叫端須持 [lock]。
     *
     * 手動 [install] 的遮罩優先；否則用 [NATIVE_BASE_MASK]。VERBOSE 旁聽的開關是另一條
     * （`setVerboseCapture`），原生端會把它疊在這裡給的 base 上，所以這裡換遮罩不會把旁聽關掉。
     */
    private fun applySinkLocked() {
        val needSink = manualInstalled || listeners.isNotEmpty() || verboseListeners.isNotEmpty()
        val mask = if (manualInstalled) manualMask else NATIVE_BASE_MASK
        ChiakiNative.setLogSink(if (needSink) sink else null, mask)
    }
}
