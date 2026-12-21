package com.dylan.remotepad.core.session

import com.dylan.remotepad.core.session.jni.ChiakiNative
import com.dylan.remotepad.core.session.jni.CreateResult
import com.dylan.remotepad.core.session.jni.NATIVE_CONSOLE_UID_SIZE
import com.dylan.remotepad.core.session.jni.NativeHolepunchConsoleType
import com.dylan.remotepad.core.session.jni.NativeHolepunchPortType
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/** 目標主機世代（ChiakiHolepunchConsoleType）。 */
enum class HolepunchConsoleType(internal val nativeValue: Int) {
    PS4(NativeHolepunchConsoleType.PS4),
    PS5(NativeHolepunchConsoleType.PS5),
}

/**
 * 打洞的階段，對應 07 §9.1 的四步進度裡第 2 到第 4 步的前半。
 *
 * 第 4 步的後半（DATA 通道）發生在 [RemoteSession.start] 內部，由
 * [SessionEvent.HolepunchProgress] 回報，不在這裡。
 */
enum class HolepunchStage {
    IDLE,
    /** 在 PSN 上建立遠端會話，逾時約 30 秒。 */
    CREATING_SESSION,
    /** 產生 CTRL 通道的 OFFER 訊息。 */
    CREATING_OFFER,
    /** 指定主機並開始會話，逾時約 30 秒。 */
    STARTING_SESSION,
    /** 打 CTRL 洞，最多重試 20 次——這一步最久，也是對稱 NAT 會失敗的地方。 */
    PUNCHING_CONTROL,
    /** CTRL 通道打通，可以把 session 交給 [RemoteSession] 了。 */
    CONTROL_READY,
}

/** [HolepunchSession.discoverUpnp] 的結果。 */
enum class UpnpDiscovery {
    /** 路由器有 IGD，原生端會在建立 OFFER 時順手開埠映射。 */
    FOUND,

    /** 沒有回應（含 7 秒逾時）；可以記進這個網路的負面快取。 */
    NOT_FOUND,

    /** 判斷不出來；不要據此快取。 */
    UNKNOWN,
}

/** 打洞過程中量到的埠分配行為（07 §3.6）。 */
data class StunAllocation(
    /** 外部埠的增量；<= 0 代表量不到固定增量（上游未取樣時是 -1）。 */
    val increment: Int,
    /** 外部埠是否看起來隨機分配。 */
    val random: Boolean,
) {
    /**
     * 要不要打開埠猜測。
     *
     * **只有隨機分配才算需要**，與 `NatProfile.needsPortGuessing`（core-net）同一個口徑
     * （10 §4 R3）。這兩處先前不一致：這裡把 `increment <= 0` 也當成要開。
     *
     * `increment <= 0`（含上游 `chiaki_holepunch_session_get_stun_allocation` 在還沒量到時
     * 給的預設值 -1）代表的是「**量不到**」，不是「隨機」——會話還沒走到取樣那一步、
     * 或兩次取樣落在同一個埠，都會是這個值。把量不到當成隨機，等於每次連線都盲目開埠猜測，
     * 而那要開 250 個 socket（上游 `RANDOM_ALLOCATION_SOCKS_NUMBER`），低階機吃不消。
     * 07 §16 決策 4 的原則正好相反：**量不到就先不開**，首次打洞失敗再自動重試一次並打開。
     */
    val needsPortGuessing: Boolean get() = random
}

