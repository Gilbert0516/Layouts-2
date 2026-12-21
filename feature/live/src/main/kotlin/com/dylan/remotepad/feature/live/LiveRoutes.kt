package com.dylan.remotepad.feature.live

import android.net.Uri
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavType
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import com.dylan.remotepad.feature.live.destinations.LiveDestinationsScreen
import com.dylan.remotepad.feature.live.scene.LiveSceneScreen
import com.dylan.remotepad.feature.live.setup.LiveSetupScreen

/**
 * 直播的路由（docs/28 §4.1；04 §2.2：feature 之間不互相依賴，由 app 的 NavHost 接線）。
 *
 * 串流頁裡的直播面板與導播台不是路由，是疊層掛鉤（`LiveOverlayHook`、`LiveStageHook`）。
 */
object LiveRoutes {
    const val ARG_HOST: String = "hostId"

    /** 首頁進來的開播精靈全頁；`hostId` 是主機卡那一台，還沒有主機時為空（docs/38 B5）。 */
    const val SETUP: String = "live/setup?$ARG_HOST={$ARG_HOST}"

    /** 目的地管理：新增（docs/33 §4.7）、改名、換金鑰、刪除。 */
    const val DESTINATIONS: String = "live/destinations"

    /** 畫面設定：版面、鏡頭、浮水印、場景卡片，不用先開播就能調。 */
    const val SCENE: String = "live/scene"

    fun setup(hostId: String?): String = "live/setup?$ARG_HOST=${hostId?.let(Uri::encode).orEmpty()}"
}

/**
 * @param onBack 返回上一頁
 * @param onStartStream 精靈最後一步按了「開播」：計劃已經交給首頁（`LiveLaunchRequests`），
 * app 這邊要回到首頁，由首頁走探索、喚醒、arm、進串流頁
 * @param onOpenPaywall 精靈裡點了沒解鎖的 Pro 項目
 * @param onSetupHost 首頁沒有主機時也能進開播精靈，最後一步改成去設定主機（docs/38 B5）
 */
fun NavGraphBuilder.liveGraph(
    onBack: () -> Unit,
    onStartStream: (hostId: String) -> Unit,
    onOpenPaywall: (source: String) -> Unit,
    onSetupHost: () -> Unit,
) {
    composable(
        route = LiveRoutes.SETUP,
        arguments = listOf(
            navArgument(LiveRoutes.ARG_HOST) {
                type = NavType.StringType
                defaultValue = ""
            },
        ),
    ) { entry ->
        LiveSetupScreen(
            hostId = entry.arguments?.getString(LiveRoutes.ARG_HOST)?.takeIf { it.isNotBlank() },
            onBack = onBack,
            onStartStream = onStartStream,
            onOpenPaywall = onOpenPaywall,
            onSetupHost = onSetupHost,
        )
    }
    composable(LiveRoutes.DESTINATIONS) {
        LiveDestinationsScreen(onBack = onBack)
    }
    composable(LiveRoutes.SCENE) {
        LiveSceneScreen(onBack = onBack, onOpenPaywall = onOpenPaywall)
    }
}
