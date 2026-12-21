package com.dylan.remotepad.tv

import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.dylan.remotepad.R
import com.dylan.remotepad.about.LicensesScreen
import com.dylan.remotepad.about.PrivacyScreen
import com.dylan.remotepad.core.ui.theme.RemotePadTheme
import com.dylan.remotepad.feature.stream.StreamRoutes
import com.dylan.remotepad.feature.tv.TvRoutes
import com.dylan.remotepad.feature.tv.pairing.TvPairingScreen
import com.dylan.remotepad.feature.tv.stream.TvStreamScreen
import com.dylan.remotepad.feature.tv.ui.TvOverscanFrame
import com.dylan.remotepad.navigation.Routes
import com.dylan.remotepad.paywall.PaywallScreen

/**
 * Android TV 的導航圖（docs/11 §3.2 批次 6）。組在 app 而不是 feature-tv：
 * 付費牆、隱私、開源授權都在 app 模組（docs/11 D1）。
 *
 * TV 首版不接遠端連線、連線醫生、FAQ、小工具、好評引導與快速連線（docs/11 D3），
 * 所以這張圖只有首頁、配對、串流、設定四個 TV 頁，加上沿用的付費牆與兩個關於頁。
 * 沿用的手機頁一律包 [TvOverscanFrame]，內容才不會被電視的 overscan 裁掉。
 *
 * 轉場只做淡入淡出：手機版的 8dp 上移在大螢幕上看起來像畫面在抖。
 */
@Composable
fun TvNavHost(navController: NavHostController = rememberNavController()) {
    val motion = RemotePadTheme.motion
    val openPaywall: (String) -> Unit = { source ->
        navController.navigate(Routes.paywall(source)) { launchSingleTop = true }
    }

    NavHost(
        navController = navController,
        startDestination = TvRoutes.HOME,
        enterTransition = { fadeIn(tween(motion.screenMillis)) },
        exitTransition = { fadeOut(tween(motion.screenMillis)) },
        popEnterTransition = { fadeIn(tween(motion.screenMillis)) },
        popExitTransition = { fadeOut(tween(motion.screenMillis)) },
    ) {
        composable(TvRoutes.HOME) {
            TvHomeScreen(
                onOpenHost = { hostId -> navController.navigate(TvRoutes.stream(hostId)) },
                onAddHost = { navController.navigate(TvRoutes.PAIRING) },
                onOpenSettings = { navController.navigate(TvRoutes.SETTINGS) },
                onOpenPaywall = openPaywall,
            )
        }

        composable(TvRoutes.PAIRING) {
            TvPairingScreen(
                onPaired = { _ ->
                    // 配對完回首頁，配對頁不留在堆疊裡：返回鍵不該又回到一個已經完成的精靈
                    if (!navController.popBackStack(TvRoutes.HOME, inclusive = false)) {
                        navController.navigate(TvRoutes.HOME) {
                            popUpTo(navController.graph.id) { inclusive = true }
                            launchSingleTop = true
                        }
                    }
                },
                onBack = { navController.popBackStack() },
            )
        }

        composable(
            route = TvRoutes.STREAM,
            arguments = listOf(
                navArgument(StreamRoutes.ARG_HOST) { type = NavType.StringType },
                navArgument(StreamRoutes.ARG_REMOTE) {
                    type = NavType.BoolType
                    defaultValue = false
                },
            ),
        ) {
            TvStreamScreen(
                onExit = { navController.popBackStack() },
                onOpenPaywall = openPaywall,
            )
        }

        composable(TvRoutes.SETTINGS) {
            TvSettingsScreen(
                onOpenPaywall = openPaywall,
                onOpenPrivacy = { navController.navigate(Routes.PRIVACY) },
                onOpenLicenses = { navController.navigate(Routes.LICENSES) },
            )
        }

        // ---- 沿用 app 的頁面：路由與手機同名，PaywallRouter 與 corekit 的入口不必分兩套 ----
        composable(
            route = Routes.PAYWALL,
            arguments = listOf(
                navArgument(Routes.ARG_SOURCE) { type = NavType.StringType; defaultValue = "" },
            ),
        ) {
            TvOverscanFrame {
                PaywallScreen(
                    onBack = { navController.popBackStack() },
                    onOpenPrivacy = { navController.navigate(Routes.PRIVACY) },
                    tvNote = stringResource(R.string.tv_paywall_same_account),
                )
            }
        }
        composable(Routes.PRIVACY) {
            TvOverscanFrame {
                PrivacyScreen(onBack = { navController.popBackStack() })
            }
        }
        composable(Routes.LICENSES) {
            TvOverscanFrame {
                LicensesScreen(onBack = { navController.popBackStack() })
            }
        }
    }
}
