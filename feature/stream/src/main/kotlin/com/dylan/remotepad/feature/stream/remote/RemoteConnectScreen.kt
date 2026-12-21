package com.dylan.remotepad.feature.stream.remote

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dylan.remotepad.core.session.ConnectLogSnapshot
import com.dylan.remotepad.core.session.RemoteFailure
import com.dylan.remotepad.core.session.RemotePhaseStep
import com.dylan.remotepad.core.session.textArgument
import com.dylan.remotepad.core.session.textRes
import com.dylan.remotepad.core.ui.components.ConnectWaitLine
import com.dylan.remotepad.core.ui.components.ConnectWaitPanel
import com.dylan.remotepad.core.ui.components.PrimaryButton
import com.dylan.remotepad.core.ui.components.SecondaryButton
import com.dylan.remotepad.core.ui.components.SectionLabel
import com.dylan.remotepad.core.ui.components.SettingRow
import com.dylan.remotepad.core.ui.components.TextActionButton
import com.dylan.remotepad.core.ui.components.TopBar
import com.dylan.remotepad.core.ui.components.connectWaitTips
import com.dylan.remotepad.core.ui.insets.standardPageInsets
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.gridTexture
import com.dylan.remotepad.core.ui.theme.skyGradient
import com.dylan.remotepad.feature.stream.R

/**
 * 遠端連線的進度與失敗頁（07 §9.1、§9.3）。
 *
 * 這一頁可能停十到三十秒（建立會話與打洞都是阻塞呼叫，逾時 30s + 20 次重試），
 * 所以四個階段一定要逐步亮起來，否則使用者會以為當掉了——07 §7.3 特別點名這件事。
 * 光是四段亮燈還不夠（中間一大段是等主機回應，燈不會動），所以連線中改用等待面板，
 * 把背景在做的事一行一行刷出來（docs/16 §9）。
 */
