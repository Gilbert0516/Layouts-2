package com.dylan.remotepad.feature.doctor

import android.net.Uri
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavType
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import com.dylan.remotepad.feature.doctor.portforward.PortForwardScreen
import com.dylan.remotepad.feature.doctor.ui.DoctorScreen

/**
 * 連線醫生的路由（04 §2.2：feature 之間不互相依賴，由 app 的 NavHost 接線）。
 *
 * `host` 可留空；留空時檢查上次連線的主機，都沒有就把需要主機的項目標成 SKIPPED。
 */
object DoctorRoutes {
    const val ARG_HOST: String = "host"

    const val DOCTOR: String = "doctor?$ARG_HOST={$ARG_HOST}"

    /**
     * UPnP 一鍵映射與手動埠轉發（07 §4）。
     *
     * 與醫生路由一樣帶一個可留空的 `host`（10 §2 P1-4）：從醫生那一列進來時已經知道
     * 使用者關心的是哪一台，讓埠轉發頁自己去猜「資料庫裡第一台」會在多主機的家裡
     * 把埠映射到錯的機器上。
     */
    const val PORT_FORWARD: String = "port-forward?$ARG_HOST={$ARG_HOST}"

    fun doctor(hostId: String? = null): String =
        "doctor?$ARG_HOST=${hostId?.let(Uri::encode).orEmpty()}"

    fun portForward(hostId: String? = null): String =
        "port-forward?$ARG_HOST=${hostId?.let(Uri::encode).orEmpty()}"
}

/**
 * UPnP 一鍵映射與手動埠轉發（07 §4）。
 *
 * 由醫生的 UPnP 那一列進來，也在設定頁留一個入口——「我的路由器要怎麼設」是使用者會
 * 主動去找的問題，不該只能從跑完一次診斷才到得了。
 */
fun NavGraphBuilder.portForwardGraph(onBack: () -> Unit) {
    composable(
        route = DoctorRoutes.PORT_FORWARD,
        arguments = listOf(
            navArgument(DoctorRoutes.ARG_HOST) {
                type = NavType.StringType
                defaultValue = ""
            },
        ),
    ) {
        PortForwardScreen(onBack = onBack)
    }
}

/**
 * 給 app 的導航圖接線。
 *
 * @param onBack 返回上一頁（首頁的連線醫生列、設定頁入口、精靈體檢紅燈都用同一個回呼）。
 * @param onSendReport 把報告純文字寄給支援信箱（01 §4.9）；null 表示支援信箱未定案，
 * 頁面上不顯示「寄信給我們」。
 * @param onOpenPortForward 進埠轉發頁；參數是醫生這一輪實際檢查的主機 id（可能為 null），
 * 讓埠轉發頁對著同一台主機動作而不是重新猜一台。
 * @param onOpenSettings 進設定頁：PSN 連線與 VPN 那兩列的修法要使用者去填「PSN 連線代理」。
 * null 時修法底下不出現按鈕，文字照樣看得到。
 */
fun NavGraphBuilder.doctorGraph(
    onBack: () -> Unit,
    onSendReport: ((reportText: String) -> Unit)? = null,
    onOpenPortForward: ((hostId: String?) -> Unit)? = null,
    onOpenSettings: (() -> Unit)? = null,
) {
    composable(
        route = DoctorRoutes.DOCTOR,
        arguments = listOf(
            navArgument(DoctorRoutes.ARG_HOST) {
                type = NavType.StringType
                defaultValue = ""
            },
        ),
    ) {
        DoctorScreen(
            onBack = onBack,
            onSendReport = onSendReport,
            onOpenPortForward = onOpenPortForward,
            onOpenSettings = onOpenSettings,
        )
    }
}
