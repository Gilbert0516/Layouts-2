package com.dylan.remotepad.home

import androidx.annotation.StringRes
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.withResumed
import com.dylan.remotepad.review.findActivity
import kotlinx.coroutines.delay
import com.dylan.remotepad.R
import com.dylan.remotepad.core.data.repo.StoredHostSummary
import com.dylan.remotepad.core.session.DiscoveredHost
import com.dylan.remotepad.core.session.HostState
import com.dylan.remotepad.core.ui.components.DoctorRow
import com.dylan.remotepad.core.ui.components.EmptyState
import com.dylan.remotepad.core.ui.components.HostCard
import com.dylan.remotepad.core.ui.components.PrimaryButton
import com.dylan.remotepad.core.ui.components.RpCheckState
import com.dylan.remotepad.core.ui.components.RpSegment
import com.dylan.remotepad.core.ui.components.RpSegmented
import com.dylan.remotepad.core.ui.components.RpStatus
import com.dylan.remotepad.core.ui.components.SectionLabel
import com.dylan.remotepad.core.ui.components.TextActionButton
import com.dylan.remotepad.core.media.DeviceTierVerdict
import com.dylan.remotepad.promo.CrossPromo
import com.dylan.remotepad.promo.NoConsoleSheet
import com.dylan.remotepad.promo.WelcomeSurveyScreen
import com.dylan.remotepad.core.ui.components.WarningBanner
import com.dylan.remotepad.core.ui.components.TopBar
import com.dylan.remotepad.core.ui.insets.standardPageInsets
import com.dylan.remotepad.core.ui.theme.RemotePadDimens
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.gridTexture
import com.dylan.remotepad.core.ui.theme.localized
import com.dylan.remotepad.core.ui.theme.skyGradient
import com.dylan.remotepad.feature.live.home.LiveHomeCard
import com.dylan.remotepad.feature.live.home.LiveHomeViewModel
import com.dylan.remotepad.feature.live.home.LiveQuickStartDialog
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

/**
 * 首頁（05 §9）：頂欄、直播卡、主機卡片、連線醫生列、頁底聲明。
 *
 * 直播卡（docs/28 §4.1）常駐在主機清單上面，跟主機卡同一個份量；沒有主機時也在，按下去照樣進開播精靈，
 * 最後一步改成去設定主機（docs/38 B5）。
 *
 * 主機卡（16 §6.3）：串流／遠端／手柄三段切換加一顆主按鈕。三種玩法平起平坐、都在卡片上，
 * 預設選哪一段由 [autoCardMode] 照這台主機的紀錄與探索結果決定，主按鈕下面一行講這次按下去
 * 會發生什麼。取代原本的「一顆 Play＋左下『僅當手柄』＋齒輪彈窗＋頁頂快速連線」。
 *
 * 沒有主機時的入口指向精靈，下面另有「我沒有主機」打開導流面板（27 B1）；「管理」進主機管理頁（01 §4.6）。
 */
