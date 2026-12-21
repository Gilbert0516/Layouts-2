package com.dylan.remotepad.navigation

import android.net.Uri
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.feature.controller.ControllerRoutes
import com.dylan.remotepad.feature.controller.controllerGraph
import com.dylan.remotepad.feature.doctor.DoctorRoutes
import com.dylan.remotepad.feature.doctor.portForwardGraph
import com.dylan.remotepad.feature.doctor.doctorGraph
import com.dylan.remotepad.feature.doctor.R as DoctorR
import com.dylan.remotepad.feature.live.LiveRoutes
import com.dylan.remotepad.feature.live.liveGraph
import com.dylan.remotepad.feature.live.panel.LiveGlobalHost
import com.dylan.remotepad.feature.stream.StreamRoutes
import com.dylan.remotepad.feature.stream.remoteConnectGraph
import com.dylan.remotepad.feature.stream.streamGraph
import com.dylan.remotepad.feature.hosts.HostsRoutes
import com.dylan.remotepad.feature.hosts.account.AccountsScreen
import com.dylan.remotepad.feature.hosts.psn.PsnDeviceMatchScreen
import com.dylan.remotepad.feature.hosts.manage.HostDetailScreen
import com.dylan.remotepad.feature.hosts.manage.HostsScreen
import com.dylan.remotepad.feature.hosts.wizard.WizardFinish
import com.dylan.remotepad.feature.hosts.wizard.WizardScreen
import com.dylan.remotepad.about.AboutScreen
import com.dylan.remotepad.about.LicensesScreen
import com.dylan.remotepad.about.PrivacyScreen
import com.dylan.remotepad.R
import com.dylan.remotepad.faq.FaqAction
import com.dylan.remotepad.faq.FaqAnalytics
import com.dylan.remotepad.faq.FaqScreen
import com.dylan.remotepad.faq.FaqViewModel
import com.dylan.remotepad.faq.openFaqUrl
import com.dylan.remotepad.home.HomeScreen
import com.dylan.remotepad.paywall.PaywallRouter
import com.dylan.remotepad.paywall.PaywallScreen
import com.dylan.remotepad.settings.AppearanceScreen
import com.dylan.remotepad.settings.QualityScreen
import com.dylan.remotepad.settings.copilot.CopilotSettingsScreen
import com.dylan.remotepad.settings.copilot.VoiceCommandsScreen
import com.dylan.remotepad.settings.SettingsScreen
import com.dylan.remotepad.support.SupportEmail
import com.dylan.remotepad.support.rememberReportSender

/** 路由常數。 */
object Routes {
    const val HOME = "home"
    const val SETTINGS = "settings"
    const val APPEARANCE = "settings/appearance"
    const val QUALITY = "settings/quality"

    /** AI 副駕駛設定頁與語音指令表（docs/23/06 §3.6）；Remote Config 關掉時設定頁不出入口。 */
    const val COPILOT = "settings/copilot"
    const val COPILOT_VOICE = "settings/copilot/voice"
    const val ABOUT = "about"
    const val PRIVACY = "about/privacy"
    const val LICENSES = "about/licenses"
    const val PAYWALL = "paywall?source={source}"

    /**
     * 常見問題（01 §4.9）。掛在頂層而不是 settings 底下：它有兩個入口，其中一個就在首頁，
     * 路徑掛在 settings 之下會讓返回堆疊讀起來像是從設定進來的。
     */
    const val FAQ = "faq?source={source}"

    const val ARG_SOURCE = "source"

    /**
     * 首頁 back stack entry 的 SavedStateHandle 旗標：回到首頁時打開「沒有主機」面板（docs/38 B2）。
     * 由主機精靈帳號步的出口寫入，首頁處理完清成 false；跟著 entry 存活，重開 app 不會再自動彈。
     */
    const val KEY_OPEN_NO_CONSOLE = "open_no_console"