/**
 * PSN 打洞會話的生命週期封裝（07 §3.2、§7.3）。
 *
 * 這個類別只負責「建立、推進、取消、釋放」，不含任何 UI 或重試策略；四階段進度看 [stage]，
 * 全域的埠分配結果看 [readStunAllocation]。
 *
 * ## 所有權（最重要的一條）
 *
 * 打通的 CTRL 通道要交給 [RemoteSession] 才能繼續（lib 內部會自己打 DATA 洞）。交出指標的動作是
 * [detach]，**交出去之後所有權就屬於 ChiakiSession 了**：`chiaki_session_init` 的失敗路徑與
 * `chiaki_session_fini` 都會自己呼叫 `chiaki_holepunch_session_fini`（`session.c:279`、`297`）。
 * 所以：
 *
 * ```
 * val holepunch = HolepunchSession.open(token)
 * holepunch.connect(consoleUid, consoleType)
 * val session = RemoteSession(connectInfo.copy(holepunchPtr = holepunch.detach()))
 * session.start()          // 失敗的話 lib 已經把 holepunch 收掉了
 * ```
 *
 * 沒有 detach 就直接 [close] 會呼叫 `holepunchSessionFini`，那是「還沒交出去」的路徑
 * （使用者按取消、或前面某一步就失敗了）。兩種路徑都不會重複釋放，這是這個類別存在的理由：
 * 07 §13 把「holepunch session 生命週期寫錯」列為中風險，對策就是單一擁有者。
 *
 * ## 兩把鎖（10 §1.2 的設計契約）
 *
 * v1.0 只有一把「讀欄位用」的鎖，結果是：取消時沒有等進行中的原生呼叫返回就 fini，
 * `chiaki_holepunch_session_fini` 與還在跑的 `punch_hole` 併發 → use-after-free。
 * 現在分成兩把，職責完全不重疊：
 *
 * - **[opLock]（[ReentrantLock]）守「原生呼叫進行中不能 fini」。** 每個會把指標交給原生的呼叫
 *   （[connect] 的四步、[applyPortGuessing]、[discoverUpnp]、[readStunAllocation]、[detach]）
 *   都在它裡面跑，[close] 也要先拿到它才會 fini。互斥的粒度是「一次一個原生呼叫」，
 *   所以 close 一定排在最後一個原生呼叫返回之後。這些呼叫本來就在 IO 上，持鎖阻塞沒問題。
 * - **[lock] 只守欄位**（[handle]、[closed]、[detached]），臨界區裡沒有任何原生呼叫，
 *   所以它永遠不會被一個十幾秒的阻塞呼叫佔住。
 *
 * [cancel] 是唯一的例外：它**不取 [opLock]**，因為它的職責就是打斷正在持鎖的那個阻塞呼叫；
 * 取了就死鎖。`chiaki_holepunch_main_thread_cancel` 只設旗標與 signal，本身很快。
 *
 * ## 為什麼 [close] 是 suspend
 *
 * `chiaki_holepunch_session_fini`（`holepunch.c:1734-1836`）不是一個「釋放記憶體」的函式：
 * 它會發 HTTP DELETE 拆掉 PSN 上的會話、等通知最多 3 秒、join WebSocket 與 UPnP 兩條執行緒、
 * 再刪兩條 UPnP 埠映射。放在主執行緒上就是 ANR（10 §1.2）。所以 close 宣告成 suspend 並在
 * IO 上跑，呼叫端被強迫在協程裡收尾——`onCleared()` 那種地方要改走 app 級的 scope。
 *
 * ## 建立會話那一步的看門狗（[CREATE_WATCHDOG_MS]）
 *
 * `chiaki_holepunch_session_create` 開了推播 WebSocket 執行緒之後，用 `while (!WS_OPEN) cond_wait`
 * 等它連上（holepunch.c:918）。但 WebSocket 連不上時 `websocket_thread_func` 直接 `goto cleanup`
 * （holepunch.c:2118），**不設任何旗標也不 signal**；`chiaki_holepunch_main_thread_cancel`（:1838）
 * 雖然會 signal，迴圈醒來發現 WS_OPEN 還是沒有就繼續等。結果是這個原生呼叫永遠不返回、取消也打不斷，
 * 而它持著 [opLock]，連 [close] 都會跟著永遠卡住。大陸不開代理時就是這個樣子。
 *
 * 子模組不改，只能在 Kotlin 這一側止血：建立會話放在專用的 daemon 執行緒上跑，呼叫端這邊等它返回，
 * 下面三個條件先到哪個就放棄（把這個物件標成 **abandoned**）：
 * - **看到 WebSocket 失敗的那一行**：等待期間用 [NativeLog.addListener] 旁聽 ERROR 行，
 *   `websocket_thread_func` 失敗時會先印 `Connecting to push notification WebSocket ... failed with ...`
 *   （:2116／:2118）再 `goto cleanup`。看到這一行（[isPushWebSocketFailureLine]）就確定主執行緒
 *   不可能等到 WS_OPEN，連不上通常十秒內就見分曉（rp_curl_ca.c 的連線逾時），不必白等滿 65 秒；
 * - [cancel] 之後再等 [CANCEL_GRACE_MS]；
 * - 總共等滿 [CREATE_WATCHDOG_MS]：兜底，給那一行沒出現的情況（log 出口沒掛上、上游改字、
 *   或卡在別的地方）。
 *
 * 放棄前一律再看一次「是不是剛好返回了」，返回了就照正常結果走。丟的錯誤碼只看使用者有沒有按過取消：
 * 按過丟 CANCELED，沒按過丟 [ChiakiErrors.PSN_PUSH_STUCK]。
 *
 * 放棄的做法是指標歸零、`closed = true`、**不呼叫 fini**。不 fini 的理由：卡住的執行緒還在
 * `chiaki_holepunch_session_create` 裡、持著同一個 Session 的 state_mutex 等 state_cond，
 * fini 會 join WebSocket 執行緒、發 HTTP DELETE、最後把 Session 整個 free 掉——卡住的那條醒來
 * （或下一次 cancel 的 signal）就是 use-after-free。所以代價是**漏掉一條執行緒與一個原生 Session**
 * （含它的 curl share 與幾個 mutex），每次卡死一份；這比整個連線流程永遠轉圈好得多，
 * 而 [PsnPushPreflight] 會在交給原生之前先擋掉大部分「推播連不上」的情況，真的走到這裡應該很少。
 *
 * abandoned 之後所有要 [opLock] 的方法都不能再排隊等鎖（卡住的執行緒永遠不放），
 * 一律改用 [withOpLock]：等鎖的同時一直看 abandoned，看到就放棄。
 */