@Composable
fun HomeScreen(
    onController: (hostId: String) -> Unit,
    onStream: (hostId: String) -> Unit,
    onSetupHost: () -> Unit,
    /** 已有主機時的「新增另一台」：帳號已存在，直接進主機清單步（16 §5.3）。 */
    onAddHost: () -> Unit = onSetupHost,
    onManageHosts: () -> Unit,
    onOpenDoctor: (hostId: String?) -> Unit,
    onOpenRemote: (hostId: String?) -> Unit,
    onOpenAccounts: () -> Unit,
    onOpenPsnMatch: () -> Unit,
    onOpenPaywall: (source: String) -> Unit,
    onOpenFaq: () -> Unit,
    onOpenSettings: () -> Unit,
    /**
     * 直播卡的「開播」沒有上次的目的地（或按了「更改」）：進開播精靈全頁（docs/28 §4.1）。
     * 一台主機都沒有時 hostId 為 null，精靈照樣走完平台與金鑰，最後一步改成去設定主機（docs/38 B5）。
     */
    onOpenLiveSetup: (hostId: String?) -> Unit = {},
    /**
     * 精靈帳號步按了「我沒有 PlayStation 帳號或主機」回到首頁（docs/38 B2）：要自動打開「沒有主機」面板。
     * 旗標在首頁 back stack entry 的 SavedStateHandle 上，由 NavHost 讀出來傳進來；處理完呼叫
     * [onOpenNoConsoleHandled] 清掉。
     */
    openNoConsoleRequest: Boolean = false,
    onOpenNoConsoleHandled: () -> Unit = {},
    viewModel: HomeViewModel = hiltViewModel(),
    liveViewModel: LiveHomeViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val hostLive by viewModel.hostLive.collectAsStateWithLifecycle()
    val discovering by viewModel.discovering.collectAsStateWithLifecycle()
    val play by viewModel.play.collectAsStateWithLifecycle()
    val cards by viewModel.cards.collectAsStateWithLifecycle()
    val remoteLocked by viewModel.remoteLocked.collectAsStateWithLifecycle()
    val colors = RemotePadTheme.colors
    val context = LocalContext.current

    // 回到前景重量一次網路：遠端要不要先探區網、卡片說明行都看目前是不是在區網
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    // 從遠端連線頁按返回、沒進到串流頁：清掉留下來的 Armed，不然下一次普通串流會自動開播
                    // （docs/28 §4.1）。正要導去串流頁的那一刻不清，判斷在 LiveHomeViewModel.onHomeVisible
                    liveViewModel.onHomeVisible()
                    viewModel.refreshNetwork()
                    // 從商店裝好其中一個回來時，「我沒有主機」面板只剩沒裝的那張（27 B1）
                    viewModel.refreshNoConsoleTargets()
                    // 主機卡的狀態列靠區網探索；只跑一輪 5 秒就收工（16 §6.2），
                    // 要最新狀態的人按主按鈕——串流與遠端都會自己再探一輪
                    viewModel.setDiscoveryActive(true, ttlMs = HOME_DISCOVERY_MS)
                }
                Lifecycle.Event.ON_PAUSE -> viewModel.setDiscoveryActive(false)
                Lifecycle.Event.ON_STOP -> {
                    liveViewModel.onHomeHidden()
                    // 問卷答「有主機」後直接進了精靈（docs/38 B3）：首頁已經被蓋住，這時才收問卷
                    viewModel.onHomeHidden()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            viewModel.setDiscoveryActive(false)
            viewModel.cancelPlay()
            // 首頁離開組合時 ON_STOP 不一定先送到（看轉場收尾的順序），這裡補一次；沒答過問卷時什麼都不做
            viewModel.onHomeHidden()
        }
    }

    // 主按鈕的落點。導航與付費牆都在這裡接：ViewModel 不認得路由（04 §2.2）
    LaunchedEffect(viewModel) {
        viewModel.playPlan.collect { plan ->
            when (plan) {
                is ConnectPlan.Local -> {
                    // 這一輪是「開播」按出來的：真的要進串流頁的這一刻才 arm（docs/28 §4.1）
                    liveViewModel.armFor(plan.hostId)
                    onStream(plan.hostId)
                }
                is ConnectPlan.Remote ->
                    if (viewModel.gateRemote(HomeAnalytics.SOURCE_HOME_REMOTE, onOpenPaywall)) {
                        liveViewModel.armFor(plan.hostId)
                        onOpenRemote(plan.hostId)
                    } else {
                        liveViewModel.clearPending()
                    }
                // 卡片的遠端把帳號與對應交給遠端連線頁引導，這兩個落點目前只有小工具的 planConnect 會給；
                // 留著接線，決策器哪天在首頁重新用上時不會落空
                is ConnectPlan.NeedsAccount -> {
                    liveViewModel.clearPending()
                    onOpenAccounts()
                }
                is ConnectPlan.NeedsPsnBinding -> {
                    liveViewModel.clearPending()
                    onOpenPsnMatch()
                }
                // 醫生頁的路由還不吃 reason，原因只進埋點
                is ConnectPlan.Doctor -> {
                    liveViewModel.clearPending()
                    onOpenDoctor(plan.hostId)
                }
            }
        }
    }

    // 「開播」（docs/28 §4.1、§4.3）：精靈或確認框把計劃交到 LiveLaunchRequests，這裡走跟「串流」
    // 同一條探索與喚醒（串流頁自己不會喚醒主機），落點在上面的 playPlan 收集裡 arm。
    // 這一輪沒走到落點（沒找到、被取消、卡片改成遠端）就把計劃丟掉，不留一個 Armed 讓下一次普通串流莫名開播
    val livePending by liveViewModel.pending.collectAsStateWithLifecycle()
    val liveQuick by liveViewModel.quickStart.collectAsStateWithLifecycle()
    val liveBusy by liveViewModel.busy.collectAsStateWithLifecycle()
    val liveOnAir by liveViewModel.onAir.collectAsStateWithLifecycle()
    var liveConfirmHost by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(livePending) {
        val request = livePending ?: return@LaunchedEffect
        // 卡片目前在遠端那一段就走遠端（人不在家），其餘一律走本地串流；手柄模式沒有畫面可播
        val mode = if (cards[request.hostId]?.mode == HostCardMode.REMOTE) HostCardMode.REMOTE else HostCardMode.STREAM
        viewModel.selectHost(request.hostId)
        viewModel.start(request.hostId, mode)
        withTimeoutOrNull(LIVE_PLAY_START_TIMEOUT_MS) { viewModel.play.first { it != null } }
        viewModel.play.first { it == null }
        delay(LIVE_PLAN_GRACE_MS)
        liveViewModel.clearPending()
    }

    // 好評引導（01 §4.9）：冷啟動後第一次停在首頁、等畫面落定才請求 Play 評分卡。
    // 判定在 ViewModel；這裡只負責「人真的在這一頁」。相容性公告橫幅不影響。
    val reviewPending by viewModel.reviewPromptPending.collectAsStateWithLifecycle()
    LaunchedEffect(reviewPending) {
        if (!reviewPending) return@LaunchedEffect
        var launched = false
        try {
            val activity = context.findActivity() ?: return@LaunchedEffect
            lifecycleOwner.lifecycle.withResumed { }
            delay(REVIEW_PROMPT_DELAY_MS)
            // 等待期間切走（進串流、付費牆、背景）就不追了，留到下一次冷啟動
            if (!lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@LaunchedEffect
            launched = true
            viewModel.launchReviewPrompt(activity)
        } finally {
            // 離開首頁（effect 被取消）也算放棄：回到首頁時可能剛玩完或剛關掉付費牆，那一刻不問
            if (!launched) viewModel.skipReviewPrompt()
        }
    }

    // 首次進入的導流問卷（21 §2）蓋在首頁之前：初值在 ViewModel 建構時同步算好，
    // 首幀就是問卷，不會先閃一下首頁。作答後淡入首頁；上面的探索與好評判定照常跑，
    // 首次啟動好評卡本來就不會觸發（條件要求「之前某次」達成），兩者不會撞。
    val welcomePending by viewModel.welcomeSurveyPending.collectAsStateWithLifecycle()
    val noConsoleTargets by viewModel.noConsoleTargets.collectAsStateWithLifecycle()
    // 「我沒有主機」面板（27 B1）。rememberSaveable：轉屏後面板還開著，曝光也不會重報（只在按下時報）
    var noConsoleSheetOpen by rememberSaveable { mutableStateOf(false) }
    // 這一次面板是從哪個入口打開的：曝光、點擊與 utm_medium 都用它（docs/38 B2）
    var noConsoleMedium by rememberSaveable { mutableStateOf(CrossPromo.MEDIUM_HOME_EMPTY) }
    // 面板開著時目標全裝好了（從商店回來）就自己收起來，不留一張空面板
    LaunchedEffect(noConsoleTargets) {
        if (noConsoleTargets.isEmpty()) noConsoleSheetOpen = false
    }
    // 精靈帳號步按了「我沒有 PlayStation 帳號或主機」回來（docs/38 B2）：自動打開面板。
    // 兩個導流 app 都已經裝了（沒有卡可放）就只回首頁，不彈空面板；不管哪一種都要 consume，
    // 否則轉屏或下次回到首頁又會再彈一次
    LaunchedEffect(openNoConsoleRequest) {
        if (!openNoConsoleRequest) return@LaunchedEffect
        if (noConsoleTargets.isNotEmpty()) {
            noConsoleMedium = CrossPromo.MEDIUM_WIZARD_ACCOUNT
            noConsoleSheetOpen = true
            viewModel.markNoConsoleSheetShown(CrossPromo.MEDIUM_WIZARD_ACCOUNT)
        }
        onOpenNoConsoleHandled()
    }
    // 包一層 Box：面板要疊在問卷與首頁之上，不靠 NavHost 外層容器的疊放方式
    Box(modifier = Modifier.fillMaxSize()) {
        Crossfade(
            targetState = welcomePending,
            animationSpec = tween(RemotePadTheme.motion.screenMillis),
            label = "welcomeSurvey",
        ) { showSurvey ->
            if (showSurvey) {
                WelcomeSurveyScreen(
                    onShown = viewModel::markWelcomeSurveyShown,
                    // 答「有主機」就直接進精靈（docs/38 B3），不先回首頁再讓人自己找「設定主機」。
                    // 先導航、問卷等首頁停止後才收（HomeViewModel.answerWelcomeConsole），首頁不會閃一下
                    onContinue = { if (viewModel.answerWelcomeConsole()) onSetupHost() },
                    onOpenTarget = { target -> viewModel.openWelcomeTarget(context, target) },
                    onSkip = viewModel::skipWelcomeSurvey,
                )
            } else {
                HomeContent(
                    state = state,
                    hostLive = hostLive,
                    discovering = discovering,
                    play = play,
                    cards = cards,
                    remoteLocked = remoteLocked,
                    viewModel = viewModel,
                    onController = onController,
                    onSetupHost = onSetupHost,
                    onAddHost = onAddHost,
                    onManageHosts = onManageHosts,
                    onOpenDoctor = onOpenDoctor,
                    onOpenFaq = onOpenFaq,
                    onOpenSettings = onOpenSettings,
                    liveLastDestinations = liveQuick?.destinations.orEmpty().map { it.label },
                    liveOnAir = liveOnAir,
                    liveBusy = liveBusy || livePending != null,
                    onGoLive = {
                        // 從選中的那一台開播（多台時直播卡上會寫是哪一台）
                        val hostId = (state.selectedHost ?: state.hosts.firstOrNull())?.hostId
                        when {
                            // 沒有主機也先進開播精靈（docs/38 B5）：741 次／504 人以前都撞在「先設定主機」的
                            // 對話框上。平台與金鑰先設好，精靈最後一步改成去設定主機
                            hostId == null -> {
                                viewModel.logLiveEntry(HomeAnalytics.LIVE_NO_HOST)
                                onOpenLiveSetup(null)
                            }
                            liveQuick != null -> {
                                viewModel.logLiveEntry(HomeAnalytics.LIVE_QUICK)
                                liveConfirmHost = hostId
                            }
                            else -> {
                                viewModel.logLiveEntry(HomeAnalytics.LIVE_SETUP)
                                onOpenLiveSetup(hostId)
                            }
                        }
                    },
                    showNoConsole = noConsoleTargets.isNotEmpty(),
                    onNoConsole = {
                        noConsoleMedium = CrossPromo.MEDIUM_HOME_EMPTY
                        noConsoleSheetOpen = true
                        viewModel.markNoConsoleSheetShown(CrossPromo.MEDIUM_HOME_EMPTY)
                    },
                )
            }
        }
        // 疊在問卷與首頁之上；問卷顯示時按鈕不存在，面板也就打不開
        NoConsoleSheet(
            visible = noConsoleSheetOpen && !welcomePending && noConsoleTargets.isNotEmpty(),
            targets = noConsoleTargets,
            onOpenTarget = { target ->
                noConsoleSheetOpen = false
                viewModel.openNoConsoleTarget(context, target, noConsoleMedium)
            },
            onDismiss = { noConsoleSheetOpen = false },
        )
        // 一鍵開播的確認框（docs/28 §4.3）：上次的平台，一顆「開播」、一顆「更改」
        val quick = liveQuick
        val confirmHost = liveConfirmHost
        if (quick != null && confirmHost != null) {
            LiveQuickStartDialog(
                quick = quick,
                onGoLive = { plan ->
                    liveConfirmHost = null
                    liveViewModel.request(confirmHost, plan)
                },
                onOpenPaywall = onOpenPaywall,
                onChange = {
                    liveConfirmHost = null
                    onOpenLiveSetup(confirmHost)
                },
                onDismiss = { liveConfirmHost = null },
            )
        }
    }
}

