package com.dylan.remotepad.core.session

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 打通的會話與它所屬帳號的 Account ID（8 bytes）。
 *
 * 為什麼兩個要綁在一起：遠端路徑上 `chiaki_session_init` **不用**本地的 regist key 與 morning，
 * 而是拿 `connect_info.psn_account_id` 對主機做一次 PSN regist（`session.c:224-226`、`461-480`，
 * `pin = 0`）。沒帶 Account ID 就是全零 → 主機回 INVALID_PSN_ID → `PSN_REGIST_FAILED`，
 * 也就是 10 §1.1 那個「一次都連不上」的 P0。
 *
 * Account ID 屬於「打洞時用的那組帳號」，不屬於主機（同一台主機可能綁過不同帳號），
 * 所以它跟著會話走、由遠端連線頁在選定帳號時一起放進來，串流頁取走時原封不動填進
 * [ConnectInfo.psnAccountId]。
 *
 * [bypassLease] 是這次打洞套上的路由（VPN 時 UDP 綁回實體網路、PSN 信令代理）。串流期間 takion
 * 還會開新的 UDP socket，所以它跟著會話一起交給串流頁，由串流頁在遠端會話結束時放掉；
 * 沒人來取、被這裡關掉的會話，lease 也在這裡一起放。
 */
class PendingHolepunch(
    val session: HolepunchSession,
    val psnAccountId: ByteArray,
    val bypassLease: RemoteUdpBypass.Lease? = null,
)

/**
 * 「已經打通、等著交給串流會話」的那一個 [PendingHolepunch]（07 §9.1）。
 *
 * 為什麼需要一個持有者：打洞的進度頁與串流頁是兩個畫面，而 `ChiakiHolepunchSession` 的指標
 * 只能用 [HolepunchSession.detach] 交接一次。把指標塞進導航參數會在行程重建時變成懸空指標，
 * 而且沒有人負責釋放——PSN 那邊的會話要等到逾時才會消失，使用者下次連線就會撞到殘留會話
 * （07 §15.2 回歸路徑第 4 條）。
 *
 * 這裡最多只留一個：放進新的會把舊的關掉，取走或放棄之後就清空。所以「使用者按了取消又重試」
 * 不會累積出好幾條 PSN 會話。
 *
 * ## 為什麼 put／clear 是 suspend，又為什麼還要 clearAsync
 *
 * 關掉一個會話會走 [HolepunchSession.close] → `chiaki_holepunch_session_fini`，那是含 HTTP DELETE、
 * 最多 3 秒等待與兩次執行緒 join 的阻塞呼叫（10 §1.2）。放在主執行緒上就是 ANR，所以這兩支
 * 宣告成 suspend，逼呼叫端在協程裡收尾。
 *
 * 但有些收尾點本來就不在協程裡、而且它的 scope 正要被取消（`onCleared()`、串流頁載入主機失敗
 * 後馬上 return），在那裡 launch 出去的工作會被連帶取消，fini 就跑不完、PSN 會話留著。
 * [clearAsync] 因此存在：它跑在 holder 自己的 [SupervisorJob] scope 上，與任何畫面的生命週期無關。
 */
@Singleton
class HolepunchSessionHolder @Inject constructor() {

    /**
     * 專門用來「無論誰喊停都要把 fini 跑完」的 scope。
     *
     * `SupervisorJob` 是為了讓一次 clear 失敗不會毒死後面的；`Dispatchers.IO` 是因為 fini 是
     * 阻塞網路呼叫。這個 scope 跟著 `@Singleton` 活整個行程，不需要（也不應該）被取消。
     */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val lock = Any()
    private var pending: PendingHolepunch? = null

    /** 放進一個剛打通的會話；先前沒被取走的（如果有）就地關掉。 */
    suspend fun put(pending: PendingHolepunch) {
        val previous = synchronized(lock) { this.pending.also { this.pending = pending } }
        previous?.session?.close()
        // 舊的 lease 已被新一輪的 acquire 取代，release 只會標記、不會動到新的路由
        previous?.bypassLease?.release()
    }

    /**
     * 取走並清空。
     *
     * 取到的人接手生命週期：通常是 [HolepunchSession.detach] 之後交給
     * `RemoteSession`，此後由 chiaki-lib 負責釋放（見 [HolepunchSession] 的檔頭說明）。
     * [PendingHolepunch.psnAccountId] 要一起填進 [ConnectInfo]，否則遠端路徑的 PSN regist 會失敗；
     * [PendingHolepunch.bypassLease] 也歸取走的人，遠端會話結束時要 release。
     */
    fun take(): PendingHolepunch? = synchronized(lock) { pending.also { pending = null } }

    /** 放棄：把目前持有的那個關掉。使用者回到首頁、或打洞失敗時呼叫。 */
    suspend fun clear() {
        val current = synchronized(lock) { pending.also { pending = null } }
        current?.session?.close()
        current?.bypassLease?.release()
    }

    /**
     * 給非協程呼叫端（或 scope 正要被取消的呼叫端）的 [clear]。
     *
     * 立刻回，實際的 fini 在 holder 自己的 [scope] 上跑完——呼叫端不必等，也不能把它取消掉。
     */
    fun clearAsync() {
        scope.launch { clear() }
    }

    /** 有沒有等待中的會話。 */
    fun hasPending(): Boolean = synchronized(lock) { pending != null }
}
