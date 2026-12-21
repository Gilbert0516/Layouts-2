package com.dylan.remotepad.feature.stream.remote

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * 遠端連線用的 app 級 scope（10 §1.2 契約表）。
 *
 * 為什麼打洞與它的收尾不能掛在 `viewModelScope`：
 * - 使用者按返回時 `RemoteConnectViewModel` 立刻被清掉，`viewModelScope` 同一瞬間被取消；
 *   但此時 `chiaki_holepunch_session_create` / `punch_hole` 這類**原生阻塞呼叫**還在 IO 執行緒上跑
 *   （`get_websocket_fqdn` 的 curl 逾時就有 10 秒，`session_create` 等 `WS_OPEN` 的迴圈甚至不看取消旗標）。
 * - `chiaki_holepunch_main_thread_cancel` 只是設旗標 + signal，它**不會**讓進行中的呼叫立刻返回；
 *   真正安全的收尾順序是「cancel 打斷 → join 等呼叫返回 → close 做 fini」（10 §1.2）。
 * - 如果這條收尾掛在 `viewModelScope` 上，它會在 `fini` 之前就被取消：輕則 PSN 那邊留下殘留會話
 *   （使用者下一次連線要等 30 秒逾時才連得上），重則 fini 與進行中的 `punch_hole` 併發造成 use-after-free。
 *
 * 所以收尾要活得比畫面久一點，跟著行程走而不是跟著 ViewModel 走。用 [SupervisorJob] 是因為
 * 某一次連線失敗不該把別次的收尾一起帶走；用 [Dispatchers.Default] 是因為這裡只做編排，
 * 真正的阻塞呼叫由 `HolepunchSession` 自己 `withContext(Dispatchers.IO)`。
 */
@Singleton
class RemoteConnectScope @Inject constructor() {
    val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
}