    /** 付費牆路由；[source] 是 04 §5.5 的四個付費點代號之一。 */
    fun paywall(source: String): String = "paywall?source=${Uri.encode(source)}"

    /**
     * 常見問題；[source] 是 `FaqAnalytics.SOURCE_HOME` 或 `SOURCE_SETTINGS`。
     * 做成路由參數而不是全域變數：兩個入口的返回堆疊不同，用共享狀態記「上次從哪進來」
     * 在返回與重建之後很容易記成錯的那一個。
     */
    fun faq(source: String): String = "faq?source=${Uri.encode(source)}"
}

/**
 * 導航圖。頁面轉場依 05 §8.2：220ms 淡入加 8dp 上移；動畫關閉時時長為 0。
 *
 * @param startDestination 一律是首頁：啟動先看到產品本身，配對由首頁的入口進精靈，
 * 精靈本身可以跳過（01 §5.1）。feature-hosts 的路由常數在 [HostsRoutes]。
 */
@Composable
fun AppNavHost(
    startDestination: String = Routes.HOME,
    navController: NavHostController = rememberNavController(),
) {
    val motion = RemotePadTheme.motion
    val density = LocalDensity.current
    val offsetPx = with(density) { motion.screenOffset.roundToPx() }
    val context = LocalContext.current
    // 付費牆入口統一走 PaywallRouter（04 §5.5）；Compose 付費牆頁就緒後由它接手
    val openPaywall: (String) -> Unit = { source -> PaywallRouter.launch(context, source) }
    // 連線醫生頁的「寄信給我們」（01 §4.9）；支援信箱未定案時為 null，按鈕不顯示
    val sendDoctorReport = rememberReportSender(stringResource(DoctorR.string.doctor_feedback_subject))

    Box(modifier = Modifier.fillMaxSize()) {
        NavHost(
            navController = navController,
            startDestination = startDestination,
            enterTransition = {
                fadeIn(tween(motion.screenMillis)) +
                    slideInVertically(tween(motion.screenMillis)) { offsetPx }
            },
            exitTransition = { fadeOut(tween(motion.screenMillis)) },
            popEnterTransition = { fadeIn(tween(motion.screenMillis)) },
            popExitTransition = { fadeOut(tween(motion.screenMillis)) },
        ) {
            composable(Routes.HOME) { entry ->
                // 精靈帳號步「我沒有 PlayStation 帳號或主機」留下的旗標（docs/38 B2）。
                // 要讀 entry 自己的 handle：HomeViewModel 注入的 SavedStateHandle 是另一個實例，
                // 在這裡寫的值它看不到
                val openNoConsole by entry.savedStateHandle
                    .getStateFlow(Routes.KEY_OPEN_NO_CONSOLE, false)
                    .collectAsStateWithLifecycle()
                HomeScreen(
                    onController = { hostId -> navController.navigate(ControllerRoutes.controller(hostId)) },
                    onStream = { hostId -> navController.navigate(StreamRoutes.stream(hostId)) },
                    onSetupHost = { navController.navigate(HostsRoutes.setupHost()) },
                    onAddHost = { navController.navigate(HostsRoutes.addHost()) },
                    onManageHosts = { navController.navigate(HostsRoutes.HOSTS) },
                    onOpenDoctor = { hostId -> navController.navigate(DoctorRoutes.doctor(hostId)) },
                    onOpenRemote = { hostId ->
                        navController.navigate(StreamRoutes.remoteConnect(hostId))
                    },
                    // 一顆 Play 判定「缺帳號」「缺主機對應」時的兩個落點（16 §6.2）。
                    // 兩條路由都不吃回跳參數，所以做完停在那一頁，回首頁再按一次 Play 即可；
                    // 落點比例看 home_play 埋點。
                    onOpenAccounts = { navController.navigate(HostsRoutes.ACCOUNTS) },
                    onOpenPsnMatch = { navController.navigate(HostsRoutes.psnMatch()) },
                    onOpenPaywall = { source -> navController.navigate(Routes.paywall(source)) },
                    onOpenFaq = { navController.navigate(Routes.faq(FaqAnalytics.SOURCE_HOME)) },
                    onOpenSettings = { navController.navigate(Routes.SETTINGS) },
                    onOpenLiveSetup = { hostId -> navController.navigate(LiveRoutes.setup(hostId)) },
                    openNoConsoleRequest = openNoConsole,
                    onOpenNoConsoleHandled = { entry.savedStateHandle[Routes.KEY_OPEN_NO_CONSOLE] = false },
                )
            }
            composable(Routes.SETTINGS) {
                SettingsScreen(
                    onBack = { navController.popBackStack() },
                    onOpenAppearance = { navController.navigate(Routes.APPEARANCE) },
                    onOpenHosts = { navController.navigate(HostsRoutes.HOSTS) },
                    onOpenAccounts = { navController.navigate(HostsRoutes.ACCOUNTS) },
                    // 先進佈局清單（19 B2c），在那裡改名、刪除或點進編輯器
                    onOpenLayouts = { navController.navigate(ControllerRoutes.layouts()) },
                    onOpenGamepads = { navController.navigate(ControllerRoutes.GAMEPADS) },
                    onOpenDoctor = { navController.navigate(DoctorRoutes.doctor()) },
                    onOpenQuality = { navController.navigate(Routes.QUALITY) },
                    onOpenPrivacy = { navController.navigate(Routes.PRIVACY) },
                    onOpenAbout = { navController.navigate(Routes.ABOUT) },
                    onOpenRemoteMatch = { navController.navigate(HostsRoutes.psnMatch()) },
                    onOpenPortForward = { navController.navigate(DoctorRoutes.portForward()) },
                    onOpenCopilot = { navController.navigate(Routes.COPILOT) },
                    onOpenLiveDestinations = { navController.navigate(LiveRoutes.DESTINATIONS) },
                    onOpenLiveScene = { navController.navigate(LiveRoutes.SCENE) },
                    onOpenPaywall = openPaywall,
                )
            }
            composable(Routes.QUALITY) {
                QualityScreen(
                    onBack = { navController.popBackStack() },
                    onOpenPaywall = openPaywall,
                )
            }
            composable(Routes.COPILOT) {
                CopilotSettingsScreen(
                    onBack = { navController.popBackStack() },
                    onOpenVoiceCommands = { navController.navigate(Routes.COPILOT_VOICE) },
                )
            }
            composable(Routes.COPILOT_VOICE) {
                VoiceCommandsScreen(onBack = { navController.popBackStack() })
            }

            // ---- 關於系列：關於、隱私、開源授權（M1 第 5 週；04 §4.1 關於頁二級頁） ----
            composable(Routes.ABOUT) {
                AboutScreen(
                    onBack = { navController.popBackStack() },
                    onOpenFaq = { navController.navigate(Routes.faq(FaqAnalytics.SOURCE_SETTINGS)) },
                    onOpenLicenses = { navController.navigate(Routes.LICENSES) },
                    onOpenPrivacy = { navController.navigate(Routes.PRIVACY) },
                )
            }

            // ---- FAQ（M1 第 5 週；01 §4.9，依 android-faq-page skill） ----
            composable(
                route = Routes.FAQ,
                arguments = listOf(
                    navArgument(Routes.ARG_SOURCE) { type = NavType.StringType; defaultValue = "" },
                ),
            ) { entry ->
                val faqViewModel: FaqViewModel = hiltViewModel()
                val feedbackSubject = stringResource(R.string.feedback_subject)
                // 客服信箱未定案（04 §1.3）時整張頁尾卡與 Email 按鈕都不顯示
                val sendFeedback: (() -> Unit)? = if (!SupportEmail.isAvailable(context)) {
                    null
                } else {
                    { faqViewModel.sendFeedback(context, feedbackSubject) }
                }

                FaqScreen(
                    // 讀不到就當首頁進來的：埋點少一維總比整條事件打不出去好
                    source = entry.arguments?.getString(Routes.ARG_SOURCE)
                        ?.takeIf { it.isNotBlank() }
                        ?: FaqAnalytics.SOURCE_HOME,
                    onBack = { navController.popBackStack() },
                    onContactSupport = sendFeedback,
                    onAction = { action ->
                        when (action) {
                            // 從設定進來的（home → settings → about → faq）點「開啟設定」會退回原本那個
                            // 設定頁，而不是在它上面再疊一層；從首頁進來的堆疊裡沒有目標，popUpTo
                            // 找不到只會記一條 log，照常前進。其他目標（精靈、主機清單）同一個道理
                            is FaqAction.Navigate -> navController.navigate(action.route) {
                                launchSingleTop = true
                                popUpTo(action.route)
                            }
                            is FaqAction.Email -> sendFeedback?.invoke()
                            is FaqAction.Url -> openFaqUrl(context, action.url)
                        }
                    },
                )
            }
            composable(Routes.PRIVACY) {
                PrivacyScreen(onBack = { navController.popBackStack() })
            }
            composable(Routes.LICENSES) {
                LicensesScreen(onBack = { navController.popBackStack() })
            }

            // ---- 付費牆（M1 第 5 週；01 §4.10、04 §5.5）：四個付費點與 corekit 的 ProGate 都落到這裡 ----
            composable(
                route = Routes.PAYWALL,
                arguments = listOf(
                    navArgument(Routes.ARG_SOURCE) { type = NavType.StringType; defaultValue = "" },
                ),
            ) {
                PaywallScreen(
                    onBack = { navController.popBackStack() },
                    onOpenPrivacy = { navController.navigate(Routes.PRIVACY) },
                )
            }

            // ---- feature-controller：控制器頁與佈局編輯器（M1 第 3 週） ----
            controllerGraph(
                onExit = { navController.popBackStack() },
                onSwitchToStream = { hostId ->
                    navController.navigate(StreamRoutes.stream(hostId)) {
                        popUpTo(Routes.HOME)
                    }
                },
                onOpenEditor = { layoutId, landscape ->
                    navController.navigate(ControllerRoutes.editor(layoutId, landscape))
                },
                onEditorDone = { savedLayoutId ->
                    // 編輯內建佈局會另存成新 id；把它交回上一頁（手柄頁會改選這一份，清單頁不讀）。
                    // 沒存過就不寫，免得蓋掉上一頁已經在用的選擇（19 B2c）
                    if (savedLayoutId != null) {
                        navController.previousBackStackEntry?.savedStateHandle
                            ?.set(ControllerRoutes.RESULT_SAVED_LAYOUT_ID, savedLayoutId)
                    }
                    navController.popBackStack()
                },
                onGamepadsDone = { navController.popBackStack() },
                onLayoutsDone = { navController.popBackStack() },
                onOpenGamepads = { navController.navigate(ControllerRoutes.GAMEPADS) },
                onOpenDoctor = { hostId -> navController.navigate(DoctorRoutes.doctor(hostId)) },
            )

            // ---- feature-stream：串流頁免費檔（M1 第 4 週） ----
            streamGraph(
                onExit = { navController.popBackStack() },
                onOpenDoctor = { hostId ->
                    navController.navigate(DoctorRoutes.doctor(hostId)) {
                        popUpTo(Routes.HOME)
                    }
                },
                onSwitchToController = { hostId ->
                    navController.navigate(ControllerRoutes.controller(hostId)) {
                        popUpTo(Routes.HOME)
                    }
                },
                onOpenPaywall = openPaywall,
                // AI 副駕駛字幕條的「去設定」（docs/23/06 §3.6）：串流會話不關，同付費牆的做法
                onOpenCopilotSettings = { navController.navigate(Routes.COPILOT) },
            )

            // 遠端連線的進度頁（07 §9.1）。打通之後直接換成串流頁，並把進度頁從堆疊移除：
            // 使用者按返回時不該回到一個已經跑完的進度畫面。
            remoteConnectGraph(
                onBack = { navController.popBackStack() },
                onReady = { hostId ->
                    navController.navigate(StreamRoutes.stream(hostId, remote = true)) {
                        popUpTo(StreamRoutes.REMOTE_CONNECT) { inclusive = true }
                    }
                },
                onOpenDoctor = { hostId -> navController.navigate(DoctorRoutes.doctor(hostId)) },
                // 失敗頁的兩顆引導按鈕（10 §2 P1-8）：文案叫使用者「去登入」「去對應主機」，
                // 路就必須在這裡接上，否則使用者要自己回首頁再找進設定。
                // 兩條都用既有路由，不另開頁面。
                onOpenAccounts = { navController.navigate(HostsRoutes.ACCOUNTS) },
                onOpenMatch = { navController.navigate(HostsRoutes.psnMatch()) },
                // 失敗頁的「PSN 連線代理設定」：代理那一列在設定頁網路區
                onOpenPsnProxy = { navController.navigate(Routes.SETTINGS) },
                onOpenPairing = { navController.navigate(HostsRoutes.setupHost()) },
            )

            // ---- feature-live：開播精靈全頁與目的地管理（docs/28 §4.1、§4.3） ----
            // 串流頁裡的直播面板與純淨模式導播台是疊層掛鉤，不是路由（feature-live 的 LiveHooksModule）
            liveGraph(
                onBack = { navController.popBackStack() },
                // 精靈把計劃交給首頁（LiveLaunchRequests）後回到首頁：首頁走跟「串流」同一條探索與喚醒，
                // 接上主機的那一刻才 arm 並進串流頁。堆疊裡沒有首頁時（理論上不會）就把首頁墊回去
                onStartStream = {
                    if (!navController.popBackStack(Routes.HOME, inclusive = false)) {
                        navController.navigate(Routes.HOME) {
                            popUpTo(navController.graph.id) { inclusive = true }
                            launchSingleTop = true
                        }
                    }
                },
                onOpenPaywall = { source -> navController.navigate(Routes.paywall(source)) },
                // 沒主機也進得來開播精靈（docs/38 B5）：最後一步「設定主機」進主機精靈，
                // 平台與金鑰已經存好，設好主機回首頁就是一鍵開播
                onSetupHost = { navController.navigate(HostsRoutes.setupHost()) },
            )

            // ---- feature-doctor：連線醫生 v1（M1 第 5 週） ----
            doctorGraph(
                onBack = { navController.popBackStack() },
                onSendReport = sendDoctorReport,
                onOpenPortForward = { hostId -> navController.navigate(DoctorRoutes.portForward(hostId)) },
                // 醫生常是從設定頁進來的（設定 → 連線醫生 → 去設定）：照 FAQ 的做法退回原本那個設定頁，
                // 不在醫生上面再疊一層；堆疊裡沒有設定頁時 popUpTo 找不到，照常前進
                onOpenSettings = {
                    navController.navigate(Routes.SETTINGS) {
                        launchSingleTop = true
                        popUpTo(Routes.SETTINGS)
                    }
                },
            )
            portForwardGraph(onBack = { navController.popBackStack() })

            // ---- feature-hosts：精靈、主機管理、帳號（04 §2.2：feature 不互相依賴，這裡接線） ----
            composable(
                route = HostsRoutes.WIZARD,
                arguments = listOf(
                    navArgument(HostsRoutes.ARG_STEP) { type = NavType.StringType; defaultValue = "0" },
                    navArgument(HostsRoutes.ARG_HOST) { type = NavType.StringType; defaultValue = "" },
                ),
            ) {
                WizardScreen(
                    onFinished = { destination, hostId ->
                        // 精靈完成後首頁成為新的根，返回鍵不會回到精靈
                        val target = when {
                            destination == WizardFinish.CONTROLLER && hostId != null ->
                                ControllerRoutes.controller(hostId)
                            destination == WizardFinish.STREAM && hostId != null ->
                                StreamRoutes.stream(hostId)
                            else -> Routes.HOME
                        }
                        // 先把首頁墊到底：直接 popUpTo 整棵圖再進沉浸頁，堆疊只剩沉浸頁一個 entry，
                        // 控制器／串流的 onExit（popBackStack）什麼都退不掉、系統返回直接關 app
                        // （實機回饋 二-10）。首頁永遠在下面，退出才回得去。
                        navController.navigate(Routes.HOME) {
                            popUpTo(navController.graph.id) { inclusive = true }
                            launchSingleTop = true
                        }
                        if (target != Routes.HOME) navController.navigate(target)
                    },
                    onExit = {
                        if (!navController.popBackStack()) {
                            navController.navigate(Routes.HOME) {
                                popUpTo(navController.graph.id) { inclusive = true }
                                launchSingleTop = true
                            }
                        }
                    },
                    // 帳號步的「我沒有 PlayStation 帳號或主機」（docs/38 B2）：回首頁並打開「沒有主機」面板。
                    // 旗標寫在首頁 entry 的 SavedStateHandle 上，首頁讀到就開；
                    // 從開播精靈轉進來的也一起退掉，直接回到首頁
                    onNoConsole = {
                        val home = runCatching { navController.getBackStackEntry(Routes.HOME) }.getOrNull()
                        if (home != null) {
                            home.savedStateHandle[Routes.KEY_OPEN_NO_CONSOLE] = true
                            navController.popBackStack(Routes.HOME, inclusive = false)
                        } else {
                            navController.popBackStack()
                        }
                    },
                )
            }
            composable(HostsRoutes.HOSTS) {
                HostsScreen(
                    onBack = { navController.popBackStack() },
                    onAddHost = { navController.navigate(HostsRoutes.addHost()) },
                    onOpenHost = { hostId -> navController.navigate(HostsRoutes.hostDetail(hostId)) },
                )
            }
            composable(
                route = HostsRoutes.HOST_DETAIL,
                arguments = listOf(navArgument(HostsRoutes.ARG_HOST_ID) { type = NavType.StringType }),
            ) {
                HostDetailScreen(
                    onBack = { navController.popBackStack() },
                    onRepair = { hostId -> navController.navigate(HostsRoutes.repair(hostId)) },
                    onDeleted = { navController.popBackStack() },
                )
            }
            composable(HostsRoutes.ACCOUNTS) {
                AccountsScreen(onBack = { navController.popBackStack() })
            }
            // 主機對應（07 §3.5）：PSN 只給暱稱，本地主鍵是探索回來的 host id，兩邊要在這裡對一次
            composable(
                route = HostsRoutes.PSN_MATCH,
                arguments = listOf(
                    navArgument(HostsRoutes.ARG_ACCOUNT) {
                        type = NavType.StringType
                        defaultValue = ""
                    },
                ),
            ) {
                PsnDeviceMatchScreen(
                    onBack = { navController.popBackStack() },
                    onOpenAccounts = { navController.navigate(HostsRoutes.ACCOUNTS) },
                )
            }
            composable(Routes.APPEARANCE) {
                AppearanceScreen(onBack = { navController.popBackStack() })
            }
        }

        // 直播的總結卡與失敗提示（docs/28 §7.8）：直播結束時串流頁可能已經關了，放在根部蓋在每一頁上。
        // 串流頁的疊層在場時它自己讓位，不會跟串流頁裡那一張重複
        LiveGlobalHost(onOpenPaywall = { source -> navController.navigate(Routes.paywall(source)) })
    }
}