class HolepunchSession private constructor(handle: Long) {

    /** 守「原生呼叫進行中不能 fini」。見檔頭「兩把鎖」。 */
    private val opLock = ReentrantLock()

    /** 只守下面這幾個欄位；臨界區裡不做任何原生呼叫。 */
    private val lock = Any()
    private var handle: Long = handle
    private var closed: Boolean = false
    private var detached: Boolean = false

    /** 建立會話卡死、被看門狗放棄（見檔頭「看門狗」）。之後這個物件不再碰原生層。 */
    private var abandoned: Boolean = false

    /** [cancel] 第一次被呼叫的時間（`System.nanoTime()`）；0 代表沒取消過。看門狗據此縮短等待。 */
    private var cancelRequestedAtNanos: Long = 0L

    private val _stage = MutableStateFlow(HolepunchStage.IDLE)

    /** 目前走到哪一步；UI 的進度條吃這個。 */
    val stage: StateFlow<HolepunchStage> = _stage.asStateFlow()

    /** 是否已經把指標交給 [RemoteSession]；交出去之後這個物件不再持有任何資源。 */
    val isDetached: Boolean get() = synchronized(lock) { detached }

    /** 是否因建立會話卡死而被放棄（見檔頭「看門狗」）；放棄之後 [close] 什麼都不做。 */
    val isAbandoned: Boolean get() = synchronized(lock) { abandoned }

    /**
     * 設定埠猜測（07 §3.6）。要在 [connect] 之前呼叫才有意義——原生端是在建立會話時讀這組值。
     *
     * @param guessPorts 猜測埠數量，0 維持原生預設 75
     * @param guessSocks 同時開幾個本地 socket，0 維持原生預設 250
     */
    suspend fun applyPortGuessing(
        enabled: Boolean,
        guessPorts: Int = 0,
        guessSocks: Int = 0,
    ) = withContext(Dispatchers.IO) {
        withOpLock(onAbandoned = {}) {
            val ptr = handleOrNull() ?: return@withOpLock
            ChiakiNative.holepunchSetPortGuessing(ptr, enabled)
            if (guessPorts > 0) ChiakiNative.holepunchSetPortGuessingPorts(ptr, guessPorts)
            if (guessSocks > 0) ChiakiNative.holepunchSetPortGuessingSocks(ptr, guessSocks)
        }
    }

