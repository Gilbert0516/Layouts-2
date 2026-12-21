package com.dylan.remotepad.widget

import android.content.Context
import com.dylan.remotepad.core.data.config.RemoteConfigKeys
import com.dylan.remotepad.core.data.repo.RemoteAccountChoice
import com.dylan.remotepad.core.data.repo.RemoteAccountPicker
import com.dylan.remotepad.core.net.local.NetworkStatus
import com.dylan.remotepad.core.net.local.NetworkTransport
import com.dylan.remotepad.core.net.local.current
import com.dylan.remotepad.core.session.HostState
import com.dylan.remotepad.home.ConnectPlan
import com.dylan.remotepad.home.discoveredMatch
import com.dylan.remotepad.home.planConnect
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 小工具「連線」那一顆要做什麼（16 §6.2：小工具改讀 `planConnect`）。
 *
 * 判定放在**重繪時**而不是按下時：Glance 的動作是 `actionStartActivity`，按下去由桌面直接
 * 把 Intent 送出，快、而且不受背景啟動 Activity 的限制。改成按下才去探索就得走
 * `ActionCallback`，那是一個廣播回呼——先讓使用者對著沒有任何回饋的小工具等三秒，
 * 再從背景 `startActivity`，Android 10 以上還可能整個被擋掉。
 *
 * 代價是這個結論會過期（小工具不是每分鐘重繪）。所以只用它做**升級**：判得出是本地就直接
 * 進控制器頁，判不出來就開 app 首頁，讓首頁那顆 Play 重新探索一次。最壞情況是多按一下，
 * 不會把人帶進一條走不通的路。
 *
 * @return null 代表這個小工具還沒綁主機、或主機已被刪除。
 */
internal suspend fun widgetConnectPlan(context: Context, hostId: String?): ConnectPlan? {
    if (hostId.isNullOrBlank()) return null
    val entryPoint = widgetEntryPoint(context)
    val host = runCatching { entryPoint.hostRepository().listHosts() }
        .getOrDefault(emptyList())
        .firstOrNull { it.hostId == hostId }
        ?: return null

    val discovered = try {
        withTimeoutOrNull(DISCOVERY_MS) {
            entryPoint.hostDiscovery().hosts()
                .catch { emit(emptyList()) }
                .mapNotNull { found -> discoveredMatch(host, found) }
                .first { it.state != HostState.UNKNOWN }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        // 原生探索服務建不起來（少見，但小工具的行程不一定載得到 so）：當作沒探到
        null
    }

    val accounts = runCatching { entryPoint.accountRepository().observeAccounts().first() }
        .getOrDefault(emptyList())
    val account = (RemoteAccountPicker.pick(host.accountId, accounts) as? RemoteAccountChoice.Picked)
        ?.let { picked -> accounts.firstOrNull { it.accountId == picked.accountId } }

    return planConnect(
        host = host,
        discovered = discovered,
        account = account,
        remoteEnabled = runCatching {
            entryPoint.remoteConfig().boolean(RemoteConfigKeys.FEATURE_REMOTE_PSN_ENABLED, true)
        }.getOrDefault(true),
        network = runCatching { NetworkStatus.current(context).transport }
            .getOrDefault(NetworkTransport.NONE),
    )
}

/**
 * 小工具這一輪探索的時限。比首頁的 Play（3 秒）短：這裡是重繪的一部分，
 * 使用者沒有在等，但小工具遲遲不更新看起來就像壞了。
 */
private const val DISCOVERY_MS = 2_000L
