package com.dylan.remotepad.feature.stream

import android.net.Uri
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavType
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import com.dylan.remotepad.feature.stream.remote.RemoteConnectScreen
import com.dylan.remotepad.feature.stream.ui.StreamScreen

/** 串流頁與遠端連線頁的路由（01 §5.3、07 §9.1）。 */
object StreamRoutes {
    const val ARG_HOST = "hostId"

    /** 這一趟是不是走 PSN 打洞進來的：`RemoteConnectScreen` 打通之後帶 true 進來。 */
    const val ARG_REMOTE = "remote"

    const val STREAM = "stream/{$ARG_HOST}?$ARG_REMOTE={$ARG_REMOTE}"

    /**
     * 遠端連線的進度與失敗頁。
     *
     * `hostId` 是可選的：首頁的遠端入口常駐（就算一台主機都還沒配對），沒有主機時也要能進來，
     * 由這一頁的前置檢查給「去配對」的引導，而不是讓入口消失、使用者不知道有這個功能。
     */
    const val REMOTE_CONNECT = "remote-connect?$ARG_HOST={$ARG_HOST}"

    fun stream(hostId: String, remote: Boolean = false): String =
        "stream/${Uri.encode(hostId)}?$ARG_REMOTE=$remote"

    fun remoteConnect(hostId: String?): String =
        if (hostId.isNullOrBlank()) "remote-connect" else "remote-connect?$ARG_HOST=${Uri.encode(hostId)}"
}

/**
 * 給 app 的導航圖接線。
 *
 * @param onExit 結束會話後回首頁（`popBackStack`）。
 * @param onOpenDoctor 三次重連失敗後的「連線醫生」按鈕，帶主機 id。
 * @param onSwitchToController 快捷面板「切到控制器模式」，帶主機 id。
 */
fun NavGraphBuilder.streamGraph(
    onExit: () -> Unit,
    onOpenDoctor: (hostId: String) -> Unit,
    onSwitchToController: (hostId: String) -> Unit,
    onOpenPaywall: (source: String) -> Unit,
    /** AI 副駕駛的「去設定」（docs/23/06 §3.6）；預設 no-op，等 app 接到設定頁。 */
    onOpenCopilotSettings: () -> Unit = {},
) {
    composable(
        route = StreamRoutes.STREAM,
        arguments = listOf(
            navArgument(StreamRoutes.ARG_HOST) { type = NavType.StringType },
            navArgument(StreamRoutes.ARG_REMOTE) {
                type = NavType.BoolType
                defaultValue = false
            },
        ),
    ) {
        StreamScreen(
            onExit = onExit,
            onOpenDoctor = onOpenDoctor,
            onSwitchToController = onSwitchToController,
            onOpenPaywall = onOpenPaywall,
            onOpenCopilotSettings = onOpenCopilotSettings,
        )
    }
}

/**
 * 遠端連線的進度頁（07 §9.1）。
 *
 * 打通之後走 `onReady` 進串流頁，會話透過 core-session 的 `HolepunchSessionHolder` 交接
 * ——指標不能塞進導航參數，行程重建會變成懸空指標。
 *
 * @param onBack 使用者取消或返回。
 * @param onReady 打通了，帶主機 id 進串流頁。
 * @param onOpenDoctor 失敗時「一鍵跳連線醫生」。
 * @param onOpenAccounts 失敗原因是沒帳號或要重新登入時的「前往帳號」（10 §2 P1-8）。
 *   接到 feature-hosts 的帳號頁——文案叫使用者去登入，這一頁上就得有那條路。
 * @param onOpenMatch 失敗原因是主機還沒對應時的「前往主機對應」（10 §2 P1-8）。
 * @param onOpenPairing 失敗原因是這支手機上沒有已配對的主機時的「前往配對」：首頁入口常駐之後，
 *   一台主機都沒有的使用者也會走進來，這一頁要把他送到精靈，而不是只說「請先配對」。
 * @param onOpenPsnProxy 失敗原因是 PSN 連不上、PSN 傳話逾時或 VPN 擋住直連時的「PSN 連線代理設定」：
 *   導到設定頁（「網路 → PSN 連線代理」在 app 模組）。預設 no-op，app 沒接之前按鈕按了沒反應。
 */
fun NavGraphBuilder.remoteConnectGraph(
    onBack: () -> Unit,
    onReady: (hostId: String) -> Unit,
    onOpenDoctor: (hostId: String) -> Unit,
    onOpenAccounts: () -> Unit,
    onOpenMatch: () -> Unit,
    onOpenPairing: () -> Unit,
    onOpenPsnProxy: () -> Unit = {},
) {
    composable(
        route = StreamRoutes.REMOTE_CONNECT,
        arguments = listOf(
            navArgument(StreamRoutes.ARG_HOST) {
                type = NavType.StringType
                nullable = true
                defaultValue = null
            },
        ),
    ) {
        RemoteConnectScreen(
            onBack = onBack,
            onReady = onReady,
            onOpenDoctor = onOpenDoctor,
            onOpenAccounts = onOpenAccounts,
            onOpenMatch = onOpenMatch,
            onOpenPairing = onOpenPairing,
            onOpenPsnProxy = onOpenPsnProxy,
        )
    }
}