    /**
     * 順手試 UPnP，回傳有沒有找到閘道。
     *
     * 失敗不致命：這一步只是讓原生端有機會拿到外部位址與埠映射，打洞本身不依賴它。
     * 所以呼叫端不必因為這裡回 [UpnpDiscovery.NOT_FOUND] 就中止。
     *
     * 舊版回的是「呼叫有沒有成功」，但上游找不到閘道也回 SUCCESS，那個布林值永遠是 true、
     * 沒人能拿它做決定。現在分三種，[UpnpDiscovery.UNKNOWN] 的呼叫端不要據此快取。
     */
    suspend fun discoverUpnp(): UpnpDiscovery = withContext(Dispatchers.IO) {
        withOpLock(onAbandoned = { UpnpDiscovery.UNKNOWN }) {
            val ptr = handleOrNull() ?: return@withOpLock UpnpDiscovery.UNKNOWN
            when (ChiakiNative.holepunchUpnpDiscoverGateway(ptr)) {
                1 -> UpnpDiscovery.FOUND
                0 -> UpnpDiscovery.NOT_FOUND
                else -> UpnpDiscovery.UNKNOWN
            }
        }
    }

    /**
     * 跑完 CTRL 通道的建立序列（07 §3.2）：建立會話 → 產生 OFFER → 指定主機 → 打 CTRL 洞。
     *
     * 全程阻塞，可能十幾到三十秒；呼叫端應該在 IO 上跑並持續顯示 [stage]。
     * 任一步失敗丟 [ChiakiException]，此時會話仍然是有效的，可以 [close] 也可以看
     * [readStunAllocation] 來決定失敗歸因（批次 6 的白話文對照表吃這個）。
     *
     * 被 [cancel] 打斷時丟的是 `errorCode == ChiakiErrors.CANCELED` 的 [ChiakiException]
     * （見 [isCanceled]），呼叫端要據此歸成「使用者取消」而不是「打洞失敗」（10 §1.2）。
     *
     * @param consoleUid PSN 上的**主機**識別碼，32 bytes，來自 holepunchListDevices。
     *   不是客戶端的 duid——兩個很容易搞混，傳錯的症狀是 STARTING_SESSION 逾時。
     */
    suspend fun connect(
        consoleUid: ByteArray,
        consoleType: HolepunchConsoleType,
    ) = withContext(Dispatchers.IO) {
        // 長度不對用 ChiakiException 而不是 IllegalArgumentException：呼叫端只 catch
        // ChiakiException，丟 IAE 會變成未捕獲例外直接崩潰（10 §1.2 的第五條證據）
        if (consoleUid.size != NATIVE_CONSOLE_UID_SIZE) throw ChiakiException.of(ChiakiErrors.INVALID_DATA)
        // 只有這一步有看門狗：已知會永久卡死的就是它（檔頭「看門狗」）。其他步驟上游都有自己的逾時
        createSessionWithWatchdog()
        step(HolepunchStage.CREATING_OFFER) { ChiakiNative.holepunchCreateOffer(it) }
        step(HolepunchStage.STARTING_SESSION) {
            ChiakiNative.holepunchSessionStart(it, consoleUid, consoleType.nativeValue)
        }
        step(HolepunchStage.PUNCHING_CONTROL) {
            ChiakiNative.holepunchPunchHole(it, NativeHolepunchPortType.CTRL)
        }
        _stage.value = HolepunchStage.CONTROL_READY
    }

    /**
     * 中斷正在進行的 [connect]（使用者按取消）。
     *
     * [stopThread] 傳 true 會一併停掉 WebSocket 執行緒，該會話之後不能再使用，呼叫端要接著
     * [close]。傳 false 只中止目前的阻塞呼叫。
     *
     * **不取 [opLock]**：正在被打斷的那個呼叫就持著它，取了必定死鎖（檔頭「兩把鎖」）。
     * 只在 [lock] 內讀一次指標，原生端只設旗標與 signal，很快就返回。
     */
    suspend fun cancel(stopThread: Boolean = true) = withContext(Dispatchers.IO) {
        synchronized(lock) {
            if (cancelRequestedAtNanos == 0L) cancelRequestedAtNanos = System.nanoTime()
            val ptr = if (closed) 0L else handle
            if (ptr != 0L) ChiakiNative.holepunchCancel(ptr, stopThread)
        }
    }