/** 首頁本體；問卷作答之後才畫。參數就是 [HomeScreen] 收集到的狀態與導航回呼。 */
@Composable
private fun HomeContent(
    state: HomeUiState,
    hostLive: Map<String, DiscoveredHost>,
    discovering: Boolean,
    play: PlayProgress?,
    cards: Map<String, HostCardUi>,
    remoteLocked: Boolean,
    viewModel: HomeViewModel,
    onController: (hostId: String) -> Unit,
    onSetupHost: () -> Unit,
    onAddHost: () -> Unit,
    onManageHosts: () -> Unit,
    onOpenDoctor: (hostId: String?) -> Unit,
    onOpenFaq: () -> Unit,
    onOpenSettings: () -> Unit,
    /** 上次開播的目的地名稱，直播卡上寫「上次播到」；空的＝還沒播過。 */
    liveLastDestinations: List<String>,
    liveOnAir: Boolean,
    /** 直播正在進行或正在交接：直播卡的「開播」停用，免得同時開兩場。 */
    liveBusy: Boolean,
    onGoLive: () -> Unit,
    /** 空狀態要不要畫「我沒有主機」（27 B1）：遠端總開關開、而且至少一個導流目標沒裝。 */
    showNoConsole: Boolean,
    onNoConsole: () -> Unit,
) {
    val colors = RemotePadTheme.colors
    // 背景鋪滿整個視窗、內容限寬置中（實機回饋 一-5：平板與手機橫放時整頁被拉成一條，
    // 卡片寬到一行只有幾個字）。背景與內容拆兩層，限寬才不會把漸層與格線也一起夾掉。
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .skyGradient()
            .gridTexture(),
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = CONTENT_MAX_WIDTH)
                .fillMaxWidth()
                .fillMaxHeight()
                .align(Alignment.TopCenter)
                .standardPageInsets()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = RemotePadDimens.pageHorizontal),
            verticalArrangement = Arrangement.spacedBy(RemotePadDimens.sectionGap),
        ) {
            TopBar(
                title = stringResource(R.string.app_name),
                subtitle = stringResource(R.string.home_subtitle),
                actions = {
                    // FAQ 放在設定的左邊：設定維持在最右角，位置一格都沒動（01 §4.9）
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextActionButton(text = stringResource(R.string.home_faq), onClick = onOpenFaq)
                        TextActionButton(text = stringResource(R.string.action_settings), onClick = onOpenSettings)
                    }
                },
            )

            // 相容性公告（Remote Config `compat_notice`，04 §4.6）：韌體更新把某條路打斷時，
            // 這是唯一不必等發版就能先講一聲的通道。放最上面、可關掉，關掉只對這一則有效。
            state.compatNotice?.let { notice ->
                WarningBanner(
                    text = notice,
                    actionText = stringResource(R.string.home_notice_dismiss),
                    onAction = viewModel::dismissCompatNotice,
                )
            }

            // 裝置能力軟提示（17 D4）：記憶體或硬體解碼器不過關時先講一聲，**不硬鎖**——
            // 已經付費的人不該被 app 擋在門外，他只需要知道差在哪、該退到哪一檔畫質。
            // 一生只出現一次，關掉的紀錄在 DataStore `device_warning_dismissed`。
            if (state.deviceWarningReasons.isNotEmpty()) {
                // 先 map 再 joinToString：joinToString 的 transform 不是 inline lambda，
                // stringResource 在裡面呼叫不到（map 是 inline，可以）
                val separator = stringResource(R.string.device_warning_reason_separator)
                val reasons = state.deviceWarningReasons
                    .map { reason -> stringResource(deviceWarningReasonRes(reason)) }
                    .joinToString(separator)
                WarningBanner(
                    text = stringResource(R.string.device_warning_body, reasons),
                    actionText = stringResource(R.string.home_notice_dismiss),
                    onAction = viewModel::dismissDeviceWarning,
                )
            }

            // 直播卡（docs/28 §4.1）：常駐、排在主機清單上面，沒有主機時也在。
            // 多台主機時寫明會從哪一台開播（選中的那一台，點主機卡就換）
            val liveHost = (state.selectedHost ?: state.hosts.firstOrNull())?.takeIf { state.hosts.size > 1 }
            LiveHomeCard(
                lastDestinations = liveLastDestinations,
                hostName = liveHost?.let { it.nickname.ifEmpty { it.lastAddress.orEmpty() } }?.takeIf { it.isNotBlank() },
                onAir = liveOnAir,
                // 任何一張卡正在找或喚醒時也停用：同時間只跑一個（launchPlan）
                enabled = !liveBusy && play == null,
                onGoLive = onGoLive,
            )

            // 首頁不再掛 VPN／非 Wi-Fi 警示條：卡片會先區網探索、找不到就切到遠端，
            // VPN 或行動網路下照樣連得上，警示只會嚇人。網路狀況交給連線醫生第 1、7 項講。

            // 頁頂那顆「繼續（手柄）」快速連線已拿掉（16 §6.3）：卡片會記住這台上次用手柄，
            // 打開首頁就停在手柄那一段，同一件事不必在頁頂再放一次。

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SectionLabel(text = stringResource(R.string.home_section_hosts))
                if (state.hosts.isNotEmpty()) {
                    TextActionButton(text = stringResource(R.string.home_manage_hosts), onClick = onManageHosts)
                }
            }
            if (state.hosts.isEmpty()) {
                // 說明講需求（27 B1）：96% 的人點了「設定主機」，沒主機的人到選主機那一步才發現用不了
                Column(modifier = Modifier.fillMaxWidth()) {
                    EmptyState(
                        title = stringResource(R.string.home_empty_title),
                        description = stringResource(R.string.home_empty_description),
                        actionText = stringResource(R.string.home_empty_action),
                        onAction = onSetupHost,
                    )
                    // 沒主機的出口常駐在主按鈕下面；層級比主按鈕低一階，只是文字按鈕
                    if (showNoConsole) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .pullUp(EMPTY_STATE_BOTTOM_PADDING - NO_CONSOLE_GAP),
                            contentAlignment = Alignment.Center,
                        ) {
                            TextActionButton(
                                text = stringResource(R.string.promo_no_console_action),
                                onClick = onNoConsole,
                            )
                        }
                    }
                }
            } else {
                state.hosts.forEachIndexed { index, host ->
                    StoredHostCard(
                        host = host,
                        index = index,
                        selected = host.hostId == state.selectedHostId,
                        discoveredState = hostLive[host.hostId]?.state,
                        // 只用這一輪探索回來的即時值；DB 裡的舊值不顯示（15 §2.4）
                        runningAppName = hostLive[host.hostId]
                            ?.takeIf { it.state == HostState.READY }
                            ?.runningAppName
                            ?.takeIf { it.isNotBlank() },
                        discovering = discovering,
                        card = cards[host.hostId],
                        remoteEnabled = state.remoteEnabled,
                        showProBadge = remoteLocked,
                        play = play?.takeIf { it.hostId == host.hostId },
                        // 別張卡正在找或喚醒時整排按鈕都停用：同時間只跑一個（launchPlan）
                        busy = play != null,
                        onClick = { viewModel.selectHost(host.hostId) },
                        onSelectMode = { mode ->
                            viewModel.selectHost(host.hostId)
                            viewModel.selectCardMode(host.hostId, mode)
                        },
                        onStart = { mode ->
                            viewModel.selectHost(host.hostId)
                            if (mode == HostCardMode.CONTROLLER) {
                                viewModel.startController(host.hostId)
                                onController(host.hostId)
                            } else {
                                viewModel.start(host.hostId, mode)
                            }
                        },
                        onCancelPlay = viewModel::cancelPlay,
                    )
                }
                TextActionButton(text = stringResource(R.string.home_add_host), onClick = onAddHost)
            }

            SectionLabel(text = stringResource(R.string.home_section_doctor))
            DoctorRow(
                index = 1,
                title = stringResource(R.string.home_doctor_title),
                description = stringResource(R.string.home_doctor_description),
                state = RpCheckState.PENDING,
                trailing = {
                    TextActionButton(
                        text = stringResource(R.string.home_doctor_action),
                        onClick = { onOpenDoctor(state.selectedHostId) },
                    )
                },
            )

            Spacer(modifier = Modifier.height(RemotePadDimens.sectionGap))
            Text(
                text = stringResource(R.string.home_footer_unofficial),
                style = RemotePadTheme.type.bodySmall.localized(),
                color = colors.textMuted,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = RemotePadDimens.sectionGap),
            )
        }
    }
}

