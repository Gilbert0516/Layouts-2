package com.dylan.remotepad.core.ui.insets

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import com.dylan.remotepad.core.ui.theme.RemotePadDimens

/**
 * 邊襯區工具（04 §5.2）。targetSdk 36 在 Android 15 以上強制 edge-to-edge，
 * 所有頁面先套這裡的工具再寫內容。
 */

/** 標準頁：避讓狀態列、導覽列與挖孔（首頁、主機管理、連線醫生、設定、付費牆、FAQ）。 */
fun Modifier.standardPageInsets(): Modifier =
    composed { windowInsetsPadding(WindowInsets.safeDrawing) }

/** 底部動作按鈕：只避讓導覽列／手勢列。 */
fun Modifier.bottomActionInsets(): Modifier =
    composed { windowInsetsPadding(WindowInsets.navigationBars) }

/** 輸入頁：避讓鍵盤（精靈與帳號頁，含 WebView）。 */
fun Modifier.imeAwareInsets(): Modifier =
    composed { windowInsetsPadding(WindowInsets.ime) }

/** 標準頁 + 鍵盤：safeDrawing 與 ime 一起避讓。 */
fun Modifier.standardPageInsetsWithIme(): Modifier =
    composed { windowInsetsPadding(WindowInsets.safeDrawing.union(WindowInsets.ime)) }

/**
 * 沉浸頁疊層元素：避開挖孔與系統手勢區（控制器、串流）。
 * 畫面本身仍然填滿挖孔區，只有疊層與手柄元素避讓。
 */
fun Modifier.avoidCutoutAndGestures(): Modifier =
    composed { windowInsetsPadding(WindowInsets.displayCutout.union(WindowInsets.systemGestures)) }

/**
 * Android TV 全頁 5% overscan padding（04 §5.2）。
 * TV 不使用手機的 insets 工具。
 */
fun Modifier.tvOverscanPadding(fraction: Float = RemotePadDimens.tvOverscanFraction): Modifier =
    composed {
        val configuration = LocalConfiguration.current
        padding(
            horizontal = (configuration.screenWidthDp * fraction).dp,
            vertical = (configuration.screenHeightDp * fraction).dp,
        )
    }