    /**
     * 取回打洞過程中量到的埠分配行為；量不到（或會話已釋放）回 null。
     *
     * 時機是 [connect] 之後：值是在建立會話與 STUN 探測時算出來的。
     */
    suspend fun readStunAllocation(): StunAllocation? = withContext(Dispatchers.IO) {
        withOpLock(onAbandoned = { null }) {
            val ptr = handleOrNull() ?: return@withOpLock null
            val increment = IntArray(1)
            val random = BooleanArray(1)
            if (!ChiakiNative.holepunchGetStunAllocation(ptr, increment, random)) return@withOpLock null
            StunAllocation(increment = increment[0], random = random[0])
        }
    }

    /**
     * 把指標交給 [RemoteSession] 並放棄所有權。
     *
     * 呼叫之後這個物件的 [close] 不會再釋放任何東西——釋放責任在 ChiakiSession。
     * 只能呼叫一次。
     *
     * 持 [opLock] 是為了「交接的瞬間沒有原生呼叫在跑」；走到這裡時 [connect] 已經返回，
     * 鎖是空的，所以即使呼叫端在主執行緒上（串流頁的 `connect()`）也不會卡住。
     */
    fun detach(): Long = withOpLock(onAbandoned = { error("HolepunchSession 已經放棄（建立會話卡死）") }) {
        synchronized(lock) {
            check(!closed) { "HolepunchSession 已經釋放" }
            check(!detached) { "HolepunchSession 已經交出所有權" }
            val value = handle
            handle = 0L
            detached = true
            value
        }
    }

    /**
     * 釋放（還沒交出去的路徑）。可重複呼叫；已經 detached 就什麼都不做。
     *
     * 先取 [opLock] 等進行中的原生呼叫返回，再於 [lock] 內歸零指標，最後才 fini——
     * 順序反過來就是 10 §1.2 講的 use-after-free。是 suspend 的理由見檔頭。
     */
    suspend fun close() = withContext(Dispatchers.IO) {
        // abandoned：卡住的執行緒永遠持著 opLock，不能排隊等它；也絕不能 fini（檔頭「看門狗」）
        withOpLock(onAbandoned = {}) {
            val ptr = synchronized(lock) {
                if (closed) return@withOpLock
                closed = true
                handle.also { handle = 0L }
            }
            if (ptr != 0L) ChiakiNative.holepunchSessionFini(ptr)
        }
    }

    /** 讀一次目前的指標；已關閉或已交出回 null（用於可以靜默失敗的操作）。 */
    private fun handleOrNull(): Long? = synchronized(lock) {
        if (closed || handle == 0L) null else handle
    }

    /**
     * 取 [opLock] 跑 [block]；但等鎖期間一直看 abandoned，看到就改回 [onAbandoned] 的值。
     *
     * 一般情況下就是 `opLock.withLock`。差別只在建立會話卡死之後：那條卡住的執行緒永遠持著 opLock，
     * 直接 `lock()` 的話呼叫端（[close]、[detach]⋯）會跟著永遠卡住。
     */
    private inline fun <T> withOpLock(onAbandoned: () -> T, block: () -> T): T {
        while (true) {
            if (synchronized(lock) { abandoned }) return onAbandoned()
            if (opLock.tryLock(OP_LOCK_POLL_MS, TimeUnit.MILLISECONDS)) break
        }
        try {
            return block()
        } finally {
            opLock.unlock()
        }
    }