/** EmptyState 自帶的底部留白（core-ui EmptyState 的 vertical padding）。 */
private val EMPTY_STATE_BOTTOM_PADDING = 32.dp

/** 「我沒有主機」與主按鈕的間距，和 EmptyState 內部元素的間距一致。 */
private val NO_CONSOLE_GAP = 12.dp

/**
 * 往上收 [by]，同時把佔位高度扣掉同樣的量：EmptyState 底部有固定留白，又不收額外的按鈕參數，
 * 文字按鈕直接接在下面會離主按鈕太遠、像另一個區塊。
 */
private fun Modifier.pullUp(by: Dp): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints)
    val offset = by.roundToPx().coerceIn(0, placeable.height)
    layout(placeable.width, placeable.height - offset) { placeable.place(0, -offset) }
}

/** 內容區寬度上限：橫放時不把卡片拉成一條（一-5）。 */
private val CONTENT_MAX_WIDTH = 560.dp

/** 「開播」交接後等首頁那一輪探索開跑的上限；超過就當沒跑起來（例如別張卡正在跑）。 */
private const val LIVE_PLAY_START_TIMEOUT_MS = 1_500L

/** 探索結束後再給落點這麼久去 arm；過了還沒被取走就丟掉這筆計劃。 */
private const val LIVE_PLAN_GRACE_MS = 1_000L

