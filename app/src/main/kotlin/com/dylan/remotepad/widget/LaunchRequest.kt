package com.dylan.remotepad.widget

import android.content.Context
import android.content.Intent
import androidx.navigation.NavHostController
import com.dylan.remotepad.MainActivity
import com.dylan.remotepad.core.data.prefs.AppMode
import com.dylan.remotepad.feature.controller.ControllerRoutes
import com.dylan.remotepad.feature.stream.StreamRoutes
import com.dylan.remotepad.navigation.Routes

/**
 * 從 app 外面（桌面小工具）直接進某台主機的某個模式。
 *
 * MainActivity 是 exported 的，任何 app 都能帶這組 extras 叫它起來，所以這裡只當「請求」：
 * 主機 id 查不到就只開首頁，模式認不得就當控制器（免費、且會自己喚醒）。
 */
data class LaunchRequest(val hostId: String, val mode: AppMode) {

    companion object {
        const val EXTRA_HOST_ID = "com.relaypad.extra.HOST_ID"
        const val EXTRA_MODE = "com.relaypad.extra.MODE"

        /** 開 app 並進 [mode] 的明確 Intent；PendingIntent 由呼叫端（Glance）建立。 */
        fun intent(context: Context, hostId: String, mode: AppMode): Intent =
            Intent(context, MainActivity::class.java)
                .setAction(ACTION_LAUNCH)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra(EXTRA_HOST_ID, hostId)
                .putExtra(EXTRA_MODE, mode.storageKey)

        /**
         * 只把 app 叫起來、停在首頁。
         *
         * 小工具判不出「現在就能連」時走這條（16 §6.2）：首頁那顆 Play 會重新探索一次，
         * 該喚醒喚醒、該走遠端走遠端，比小工具拿著一份可能過期的結論硬連準。
         */
        fun homeIntent(context: Context): Intent =
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)

        /** 讀 Intent；不是這個請求就回 null。讀完呼叫端要把 extras 清掉，避免重建時再導一次。 */
        fun from(intent: Intent?): LaunchRequest? {
            if (intent == null) return null
            return parse(intent.getStringExtra(EXTRA_HOST_ID), intent.getStringExtra(EXTRA_MODE))
        }

        /** 純字串解析，單測用。 */
        internal fun parse(hostId: String?, mode: String?): LaunchRequest? {
            val id = hostId?.trim()?.takeIf { it.isNotEmpty() && it.length <= MAX_HOST_ID_LENGTH } ?: return null
            val parsedMode = AppMode.entries.firstOrNull { it.storageKey == mode } ?: AppMode.CONTROLLER
            return LaunchRequest(id, parsedMode)
        }

        fun clear(intent: Intent?) {
            intent?.removeExtra(EXTRA_HOST_ID)
            intent?.removeExtra(EXTRA_MODE)
        }

        private const val ACTION_LAUNCH = "com.relaypad.action.LAUNCH_HOST"

        /** host id 是探索回應裡的十六進位字串，遠短於此；過長的直接當成壞資料。 */
        private const val MAX_HOST_ID_LENGTH = 128
    }
}

/**
 * 依請求導航：首頁先墊到底再進目標頁，返回鍵與沉浸頁的 onExit 才退得回首頁
 * （與精靈完成時同一個寫法，見 AppNavHost）。
 *
 * @param hostExists 主機 id 在本機清單裡；false 時只回首頁。
 */
fun NavHostController.openLaunchRequest(request: LaunchRequest, hostExists: Boolean) {
    val current = currentBackStackEntry
    val currentRoute = current?.destination?.route
    val currentHost = current?.arguments?.getString(ControllerRoutes.ARG_HOST)
    val target = when (request.mode) {
        AppMode.CONTROLLER -> ControllerRoutes.CONTROLLER
        AppMode.STREAM -> StreamRoutes.STREAM
    }
    // 已經在同一台主機的同一個模式裡（例如控制器頁開著時又點了一次小工具）：什麼都不做，
    // 否則會把正在跑的會話拆掉重連
    if (hostExists && currentRoute == target && currentHost == request.hostId) return

    navigate(Routes.HOME) {
        popUpTo(graph.id) { inclusive = true }
        launchSingleTop = true
    }
    if (!hostExists) return
    when (request.mode) {
        AppMode.CONTROLLER -> navigate(ControllerRoutes.controller(request.hostId))
        // 串流頁自己會做 Pro 判斷，這裡不另外攔
        AppMode.STREAM -> navigate(StreamRoutes.stream(request.hostId))
    }
}