    /**
     * 建立會話（CREATING_SESSION），帶看門狗（檔頭「看門狗」）。
     *
     * 原生呼叫在專用 daemon 執行緒上跑，**那條執行緒**持 [opLock]（[close] 照樣要等它返回才能 fini）；
     * 呼叫端這條執行緒不持鎖，只等結果。正常返回時行為與其他步驟相同：失敗丟 [ChiakiException]。
     *
     * 放棄時丟的錯誤碼：使用者已經按了取消就丟 [ChiakiErrors.CANCELED]（呼叫端要走取消分支，
     * 10 §1.2 的契約），否則丟 [ChiakiErrors.PSN_PUSH_STUCK]（歸因成 PSN 連不上）。
     */
    private fun createSessionWithWatchdog() {
        _stage.value = HolepunchStage.CREATING_SESSION
        synchronized(lock) {
            if (closed || handle == 0L) throw ChiakiException.of(ChiakiErrors.CANCELED)
        }

        val done = CountDownLatch(1)
        // 旁聽「推播 WebSocket 連不上」那一行（檔頭「看門狗」）。回呼在原生執行緒上，只設旗標，
        // 判斷與放棄都留在下面的輪詢迴圈裡做，不在原生執行緒上碰任何鎖
        val pushFailed = AtomicBoolean(false)
        val pushListener = NativeLogListener { _, message ->
            if (isPushWebSocketFailureLine(message)) pushFailed.set(true)
        }
        // 掛不上（JVM 單測沒有原生庫）就只剩 65 秒兜底，不影響建立會話本身
        val listening = runCatching { NativeLog.addListener(pushListener) }.isSuccess
        try {
            awaitCreateSession(done, pushFailed)
        } finally {
            if (listening) runCatching { NativeLog.removeListener(pushListener) }
        }
    }

    /**
     * [createSessionWithWatchdog] 的後半：啟動工作執行緒並等它，必要時放棄。
     * 拆出來只為了讓旁聽者的 add／remove 包得住整段等待。
     */
    private fun awaitCreateSession(done: CountDownLatch, pushFailed: AtomicBoolean) {
        // 預設 CANCELED：工作執行緒取到鎖時發現已經被關掉，就不會寫入結果
        val result = AtomicInteger(ChiakiErrors.CANCELED)
        val thrown = AtomicReference<Throwable?>(null)
        val worker = Thread({
            try {
                withOpLock(onAbandoned = {}) {
                    // 取到鎖時可能已經被 close() 或放棄了（close 先搶到鎖），那就不要再碰指標
                    val ptr = handleOrNull() ?: return@withOpLock
                    result.set(ChiakiNative.holepunchSessionCreate(ptr))
                }
            } catch (t: Throwable) {
                // JNI 丟出來的非預期例外不能讓 daemon 執行緒默默死掉、呼叫端白等到看門狗；
                // 交回呼叫端原樣丟出，與其他步驟在呼叫端執行緒上丟例外的行為一致
                thrown.set(t)
            } finally {
                done.countDown()
            }
        }, "RP-HolepunchCreate").apply { isDaemon = true }
        worker.start()

        val startedAt = System.nanoTime()
        while (!done.await(WATCHDOG_POLL_MS, TimeUnit.MILLISECONDS)) {
            val now = System.nanoTime()
            val cancelAt = synchronized(lock) { cancelRequestedAtNanos }
            val overall = now - startedAt >= TimeUnit.MILLISECONDS.toNanos(CREATE_WATCHDOG_MS)
            val afterCancel = cancelAt != 0L && now - cancelAt >= TimeUnit.MILLISECONDS.toNanos(CANCEL_GRACE_MS)
            // WebSocket 執行緒已經自己收工，主執行緒不可能再等到 WS_OPEN，跟逾時是同一個結局
            val pushDead = pushFailed.get()
            if (!overall && !afterCancel && !pushDead) continue
            val gaveUp = synchronized(lock) {
                // 剛好在這一刻返回的話就不放棄，照正常結果走（否則白白漏掉一個好好的 Session）
                if (done.count == 0L) {
                    false
                } else {
                    abandoned = true
                    closed = true
                    handle = 0L
                    true
                }
            }
            if (!gaveUp) break
            // 使用者已經按了取消就走取消分支（不論是哪個條件先觸發），否則歸因成 PSN 推播連不上
            if (cancelAt != 0L) throw ChiakiException.of(ChiakiErrors.CANCELED)
            throw ChiakiException(
                ChiakiErrors.PSN_PUSH_STUCK,
                if (pushDead) {
                    "PSN push notification WebSocket failed to connect (create session watchdog)"
                } else {
                    "PSN push notification WebSocket never opened (create session watchdog)"
                },
            )
        }

        thrown.get()?.let { throw it }
        val error = result.get()
        if (error != ERROR_SUCCESS) throw ChiakiException.of(error)
    }