/** 進首頁那一輪探索跑多久（16 §6.2）。 */
private const val HOME_DISCOVERY_MS = 5_000L

/**
 * 首頁出現到請求評分卡之間的等待。評分卡是打擾而不是對某個動作的回應，
 * 等首頁完整畫出、狀態落定再從底下升上來，慢半拍反而不像故障。
 */
private const val REVIEW_PROMPT_DELAY_MS = 1_500L

/**
 * 主機卡（05 §7、16 §6.3）：名稱、位址、狀態列、「正在執行」，下面是三段切換、主按鈕與說明行。
 *
 * @param discoveredState 這一輪探索看到的狀態；null＝沒探到。
 * @param runningAppName 這一輪探索回報的執行中遊戲；null＝沒探到、不在執行、或主機沒報。
 * @param discovering 這一輪還在跑：還沒探到不等於不在，先說「找找看」再下結論。
 * @param card 選中的模式與說明行；ViewModel 還沒算出來的第一幀為 null，先當串流畫。
 * @param showProBadge 遠端那段要不要掛 PRO：只在遠端連線收費且未購買時掛（17 D10，現在免費，不掛）。
 * @param play 這張卡正在跑主按鈕的話是它的進度，否則 null。
 * @param busy 任一張卡正在找或喚醒；切換與主按鈕一律停用。
 */
