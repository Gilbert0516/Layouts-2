package com.dylan.remotepad.feature.controller

import android.net.Uri
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavType
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import com.dylan.remotepad.feature.controller.editor.LayoutEditorScreen
import com.dylan.remotepad.feature.controller.layouts.PadLayoutsScreen
import com.dylan.remotepad.feature.controller.mapping.GamepadMappingScreen
import com.dylan.remotepad.feature.controller.ui.ControllerScreen

/** 控制器頁與佈局編輯器的路由。 */
object ControllerRoutes {
    const val ARG_HOST = "hostId"
    const val ARG_LAYOUT = "layoutId"
    const val ARG_ORIENTATION = "orientation"

    const val CONTROLLER = "controller/{$ARG_HOST}"
    const val EDITOR = "controller/editor?$ARG_LAYOUT={$ARG_LAYOUT}&$ARG_ORIENTATION={$ARG_ORIENTATION}"

    /** 實體手柄映射頁（標準頁，可從設定或抽屜進）。 */
    const val GAMEPADS = "controller/gamepads"

    /** 佈局清單頁（標準頁，19 B2c）：設定「手柄佈局」與 FAQ 的入口。沒有參數，可直接拿來 popUpTo。 */
    const val LAYOUTS = "controller/layouts"

    /**
     * 編輯器離開時交回上一頁的導航結果：這次最後存檔的佈局 id。
     *
     * 寫在上一頁 back stack entry 的 SavedStateHandle；手柄頁的 ViewModel 拿到的是同一個 handle，
     * 直接觀察這個 key（19 B2c「編輯內建佈局另存副本後手柄頁仍顯示舊佈局」）。
     */
    const val RESULT_SAVED_LAYOUT_ID = "controller.editor.savedLayoutId"

    fun layouts(): String = LAYOUTS

    fun controller(hostId: String): String = "controller/${Uri.encode(hostId)}"

    /** [layoutId] 為 null 時從目前方向的預設佈局開始。 */
    fun editor(layoutId: String? = null, landscape: Boolean = true): String =
        "controller/editor?$ARG_LAYOUT=${layoutId?.let(Uri::encode).orEmpty()}" +
            "&$ARG_ORIENTATION=${if (landscape) "landscape" else "portrait"}"
}

/**
 * 給 app 的導航圖接線。
 *
 * @param onExit 結束控制器（回首頁）。
 * @param onSwitchToStream 抽屜「切到串流」，帶主機 id。
 * @param onOpenEditor 從抽屜進佈局編輯器，帶目前佈局 id。
 * @param onEditorDone 編輯器儲存或取消後回上一頁；帶這次最後存檔的佈局 id（沒存過為 null），
 *   接線端要把它寫進上一頁的 [ControllerRoutes.RESULT_SAVED_LAYOUT_ID] 再返回。
 * @param onOpenGamepads 抽屜「手柄映射」，導到 [ControllerRoutes.GAMEPADS]。
 * @param onGamepadsDone 映射頁返回。
 * @param onLayoutsDone 佈局清單頁返回。
 */
fun NavGraphBuilder.controllerGraph(
    onExit: () -> Unit,
    onSwitchToStream: (hostId: String) -> Unit,
    onOpenEditor: (layoutId: String, landscape: Boolean) -> Unit,
    onEditorDone: (savedLayoutId: String?) -> Unit,
    onGamepadsDone: () -> Unit,
    onLayoutsDone: () -> Unit,
    onOpenGamepads: () -> Unit = {},
    onOpenDoctor: (hostId: String) -> Unit = {},
) {
    composable(
        route = ControllerRoutes.CONTROLLER,
        arguments = listOf(navArgument(ControllerRoutes.ARG_HOST) { type = NavType.StringType }),
    ) {
        ControllerScreen(
            onExit = onExit,
            onSwitchToStream = onSwitchToStream,
            onOpenEditor = onOpenEditor,
            onOpenGamepads = onOpenGamepads,
            onOpenDoctor = onOpenDoctor,
        )
    }
    composable(ControllerRoutes.GAMEPADS) {
        GamepadMappingScreen(onBack = onGamepadsDone)
    }
    composable(ControllerRoutes.LAYOUTS) {
        PadLayoutsScreen(onBack = onLayoutsDone, onOpenEditor = onOpenEditor)
    }
    composable(
        route = ControllerRoutes.EDITOR,
        arguments = listOf(
            navArgument(ControllerRoutes.ARG_LAYOUT) { type = NavType.StringType; defaultValue = "" },
            navArgument(ControllerRoutes.ARG_ORIENTATION) { type = NavType.StringType; defaultValue = "landscape" },
        ),
    ) {
        LayoutEditorScreen(onDone = onEditorDone)
    }
}