    private fun step(stage: HolepunchStage, block: (Long) -> Int) {
        withOpLock(onAbandoned = { throw ChiakiException.of(ChiakiErrors.CANCELED) }) {
            _stage.value = stage
            val ptr = synchronized(lock) {
                // 取消／關閉在兩步之間插進來：這不是程式錯誤而是正常的取消，所以丟
                // CANCELED 讓呼叫端走取消分支，不要丟 ISE 把自己炸掉（10 §1.2）
                if (closed || handle == 0L) throw ChiakiException.of(ChiakiErrors.CANCELED)
                handle
            }
            val error = block(ptr)
            if (error != ERROR_SUCCESS) throw ChiakiException.of(error)
        }
    }

    companion object {
        /**
         * 建立會話那一步最多等多久（檔頭「看門狗」）。
         *
         * 上游自己的等待：推播位址查詢 + WebSocket 連線（rp_curl_ca.c 把連線逾時壓到 10 秒）+
         * 建立會話的 HTTP + 等 SESSION_CREATED／MEMBER_CREATED 兩則通知（各 SESSION_CREATION_TIMEOUT_SEC
         * 30 秒，holepunch.c 的 FIXME 說兩則是分開計時的）。正常情況十秒內完成；65 秒比「兩則通知都
         * 拖到快逾時」還多留一點，只有真的卡死才會觸發。
         */
        const val CREATE_WATCHDOG_MS: Long = 65_000L

        /** [cancel] 之後再等多久還沒返回就放棄。正常的取消在幾百毫秒內就會讓原生呼叫返回。 */
        const val CANCEL_GRACE_MS: Long = 3_000L

        /**
         * 這一行原生 log 是不是「推播 WebSocket 連不上」（holepunch.c:2116／:2118，`websocket_thread_func`
         * 連線失敗後直接 `goto cleanup`）。HTTP 碼與 CURL 錯誤兩種結尾都算，所以只比對共同的部分。
         * 純函式，給 [createSessionWithWatchdog] 的旁聽者用。
         *
         * 已知的誤判窗口：上一輪因取消被放棄的會話，它的 WebSocket 執行緒可能還在連（最多到連線逾時的
         * 10 秒），使用者馬上重試時那條舊執行緒印出的失敗行會被這一輪收到、把好好的新會話放棄掉。
         * 這一行的內容分不出是哪個 Session 印的；代價只是多一次「PSN 連不上」要重試，先接受。
         */
        internal fun isPushWebSocketFailureLine(message: String): Boolean =
            message.contains("websocket_thread_func") &&
                message.contains("Connecting to push notification WebSocket") &&
                message.contains("failed")

        /** 看門狗的檢查間隔。 */
        private const val WATCHDOG_POLL_MS: Long = 200L

        /** [withOpLock] 每次試鎖等多久再回頭看一次 abandoned。 */
        private const val OP_LOCK_POLL_MS: Long = 200L

        /**
         * 建立打洞會話。
         *
         * [accessToken] 必須是**帶 duid 授權**換來的、而且在打洞期間不會過期（07 §3.3、§3.4）：
         * 這個函式本身不驗 token，token 不合格要等 [connect] 打 PSN 時才會失敗（建立會話那一步
         * 回 HTTP_NONOK）。「不會過期」不等於「剛刷新過」——[HolepunchOpener] 對剩餘時間夠長的
         * token 直接沿用（與 chiaki-ng 桌面版 `QmlBackend` 只在快過期時才刷新同一個判準），
         * 沿用的那一組被 PSN 拒絕時再刷新一次重試。呼叫端的責任。
         */
        suspend fun open(accessToken: String): HolepunchSession = withContext(Dispatchers.IO) {
            val result = CreateResult()
            ChiakiNative.holepunchSessionInit(result, accessToken)
            if (result.ptr == 0L) throw ChiakiException.of(result.errorCode)
            HolepunchSession(result.ptr)
        }
    }
}