@Composable
fun RemoteConnectScreen(
    onBack: () -> Unit,
    onReady: (hostId: String) -> Unit,
    onOpenDoctor: (hostId: String) -> Unit,
    onOpenAccounts: () -> Unit,
    onOpenMatch: () -> Unit,
    onOpenPairing: () -> Unit,
    /** 「PSN 連線代理設定」：導到設定頁（代理對話框在 app 模組）。沒接時按了沒反應。 */
    onOpenPsnProxy: () -> Unit = {},
    viewModel: RemoteConnectViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val colors = RemotePadTheme.colors
    val context = LocalContext.current
    val hostId = viewModel.hostId

    // 系統返回鍵也要走取消（10 §1.2）：沒有這一條的話返回會直接 pop，
    // ViewModel 被清掉時連 main_thread_cancel 都還沒呼叫就去做 fini，等於跟進行中的
    // punch_hole 併發。cancel() 對非「連線中」的狀態是 no-op，失敗畫面按返回不會被記成取消。
    BackHandler {
        viewModel.cancel()
        onBack()
    }

    // 打通之後交給串流頁；holder 裡的那一個由串流頁取走
    LaunchedEffect(state.phase) {
        if (state.phase is RemotePhase.Ready) onReady(hostId)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .skyGradient()
            .gridTexture()
            .standardPageInsets()
            .padding(horizontal = RemotePadDimens.pageHorizontal),
        verticalArrangement = Arrangement.spacedBy(RemotePadDimens.sectionGap),
    ) {
        TopBar(
            title = stringResource(R.string.stream_remote_title),
            actions = {
                TextActionButton(
                    text = stringResource(R.string.stream_remote_back),
                    onClick = {
                        // 失敗畫面上的返回不是「取消」：再送一次 cancel 會多一筆埋點，
                        // 也會把真正的失敗原因蓋成 CANCELLED（10 §1.2 最後一條）
                        if (state.failure != null) {
                            onBack()
                        } else {
                            viewModel.cancel()
                            onBack()
                        }
                    },
                )
            },
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(RemotePadDimens.labelGap),
        ) {
            val failure = state.failure
            if (failure != null) {
                SectionLabel(text = stringResource(R.string.stream_remote_failed_section))
                SettingRow(
                    title = stringResource(viewModel.messageOf(failure)),
                    // 網路那一側的說法之下補一句主機開關：PSN 查不到結論時，遠端遊玩沒開也長這樣（二-12）
                    subtitle = if (viewModel.remindsRemotePlaySwitch(failure)) {
                        stringResource(R.string.stream_remote_fail_check_remote_play)
                    } else {
                        null
                    },
                )
                // 文案叫使用者「去做某事」時，那顆按鈕就必須在這一頁上（10 §2 P1-8）。
                // 這三種失敗不給「重試」：在使用者真的去加帳號／重新登入／對應主機之前，
                // 重試一百次都是同一個結果，只會讓人以為是 App 壞了。
                when (failure) {
                    RemoteFailure.NEEDS_ACCOUNT, RemoteFailure.NEEDS_RELOGIN -> PrimaryButton(
                        text = stringResource(R.string.stream_remote_open_accounts),
                        onClick = onOpenAccounts,
                    )

                    RemoteFailure.NEEDS_MATCH -> PrimaryButton(
                        text = stringResource(R.string.stream_remote_open_match),
                        onClick = onOpenMatch,
                    )

                    // 首頁的遠端入口常駐，所以還沒配對任何主機的人也會走到這裡：送他去精靈
                    RemoteFailure.NEEDS_PAIRING -> PrimaryButton(
                        text = stringResource(R.string.stream_remote_open_pairing),
                        onClick = onOpenPairing,
                    )

                    else -> PrimaryButton(
                        text = stringResource(R.string.stream_remote_retry),
                        onClick = viewModel::start,
                    )
                }
                // 文案叫使用者去設定 PSN 連線代理的三種，路就給在這裡
                if (viewModel.suggestsPsnProxy(failure)) {
                    SecondaryButton(
                        text = stringResource(R.string.stream_remote_open_psn_proxy),
                        onClick = onOpenPsnProxy,
                    )
                }
                if (viewModel.suggestsDoctor(failure)) {
                    TextActionButton(
                        text = stringResource(R.string.stream_remote_open_doctor),
                        onClick = { onOpenDoctor(hostId) },
                    )
                }
                if (viewModel.canShareDiagnostics(failure)) {
                    val chooserTitle = stringResource(R.string.stream_share_diagnostics)
                    TextActionButton(
                        text = chooserTitle,
                        onClick = { shareRemoteDiagnostics(context, chooserTitle) },
                    )
                }
                TextActionButton(
                    text = stringResource(R.string.stream_remote_back),
                    onClick = onBack,
                )
            } else {
                val log = state.log
                ConnectWaitPanel(
                    steps = listOf(
                        stringResource(R.string.stream_remote_step_token),
                        stringResource(R.string.stream_remote_step_session),
                        stringResource(R.string.stream_remote_step_addresses),
                        stringResource(R.string.stream_remote_step_direct),
                    ),
                    currentStep = currentStepIndex(state.working?.step),
                    running = state.working != null,
                    startedAtMs = log?.startedAtMs,
                    lines = if (log != null) localizedWaitLines(log) else emptyList(),
                    rawLines = log?.raw.orEmpty().map { ConnectWaitLine(it.elapsedMs, it.text) },
                    tips = connectWaitTips(forSetup = false),
                )
                if (state.working?.attempt == 2) {
                    // 第二次嘗試是自動發生的，講一句免得使用者以為卡住了
                    SettingRow(title = stringResource(R.string.stream_remote_retrying))
                }
                TextActionButton(
                    text = stringResource(R.string.stream_remote_cancel),
                    onClick = {
                        viewModel.cancel()
                        onBack()
                    },
                )
            }
        }
    }
}

/** 面板上的四段，順序與連線中面板的標籤一致。 */
private val PanelSteps = listOf(
    RemotePhaseStep.REFRESHING_TOKEN,
    RemotePhaseStep.OPENING_SESSION,
    RemotePhaseStep.SWAPPING_ADDRESSES,
    RemotePhaseStep.PUNCHING,
)

/**
 * 目前在跑第幾段：第一個還沒完成的那段。沿用 [RemoteStepProgress] 的判定，
 * 準備階段落在第 0 段、打通（READY）時等於段數。
 */
private fun currentStepIndex(step: RemotePhaseStep?): Int =
    PanelSteps.indexOfFirst { RemoteStepProgress.statusOf(step, it) != RemoteStepStatus.DONE }
        .let { if (it < 0) PanelSteps.size else it }

/** 日誌事件翻成在地化的一行；佔位符由 core-session 決定要不要填。 */
@Composable
private fun localizedWaitLines(log: ConnectLogSnapshot): List<ConnectWaitLine> =
    log.entries.map { entry ->
        val res = entry.textRes()
        val text = entry.textArgument?.let { stringResource(res, it) } ?: stringResource(res)
        ConnectWaitLine(entry.elapsedMs, text)
    }
