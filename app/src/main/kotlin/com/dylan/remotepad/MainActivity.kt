package com.dylan.remotepad

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.dylan.remotepad.core.data.prefs.UiPreferences
import com.dylan.remotepad.core.data.repo.HostRepository
import com.dylan.remotepad.core.session.FormFactor
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.core.ui.theme.UiTheme
import com.dylan.remotepad.core.ui.theme.rememberAnimationsEnabled
import com.dylan.remotepad.navigation.AppNavHost
import com.dylan.remotepad.navigation.Routes
import com.dylan.remotepad.paywall.PaywallRouter
import com.dylan.remotepad.feature.tv.ui.TvTheme
import com.dylan.remotepad.tv.TvNavHost
import com.dylan.remotepad.update.InAppUpdater
import com.dylan.remotepad.update.UpdateReadyBar
import com.dylan.remotepad.update.showsUpdateBar
import com.dylan.remotepad.widget.LaunchRequest
import com.dylan.remotepad.widget.openLaunchRequest
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

/**
 * 唯一的 Activity。主題來自 core-data 的偏好，切換時整棵樹重組（05 §2.1）。
 */
@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject
    lateinit var uiPreferences: UiPreferences

    @Inject
    lateinit var hostRepository: HostRepository

    /** Play 應用內更新（docs/38 A2）：跟著這個 Activity 的生命週期，TV 不啟用。 */
    @Inject
    lateinit var inAppUpdater: InAppUpdater

    /** 小工具帶進來、還沒導航的請求（01 §4.6）。 */
    private val pendingLaunch = mutableStateOf<LaunchRequest?>(null)

    /**
     * 這台是不是 TV（docs/11 D1）。同一個 AAB，只在這裡決定畫哪一張導航圖；
     * 裝置形態在行程內不會變，讀一次就好。
     */
    private val isTv: Boolean by lazy { FormFactor.of(this) == FormFactor.TV }

    /** 主題偏好第一次讀到之前，splash 不退場。只在主執行緒讀寫（預繪製回呼與組合的 SideEffect）。 */
    private var themeReady = false

    override fun onCreate(savedInstanceState: Bundle?) {
        // 必須在 super.onCreate 之前：它負責把視窗主題從 Theme.RemotePad.Splash 換回 Theme.RemotePad
        val splash = installSplashScreen()
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // splash 是品牌色、不隨主題變（docs/14 §5）。偏好沒讀到就放行，首幀會先畫預設 HUD、
        // 下一幀才換成使用者選的主題，Mecha／Sunset 使用者每次冷啟動都會看到一次跳色
        splash.setKeepOnScreenCondition { !themeReady }
        // 刻意不註冊 setOnExitAnimationListener，退場交給系統預設（27 D2）。
        // 註冊了退場監聽，系統才會把 splash 從啟動視窗轉移到 app 視窗自己收（ActivityRecord
        // .transferSplashScreenIfNeeded 看的 mHandleExitSplashScreen，來自 resume 時回報的
        // isHandleSplashScreenExit）；這條轉移路在 Oppo API 33 上會在 ActivityThread
        // .syncTransferSplashscreenViewTransaction 對 null 的 startingWindowLeash 呼叫 hide 而崩潰，
        // 框架沒有判空。不註冊就整條不走，代價只是少一段 200ms 的淡出。
        // 主題跳色仍由上面的 keep 條件擋：主題讀到、首幀畫好之前 splash 不退場，跟淡出無關。
        // 只在第一次建立時讀：重建時拿到的還是同一個 Intent，再讀一次會把使用者已經退出的頁面又打開
        if (savedInstanceState == null) takeLaunchRequest(intent)
        // TV 整個不走應用內更新：橫條只畫在手機與平板，TV 下載完也沒地方讓人按重新啟動
        if (!isTv) inAppUpdater.attach(this)
        setContent {
            // 初值是 null 而不是預設主題：讀到之前什麼都不畫，由 splash 蓋著
            val themeKey by uiPreferences.theme.collectAsStateWithLifecycle<String?>(
                initialValue = null,
            )
            val theme = UiTheme.fromKey(themeKey ?: return@setContent)
            SideEffect { themeReady = true }
            // navController 提升到這裡，付費牆入口才接得上：corekit 的 ProGate 與 app 內的
            // 四個付費點都走 PaywallRouter，統一落到 NavHost 的 paywall 路由（04 §5.5）
            val navController = rememberNavController()
            DisposableEffect(navController) {
                PaywallRouter.launcher = { _, source ->
                    navController.navigate(Routes.paywall(source)) { launchSingleTop = true }
                }
                onDispose { PaywallRouter.launcher = null }
            }
            // 小工具的「連線」：extras 不可信，主機查不到就只回首頁。以請求本身當 key，
            // 處理完才清掉——先清會讓 key 變動、把正在跑的這個 effect 自己取消
            val launch = pendingLaunch.value
            LaunchedEffect(launch) {
                if (launch == null) return@LaunchedEffect
                val exists = hostRepository.observeHost(launch.hostId).first() != null
                navController.openLaunchRequest(launch, hostExists = exists)
                pendingLaunch.value = null
            }
            ThemedRoot(theme) {
                if (isTv) {
                    // TV 用自己的導航圖；付費牆沿用同一個 Routes.PAYWALL，上面的 PaywallRouter 照樣接得上
                    TvTheme { TvNavHost(navController = navController) }
                } else {
                    // 起始頁一律是首頁：先讓人看到產品本身，配對由首頁的「設定主機」入口進精靈
                    // （01 §5.1）。這裡不再讀偏好判斷，首幀也就不必等 DataStore。
                    Box(modifier = Modifier.fillMaxSize()) {
                        AppNavHost(startDestination = Routes.HOME, navController = navController)
                        // 疊在 NavHost 上方、貼底：更新下載完才出現，按下去 Play 會重啟 app 裝新版。
                        // 只在首頁、設定、關於、FAQ 這些殼層頁出現，串流、控制器、直播、付費牆不蓋
                        val route = navController.currentBackStackEntryAsState().value?.destination?.route
                        UpdateReadyBar(
                            visible = inAppUpdater.readyToInstall.value && showsUpdateBar(route),
                            onRestart = inAppUpdater::completeUpdate,
                            modifier = Modifier.align(Alignment.BottomCenter),
                        )
                    }
                }
            }
        }
    }

    // launchMode 是 singleTop：app 已經開著時，小工具的「連線」從這裡進來
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        takeLaunchRequest(intent)
    }

    /** 讀出小工具請求並從 Intent 移除，避免之後重建或再次讀 Intent 時又導一次。 */
    private fun takeLaunchRequest(intent: Intent?) {
        // TV 沒有桌面小工具，TV 導航圖裡也沒有控制器路由可去；理論上不會收到，收到也不理
        if (isTv) return
        val request = LaunchRequest.from(intent) ?: return
        LaunchRequest.clear(intent)
        pendingLaunch.value = request
    }
}

/**
 * 主題根。切換主題時不重建導航樹（NavHost 只能有一份），改以頁面底色做 250ms 淡出遮罩，
 * 視覺上等同 05 §8.2 的交叉淡化。
 */
@Composable
private fun ThemedRoot(theme: UiTheme, content: @Composable () -> Unit) {
    val animationsEnabled = rememberAnimationsEnabled()
    var previous by remember { mutableStateOf(theme) }
    var veil by remember { mutableStateOf(false) }
    LaunchedEffect(theme) {
        if (previous != theme) {
            previous = theme
            if (animationsEnabled) {
                veil = true
                delay(THEME_FADE_MS.toLong())
                veil = false
            }
        }
    }
    val veilAlpha by animateFloatAsState(
        targetValue = if (veil) 1f else 0f,
        animationSpec = tween(if (animationsEnabled) THEME_FADE_MS else 0),
        label = "themeVeil",
    )

    RemotePadTheme(theme = theme) {
        Box(modifier = Modifier.fillMaxSize()) {
            content()
            if (veilAlpha > 0.01f) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer { alpha = veilAlpha }
                        .background(RemotePadTheme.colors.background),
                )
            }
        }
    }
}

private const val THEME_FADE_MS = 250