@Composable
private fun StoredHostCard(
    host: StoredHostSummary,
    index: Int,
    selected: Boolean,
    discoveredState: HostState?,
    runningAppName: String?,
    discovering: Boolean,
    card: HostCardUi?,
    remoteEnabled: Boolean,
    showProBadge: Boolean,
    play: PlayProgress?,
    busy: Boolean,
    onClick: () -> Unit,
    onSelectMode: (HostCardMode) -> Unit,
    onStart: (HostCardMode) -> Unit,
    onCancelPlay: () -> Unit,
) {
    val generation = stringResource(
        if (host.isPs5) R.string.console_generation_5 else R.string.console_generation_4,
    )
    // 四種狀態（16 §6.2）。沒探到時分兩種講法：連過的那台只是現在不在這個網路上（遠端還有戲），
    // 從沒連過的那台則是還沒真的通過一次，講「離線」比「不在區網」誠實。
    val connectedBefore = host.lastConnectedAt != null
    val statusRes = when {
        discoveredState == HostState.READY -> R.string.home_host_status_lan_ready
        discoveredState == HostState.STANDBY -> R.string.home_host_status_lan_standby
        // 這一輪才剛開始廣播，這時候寫「不在區網」是在說一句還沒問完的話
        discovering -> R.string.home_host_status_searching
        connectedBefore -> R.string.home_host_status_away
        else -> R.string.home_host_status_offline
    }
    val status = when {
        discoveredState == HostState.READY -> RpStatus.READY
        discoveredState == HostState.STANDBY || discovering || connectedBefore -> RpStatus.IDLE
        else -> RpStatus.FAILED
    }
    val mode = card?.mode ?: HostCardMode.STREAM
    val modes = HostCardMode.entries
    val proBadge = stringResource(com.dylan.remotepad.core.ui.R.string.rp_tag_pro)
    val segments = modes.map { entry ->
        RpSegment(
            label = stringResource(entry.labelRes),
            badge = proBadge.takeIf { entry == HostCardMode.REMOTE && showProBadge },
        )
    }
    HostCard(
        name = host.nickname.ifEmpty { host.lastAddress.orEmpty() },
        address = host.lastAddress ?: generation,
        statusText = stringResource(statusRes),
        status = status,
        selected = selected,
        unitLabel = String.format(Locale.US, "UNIT %02d", index + 1),
        onClick = onClick,
        actions = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                // 「正在執行」（15 §2.4 P1）：緊接在狀態列下面，次要色與副標字級，
                // 不搶主按鈕的視線。遊戲名是主機報上來的原文，不翻譯也不截字尾以外的處理
                if (runningAppName != null) {
                    Text(
                        text = stringResource(R.string.home_host_running_app, runningAppName),
                        style = RemotePadTheme.type.bodySmall.localized(),
                        color = RemotePadTheme.colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                RpSegmented(
                    segments = segments,
                    selectedIndex = modes.indexOf(mode),
                    onSelect = { onSelectMode(modes[it]) },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                )
                PrimaryButton(
                    text = stringResource(
                        when (play?.phase) {
                            PlayPhase.SEARCHING -> R.string.home_play_searching
                            PlayPhase.WAKING -> R.string.home_play_waking
                            null -> mode.startRes
                        },
                    ),
                    onClick = { onStart(mode) },
                    // 遠端被後台關掉時唯一按不動的情況（10 §2 P1-11）；說明行會講「暫時無法使用」
                    enabled = !busy && !(mode == HostCardMode.REMOTE && !remoteEnabled),
                    modifier = Modifier.fillMaxWidth(),
                )
                val hint = card?.hint
                if (hint != null || play != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = hint?.let { stringResource(it.textRes) }.orEmpty(),
                            style = RemotePadTheme.type.bodySmall.localized(),
                            color = RemotePadTheme.colors.textSecondary,
                            modifier = Modifier.weight(1f),
                        )
                        // 探索與喚醒都是等待，不是無法中止的事：按鈕一變成進度就要有出口
                        if (play != null) {
                            TextActionButton(
                                text = stringResource(R.string.home_play_cancel),
                                onClick = onCancelPlay,
                            )
                        }
                    }
                }
            }
        },
    )
}

/** 三段切換上的標籤。 */
private val HostCardMode.labelRes: Int
    get() = when (this) {
        HostCardMode.STREAM -> R.string.home_mode_stream
        HostCardMode.REMOTE -> R.string.home_mode_remote
        HostCardMode.CONTROLLER -> R.string.home_mode_pad
    }

/** 主按鈕的文字，跟著選中的那段走。 */
private val HostCardMode.startRes: Int
    get() = when (this) {
        HostCardMode.STREAM -> R.string.home_start_stream
        HostCardMode.REMOTE -> R.string.home_start_remote
        HostCardMode.CONTROLLER -> R.string.home_start_pad
    }

private val CardHint.textRes: Int
    get() = when (this) {
        CardHint.STREAM_READY -> R.string.home_hint_stream_ready
        CardHint.STANDBY_WAKE -> R.string.home_hint_standby_wake
        CardHint.STREAM_AWAY -> R.string.home_hint_stream_away
        CardHint.REMOTE_DISABLED -> R.string.home_remote_disabled
        CardHint.REMOTE_FALLBACK -> R.string.home_hint_remote_fallback
        CardHint.REMOTE_LOCAL_AUTO -> R.string.home_remote_local_auto
        CardHint.REMOTE_NEEDS_MATCH -> R.string.home_remote_needs_match
        CardHint.REMOTE_HOST_OFF -> R.string.home_remote_host_off
        CardHint.REMOTE_LOCAL_HINT -> R.string.home_remote_local_hint
        CardHint.REMOTE_READY -> R.string.home_remote_subtitle
        CardHint.PAD_READY -> R.string.home_controller_subtitle
        CardHint.PAD_AWAY -> R.string.home_hint_pad_away
    }

/**
 * 裝置能力警示條裡每個原因的短語（17 D4）。
 *
 * 短語而不是整句：三項可能同時命中，一句一句排會變成一面牆，串成「A、B」讀起來才像人話。
 */
@StringRes
private fun deviceWarningReasonRes(reason: DeviceTierVerdict.Reason): Int = when (reason) {
    DeviceTierVerdict.Reason.RAM -> R.string.device_warning_reason_ram
    DeviceTierVerdict.Reason.LOW_RAM_DEVICE -> R.string.device_warning_reason_low_ram
    DeviceTierVerdict.Reason.NO_HW_H264 -> R.string.device_warning_reason_decoder
}
